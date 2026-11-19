// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.eval;

import com.explore.aigateway.api.support.TestTokens;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 6.4, <b>blocking</b>: promotion verifies the referenced evaluation run and the candidate checksum.
 * No shortcut is used here: every run in this class comes from the real evaluate endpoint (or, for the
 * cases a caller cannot build through the API, a direct insert that the test says so about). Never
 * delete or weaken these.
 */
@DisplayName("Evaluation gate on promotion (plan 6.4, blocking)")
class EvalGateIT extends AbstractEvalIT {

    private String registered(String owner, String promptId, String template) {
        Reply r = registerPrompt(owner, pinnedPrompt(promptId, template));
        assertEquals(201, r.status());
        return r.text("checksum");
    }

    private String registeredDegraded(String tenant, String promptId) {
        Map<String, Object> body = new HashMap<>(pinnedPrompt(promptId, "Classify {{account}}."));
        body.put("systemPrompt", "Answer at great length and be as friendly as possible.");
        Reply r = registerPrompt(admin(tenant), body);
        assertEquals(201, r.status());
        return r.text("checksum");
    }

    private String evaluateOk(String owner, String promptId, int version) {
        Reply run = evaluate(owner, promptId, version, evalBody(1));
        assertEquals(200, run.status());
        return run.text("runId");
    }

    private String refusalReasonOf(String tenant) {
        return jdbc.queryForObject("""
                SELECT details->>'refusalReason' FROM audit_event
                 WHERE tenant_id = ? AND action = 'PROMPT_PROMOTION_REFUSED' ORDER BY created_at DESC LIMIT 1""",
                String.class, tenant);
    }

