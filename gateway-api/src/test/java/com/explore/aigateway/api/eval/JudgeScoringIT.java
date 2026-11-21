// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.eval;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 14.1 (ADR-22): model-graded scoring, end to end against the stub provider as a scripted judge. A case's
 * variable carries {@code [[stub:reply=...]]}; the stub answers both the candidate call and the judge call with
 * that text, so each verdict is known in advance and nothing is paid.
 * <p>
 * <b>Release-blocking</b>: {@link #lowJudgeScoreDoesNotBlockPromotion} and
 * {@link #highJudgeScoreDoesNotClearAFailingRun}. The judge score never gates promotion.
 */
@DisplayName("Model-graded scoring is advisory (14.1, ADR-22)")
class JudgeScoringIT extends AbstractEvalIT {

    private static final String GOOD = "[[stub:reply=SCORES relevance=4 faithfulness=5 format=3]]";
    private static final String TOP = "[[stub:reply=SCORES relevance=5 faithfulness=5 format=5]]";
    private static final String BOTTOM = "[[stub:reply=SCORES relevance=1 faithfulness=1 format=1]]";
    private static final String GARBLED = "[[stub:reply=zq-garbled no score here]]";

    private static Map<String, Object> judgedPrompt(String promptId) {
        return Map.of("promptId", promptId, "userTemplate", "Grade {{account}}.",
                "settings", Map.of("temperature", 0),
                "variables", List.of(Map.of("name", "account", "type", "STRING", "required", true,
                        "maxLength", 200)));
    }

    private static Map<String, Object> scriptedCase(String key, String reply, String mustContain) {
        return Map.of("caseKey", key, "variables", Map.of("account", reply),
                "assertion", Map.of("type", "CONTAINS", "value", mustContain));
    }

    private static Map<String, Object> judged(int datasetVersion) {
        Map<String, Object> body = new HashMap<>(evalBody(datasetVersion));
        body.put("judge", true);
        return body;
    }

    private String register(String owner, String promptId) {
        Reply r = registerPrompt(owner, judgedPrompt(promptId));
        assertEquals(201, r.status(), () -> String.valueOf(r.body()));
        return r.text("checksum");
    }

    @Test
    @DisplayName("a judged run stores integer scores, reason codes and the judge's ledger cost next to the run")
    void judgedRunIsStoredApartFromTheRun() {
        String tenant = tenant();
        String owner = owner(tenant);
        register(owner, "judge.ok");
        assertEquals(201, putDataset(owner, "judge.ok", 1, Map.of("cases", List.of(
                scriptedCase("good", GOOD, "SCORES"),
                scriptedCase("top", TOP, "SCORES"),
                scriptedCase("garbled", GARBLED, "zq-garbled")))).status());

        Reply run = evaluate(owner, "judge.ok", 1, judged(1));

        assertEquals(200, run.status(), () -> String.valueOf(run.body()));
        assertTrue(run.body().get("promotionAllowed").asBoolean());
        JsonNode judge = run.body().get("judge");
        assertTrue(judge.get("advisory").asBoolean());
        assertEquals("answer-quality", judge.get("rubricId").asText());
        assertEquals(2, judge.get("judged").asInt());
        assertEquals(1, judge.get("notScored").asInt());
        assertEquals(0, new BigDecimal("90.00").compareTo(judge.get("advisoryScorePct").decimalValue()));
        Map<String, JsonNode> byKey = new HashMap<>();
        judge.get("cases").forEach(c -> byKey.put(c.get("caseKey").asText(), c));
        assertEquals("JUDGE_UNPARSEABLE", byKey.get("garbled").get("reason").asText());
        assertEquals(4, byKey.get("good").get("scores").get("relevance").asInt());
        assertEquals(5, byKey.get("top").get("scores").get("format").asInt());

        String runId = run.text("runId");
        // One ledger row per judge call, with a cost column (zero on the stub's zero price), apart from the
        // candidate's three rows.
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT status, actual_cost_usd, prompt_id FROM invocation_ledger
                 WHERE tenant_id = ? AND idempotency_key LIKE ?""", tenant, "judge-" + runId + "-%");
        assertEquals(3, rows.size());
        rows.forEach(r -> {
            assertEquals("OK", r.get("status"));
            assertEquals(0, BigDecimal.ZERO.compareTo((BigDecimal) r.get("actual_cost_usd")));
        });
        BigDecimal ledgerSum = jdbc.queryForObject("""
                SELECT coalesce(sum(actual_cost_usd), 0) FROM invocation_ledger
                 WHERE tenant_id = ? AND idempotency_key LIKE ?""", BigDecimal.class, tenant, "judge-" + runId + "-%");
        BigDecimal stored = jdbc.queryForObject("SELECT judge_cost_usd FROM eval_judge_score WHERE tenant_id = ?",
                BigDecimal.class, tenant);
        assertEquals(0, ledgerSum.compareTo(stored));

        // Text-free: the record holds no output, no judge reply, no input.
        String cases = jdbc.queryForObject("SELECT cases::text FROM eval_judge_score WHERE tenant_id = ?",
                String.class, tenant);
        assertFalse(cases.contains("zq-garbled"));
        assertFalse(cases.contains("stub:"));
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM audit_event WHERE tenant_id = ? AND action = 'EVAL_JUDGE_RECORDED'",
                Integer.class, tenant));

        // Readable afterwards; absent for another tenant (404, not 403).
        Reply again = get("/api/v1/prompts/judge.ok/eval-runs/" + runId + "/judge", owner);
        assertEquals(200, again.status());
        assertEquals(2, again.body().get("judged").asInt());
        Reply other = get("/api/v1/prompts/judge.ok/eval-runs/" + runId + "/judge", owner(tenant()));
        assertEquals(404, other.status());
    }

    @Test
    @DisplayName("BLOCKING: a passing run with the lowest judge score still promotes")
    void lowJudgeScoreDoesNotBlockPromotion() {
        String tenant = tenant();
        String owner = owner(tenant);
        String checksum = register(owner, "judge.low");
        putDataset(owner, "judge.low", 1, Map.of("cases", List.of(scriptedCase("c1", BOTTOM, "SCORES"))));

        Reply run = evaluate(owner, "judge.low", 1, judged(1));
        assertEquals(200, run.status());
        assertEquals(0, BigDecimal.ZERO.compareTo(run.body().get("judge").get("advisoryScorePct").decimalValue()));

        Reply promoted = promoteRaw(owner, "judge.low", 1, checksum, null, UUID.fromString(run.text("runId")));
        assertEquals(200, promoted.status(), () -> String.valueOf(promoted.body()));
        assertEquals("PROMOTED", promoted.text("action"));
    }

    @Test
    @DisplayName("BLOCKING: a failing run with the highest judge score is still refused")
    void highJudgeScoreDoesNotClearAFailingRun() {
        String tenant = tenant();
        String owner = owner(tenant);
        String checksum = register(owner, "judge.high");
        putDataset(owner, "judge.high", 1, Map.of("cases", List.of(scriptedCase("c1", TOP, "zq-never-present"))));

        Reply run = evaluate(owner, "judge.high", 1, judged(1));
        assertEquals(200, run.status());
        assertFalse(run.body().get("promotionAllowed").asBoolean());
        assertEquals(0, new BigDecimal("100").compareTo(run.body().get("judge").get("advisoryScorePct").decimalValue()));

        Reply refused = promoteRaw(owner, "judge.high", 1, checksum, null, UUID.fromString(run.text("runId")));
        assertEquals(409, refused.status(), () -> String.valueOf(refused.body()));
        assertEquals("PROMOTION_EVAL_NOT_PERMITTED", refused.text("code"));
    }

    @Test
    @DisplayName("a run that does not ask for the judge makes no judge call and stores no judge record")
    void unjudgedRunHasNoJudge() {
        String tenant = tenant();
        String owner = owner(tenant);
        register(owner, "judge.none");
        putDataset(owner, "judge.none", 1, Map.of("cases", List.of(scriptedCase("c1", TOP, "SCORES"))));

        Reply run = evaluate(owner, "judge.none", 1, evalBody(1));

        assertEquals(200, run.status());
        assertFalse(run.body().has("judge"));
        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM invocation_ledger WHERE tenant_id = ? AND idempotency_key LIKE 'judge-%'",
                Integer.class, tenant));
        assertEquals(404, get("/api/v1/prompts/judge.none/eval-runs/" + run.text("runId") + "/judge", owner).status());
    }

    @Test
    @DisplayName("judge records are insert-only")
    void judgeRecordsAreInsertOnly() {
        String tenant = tenant();
        String owner = owner(tenant);
        register(owner, "judge.immut");
        putDataset(owner, "judge.immut", 1, Map.of("cases", List.of(scriptedCase("c1", GOOD, "SCORES"))));
        assertEquals(200, evaluate(owner, "judge.immut", 1, judged(1)).status());

        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.dao.DataAccessException.class, () ->
                jdbc.update("UPDATE eval_judge_score SET advisory_score_pct = 100 WHERE tenant_id = ?", tenant));
    }
}