    @Test
    @DisplayName("a never-active version cannot be promoted without an evaluation run, and the refusal is audited")
    void promotionWithoutEvidenceIsRefused() {
        String tenant = tenant();
        String owner = owner(tenant);
        String checksum = registered(owner, "gate.none", "Classify {{account}}.");

        Reply refused = promoteRaw(owner, "gate.none", 1, checksum, null, null);

        assertEquals(409, refused.status());
        assertEquals("PROMOTION_EVAL_REQUIRED", refused.text("code"));
        assertEquals("DRAFT", jdbc.queryForObject("SELECT status FROM prompt_template WHERE tenant_id = ?", String.class, tenant));
        assertEquals("EVAL_REQUIRED", refusalReasonOf(tenant));
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM outbox_event WHERE tenant_id = ? AND event_type = 'gateway.prompt.promotion.refused'""",
                Integer.class, tenant));
        assertEquals(404, chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(),
                promptChat("gate.none", Map.of("account", "A"))).status(), "still not callable");
    }

    @Test
    @DisplayName("an unknown run id is refused")
    void unknownRunIsRefused() {
        String tenant = tenant();
        String owner = owner(tenant);
        String checksum = registered(owner, "gate.unknown", "Classify {{account}}.");

        Reply refused = promoteRaw(owner, "gate.unknown", 1, checksum, null, UUID.randomUUID());

        assertEquals(409, refused.status());
        assertEquals("PROMOTION_EVAL_RUN_NOT_FOUND", refused.text("code"));
    }

    @Test
    @DisplayName("another tenant's run is indistinguishable from no run: it cannot clear this tenant's promotion")
    void otherTenantsRunIsAbsent() {
        String a = tenant();
        String b = tenant();
        String checksumA = registered(owner(a), "gate.shared", "Classify {{account}}.");
        registered(owner(b), "gate.shared", "Classify {{account}}.");
        putDataset(owner(b), "gate.shared", 1, dataset());
        String runOfB = evaluateOk(owner(b), "gate.shared", 1);

        Reply refused = promoteRaw(owner(a), "gate.shared", 1, checksumA, null, UUID.fromString(runOfB));

        assertEquals(409, refused.status());
        assertEquals("PROMOTION_EVAL_RUN_NOT_FOUND", refused.text("code"), "the same answer as for an id that does not exist");
    }

    @Test
    @DisplayName("DEMO: a deliberately degraded candidate is refused promotion with the failing cases listed")
    void degradedCandidateIsRefusedWithFailingCases() {
        String tenant = tenant();
        String owner = owner(tenant);
        String v1 = registered(owner, "gate.demo", "Classify {{account}}.");
        putDataset(owner, "gate.demo", 1, dataset());
        String goodRun = evaluateOk(owner, "gate.demo", 1);
        Reply promoted = promoteRaw(owner, "gate.demo", 1, v1, null, UUID.fromString(goodRun));
        assertEquals(200, promoted.status());
        assertEquals(goodRun, promoted.text("evalRunId"));

        String v2 = registeredDegraded(tenant, "gate.demo");
        Reply degraded = evaluate(owner, "gate.demo", 2, evalBody(1));
        assertEquals(200, degraded.status());
        assertFalse(degraded.body().get("promotionAllowed").asBoolean());

        Reply refused = promoteRaw(owner, "gate.demo", 2, v2, 1, UUID.fromString(degraded.text("runId")));

        assertEquals(409, refused.status());
        assertEquals("PROMOTION_EVAL_NOT_PERMITTED", refused.text("code"));
        assertEquals(1, refused.body().get("details").get("failingCases").size());
        assertEquals("one-message", refused.body().get("details").get("failingCases").get(0).get("caseKey").asText());
        assertEquals("NO_MATCH", refused.body().get("details").get("failingCases").get(0).get("reason").asText());

        assertEquals("ACTIVE", jdbc.queryForObject(
                "SELECT status FROM prompt_template WHERE tenant_id = ? AND version = 1", String.class, tenant));
        assertEquals("DRAFT", jdbc.queryForObject(
                "SELECT status FROM prompt_template WHERE tenant_id = ? AND version = 2", String.class, tenant));
        assertEquals("EVAL_NOT_PERMITTED", refusalReasonOf(tenant));
        assertEquals("one-message", jdbc.queryForObject("""
                SELECT details->'failingCaseKeys'->>0 FROM audit_event
                 WHERE tenant_id = ? AND action = 'PROMPT_PROMOTION_REFUSED'""", String.class, tenant));
        // The tenant's traffic is still served by the reviewed version.
        Reply chat = chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(),
                promptChat("gate.demo", Map.of("account", "A")));
        assertEquals(200, chat.status());
        assertTrue(chat.text("output").contains("with 1 message"), "v1 still answers");
    }

    @Test
    @DisplayName("a run for a different version is refused even when it passed")
    void runForOtherVersionIsRefused() {
        String tenant = tenant();
        String owner = owner(tenant);
        registered(owner, "gate.other", "Classify {{account}}.");
        String v2 = registered(owner, "gate.other", "Briefly classify {{account}}.");
        putDataset(owner, "gate.other", 1, dataset());
        String runOfV1 = evaluateOk(owner, "gate.other", 1);

        Reply refused = promoteRaw(owner, "gate.other", 2, v2, null, UUID.fromString(runOfV1));

        assertEquals(409, refused.status());
        assertEquals("PROMOTION_EVAL_RUN_FOR_OTHER_VERSION", refused.text("code"));
    }

    @Test
    @DisplayName("a run that measured different content is refused: you cannot evaluate one artifact and promote another")
    void runForDifferentContentIsRefused() {
        String tenant = tenant();
        String owner = owner(tenant);
        registered(owner, "gate.drift", "Classify {{account}}.");
        String v2 = registered(owner, "gate.drift", "Briefly classify {{account}}.");
        // Versions are immutable, so the API cannot produce this: a passing run for version 2 that carries
        // another artifact's checksum. It is inserted directly to prove the check stands on its own.
        UUID run = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO eval_run (id, tenant_id, prompt_id, candidate_version, candidate_checksum, dataset_version,
                    pinned_settings, passed, failed, score_pct, threshold_pct, promotion_allowed, failing_cases, ran_by,
                    ran_at)
                VALUES (?, ?, 'gate.drift', 2, ?, 1, '{}'::jsonb, 2, 0, 100.00, 90.00, true, '[]'::jsonb, 'test', now())
                """, run, tenant, "f".repeat(64));

        Reply refused = promoteRaw(owner, "gate.drift", 2, v2, null, run);

        assertEquals(409, refused.status());
        assertEquals("PROMOTION_EVAL_CHECKSUM_MISMATCH", refused.text("code"));
        assertEquals("EVAL_CHECKSUM_MISMATCH", refusalReasonOf(tenant));
    }

    @Test
    @DisplayName("the caller's reviewed checksum is still checked first")
    void callerChecksumStillComesFirst() {
        String tenant = tenant();
        String owner = owner(tenant);
        registered(owner, "gate.first", "Classify {{account}}.");
        putDataset(owner, "gate.first", 1, dataset());
        String run = evaluateOk(owner, "gate.first", 1);

        Reply refused = promoteRaw(owner, "gate.first", 1, "0".repeat(64), null, UUID.fromString(run));

        assertEquals(409, refused.status());
        assertEquals("PROMOTION_CHECKSUM_MISMATCH", refused.text("code"));
    }

    @Test
    @DisplayName("a passing run clears promotion, and the run id is recorded on the version, the audit row and the event")
    void passingRunPromotesAndIsRecorded() {
        String tenant = tenant();
        String owner = owner(tenant);
        String checksum = registered(owner, "gate.ok", "Classify {{account}}.");
        putDataset(owner, "gate.ok", 1, dataset());
        String run = evaluateOk(owner, "gate.ok", 1);

        Reply promoted = promoteRaw(owner, "gate.ok", 1, checksum, null, UUID.fromString(run));

        assertEquals(200, promoted.status());
        assertEquals("PROMOTED", promoted.text("action"));
        assertEquals(run, promoted.text("evalRunId"));
        assertEquals(run, jdbc.queryForObject(
                "SELECT activation_eval_run::text FROM prompt_template WHERE tenant_id = ? AND version = 1", String.class, tenant));
        assertEquals(run, jdbc.queryForObject("""
                SELECT details->>'evalRunId' FROM audit_event WHERE tenant_id = ? AND action = 'PROMPT_PROMOTED'""",
                String.class, tenant));
        assertEquals(run, jdbc.queryForObject("""
                SELECT payload->>'evalRunId' FROM outbox_event
                 WHERE tenant_id = ? AND event_type = 'gateway.prompt.promoted'""", String.class, tenant));
    }

    @Test
    @DisplayName("rolling back to a version that was active before needs no run, and keeps the run that first cleared it")
    void rollbackNeedsNoEvaluation() {
        String tenant = tenant();
        String owner = owner(tenant);
        String v1 = registered(owner, "gate.roll", "Classify {{account}}.");
        String v2 = registered(owner, "gate.roll", "Briefly classify {{account}}.");
        putDataset(owner, "gate.roll", 1, dataset());
        String run1 = evaluateOk(owner, "gate.roll", 1);
        String run2 = evaluateOk(owner, "gate.roll", 2);
        assertEquals(200, promoteRaw(owner, "gate.roll", 1, v1, null, UUID.fromString(run1)).status());
        assertEquals(200, promoteRaw(owner, "gate.roll", 2, v2, 1, UUID.fromString(run2)).status());

        Reply rollback = promoteRaw(owner, "gate.roll", 1, v1, 2, null);

        assertEquals(200, rollback.status());
        assertEquals("ROLLED_BACK", rollback.text("action"));
        assertNull(rollback.text("evalRunId"));
        assertEquals(run1, jdbc.queryForObject(
                "SELECT activation_eval_run::text FROM prompt_template WHERE tenant_id = ? AND version = 1", String.class, tenant));
    }

    @Test
    @DisplayName("evidence cannot be forged or edited: a run that lies about permitting promotion is rejected by the database")
    void evidenceCannotBeForged() {
        String tenant = tenant();
        String owner = owner(tenant);
        String checksum = registered(owner, "gate.forge", "Classify {{account}}.");
        UUID forged = UUID.randomUUID();

        assertThrows(DataAccessException.class, () -> jdbc.update("""
                INSERT INTO eval_run (id, tenant_id, prompt_id, candidate_version, candidate_checksum, dataset_version,
                    pinned_settings, passed, failed, score_pct, threshold_pct, promotion_allowed, failing_cases, ran_by,
                    ran_at)
                VALUES (?, ?, 'gate.forge', 1, ?, 1, '{}'::jsonb, 0, 2, 0.00, 90.00, true, '[]'::jsonb, 'test', now())
                """, forged, tenant, checksum), "allowed=true with a score of 0");

        // A real failing run cannot be flipped to passing afterwards either.
        putDataset(owner, "gate.forge", 1, Map.of("cases", List.of(
                Map.of("caseKey", "never", "variables", Map.of("account", "A"),
                        "assertion", Map.of("type", "CONTAINS", "value", "this text is not produced")))));
        String failing = evaluateOk(owner, "gate.forge", 1);
        assertThrows(DataAccessException.class, () -> jdbc.update(
                "UPDATE eval_run SET score_pct = 100, promotion_allowed = true WHERE id = ?::uuid", failing));
        Reply refused = promoteRaw(owner, "gate.forge", 1, checksum, null, UUID.fromString(failing));
        assertEquals("PROMOTION_EVAL_NOT_PERMITTED", refused.text("code"));
    }
}
