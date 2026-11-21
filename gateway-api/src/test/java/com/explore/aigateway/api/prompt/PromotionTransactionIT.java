// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.prompt;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * Plan 2.5 and the Phase 2 demo: promote against the stub while calls run, see the version and
 * checksum change on ledger rows, roll back, see the original. Failure exercised: two promotions at
 * once, where one wins and the other is refused cleanly.
 */
@DisplayName("Promotion transaction (plan 2.5)")
class PromotionTransactionIT extends AbstractApiIT {

    @Autowired
    private JdbcTemplate jdbc;

    private static String owner(String tenant) {
        return TestTokens.token(tenant, "owner-1", List.of("PROMPT_OWNER"));
    }

    @Test
    @DisplayName("promote v1, promote v2, roll back to v1: ledger rows follow the active version")
    void promoteAndRollBack() {
        String tenant = "tenant-promo-" + UUID.randomUUID();
        String owner = owner(tenant);
        String consumer = TestTokens.consumer(tenant);
        String v1 = registerPrompt(owner, promptBody("recon.summary", "Summarise {{account}}.")).text("checksum");
        String v2 = registerPrompt(owner, promptBody("recon.summary", "Briefly summarise {{account}}.")).text("checksum");

        Reply first = promote(owner, "recon.summary", 1, v1, null);
        assertEquals(200, first.status());
        assertEquals("PROMOTED", first.text("action"));
        assertEquals(1, ledgerVersionOf(chatWith(consumer)));

        Reply second = promote(owner, "recon.summary", 2, v2, 1);
        assertEquals(200, second.status());
        assertEquals(1, second.body().get("previousVersion").asInt());
        String hashUnderV2 = ledgerHashOf(chatWith(consumer));
        assertEquals(2, versionOfHash(tenant, hashUnderV2));

        Reply rollback = promote(owner, "recon.summary", 1, v1, 2);
        assertEquals(200, rollback.status());
        assertEquals("ROLLED_BACK", rollback.text("action"));
        String hashUnderV1Again = ledgerHashOf(chatWith(consumer));
        assertEquals(1, versionOfHash(tenant, hashUnderV1Again));
        assertNotEquals(hashUnderV2, hashUnderV1Again);

        assertEquals(List.of("PROMPT_PROMOTED", "PROMPT_PROMOTED", "PROMPT_ROLLED_BACK"), jdbc.queryForList(
                "SELECT action FROM audit_event WHERE tenant_id = ? AND action <> 'PROMPT_REGISTERED' ORDER BY created_at",
                String.class, tenant));
        assertEquals(List.of("gateway.prompt.promoted", "gateway.prompt.promoted", "gateway.prompt.rolled-back"),
                jdbc.queryForList("SELECT event_type FROM outbox_event WHERE tenant_id = ? AND topic = "
                        + "'gateway.prompt-lifecycle.v1' ORDER BY created_at", String.class, tenant));
    }

    @Test
    @DisplayName("a checksum that is not this version's is refused, nothing changes, and the refusal is audited")
    void checksumMismatchAbortsAndIsAudited() {
        String tenant = "tenant-drift-" + UUID.randomUUID();
        String owner = owner(tenant);
        String v1 = registerPrompt(owner, promptBody("p.drift", "Summarise {{account}}.")).text("checksum");
        registerPrompt(owner, promptBody("p.drift", "Different {{account}}."));

        // Reviewed v1, tries to promote v2 with v1's checksum.
        Reply refused = promote(owner, "p.drift", 2, v1, null);
        assertEquals(409, refused.status());
        assertEquals("PROMOTION_CHECKSUM_MISMATCH", refused.text("code"));

        assertEquals(0, jdbc.queryForObject(
                "SELECT count(*) FROM prompt_template WHERE tenant_id = ? AND status = 'ACTIVE'", Integer.class, tenant));
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM audit_event WHERE tenant_id = ? AND action = 'PROMPT_PROMOTION_REFUSED'",
                Integer.class, tenant));
        assertEquals("CHECKSUM_MISMATCH", jdbc.queryForObject(
                "SELECT payload->>'refusalReason' FROM outbox_event WHERE tenant_id = ? "
                        + "AND event_type = 'gateway.prompt.promotion.refused'", String.class, tenant));
    }

    @Test
    @DisplayName("two concurrent promotions from the same starting point: exactly one wins")
    void concurrentPromotionsSerialise() throws Exception {
        String tenant = "tenant-race-" + UUID.randomUUID();
        String owner = owner(tenant);
        String v1 = registerPrompt(owner, promptBody("p.race", "One {{account}}.")).text("checksum");
        String v2 = registerPrompt(owner, promptBody("p.race", "Two {{account}}.")).text("checksum");
        String v3 = registerPrompt(owner, promptBody("p.race", "Three {{account}}.")).text("checksum");
        assertEquals(200, promote(owner, "p.race", 1, v1, null).status());

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<Reply>> replies = new ArrayList<>();
            replies.add(pool.submit(() -> {
                start.await();
                return promote(owner, "p.race", 2, v2, 1);
            }));
            replies.add(pool.submit(() -> {
                start.await();
                return promote(owner, "p.race", 3, v3, 1);
            }));
            start.countDown();

            List<Integer> statuses = new ArrayList<>();
            List<String> codes = new ArrayList<>();
            for (Future<Reply> f : replies) {
                Reply r = f.get();
                statuses.add(r.status());
                codes.add(r.text("code"));
            }
            statuses.sort(Integer::compare);
            assertEquals(List.of(200, 409), statuses);
            assertEquals(1, codes.stream().filter("PROMOTION_ACTIVE_VERSION_CHANGED"::equals).count());
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM prompt_template WHERE tenant_id = ? AND prompt_id = 'p.race' AND status = 'ACTIVE'",
                Integer.class, tenant));
        assertEquals(1, jdbc.queryForObject(
                "SELECT count(*) FROM audit_event WHERE tenant_id = ? AND action = 'PROMPT_PROMOTION_REFUSED'",
                Integer.class, tenant));
    }

    @Test
    @DisplayName("prompt calls: unknown prompt is 404, a bad variable is 400, neither writes a ledger row")
    void promptCallErrors() {
        String tenant = "tenant-callerr-" + UUID.randomUUID();
        String owner = owner(tenant);
        String v1 = registerPrompt(owner, promptBody("p.call", "Summarise {{account}}.")).text("checksum");
        String consumer = TestTokens.consumer(tenant);

        Reply notActive = chat(consumer, "k-" + UUID.randomUUID(), promptChat("p.call", Map.of("account", "A")));
        assertEquals(404, notActive.status(), "registered but never promoted is not callable");

        promote(owner, "p.call", 1, v1, null);
        Reply unknownVar = chat(consumer, "k-" + UUID.randomUUID(),
                promptChat("p.call", Map.of("account", "A", "systemOverride", "x")));
        assertEquals(400, unknownVar.status());
        assertEquals("UNKNOWN_VARIABLE", unknownVar.text("code"));

        Map<String, Object> both = new java.util.HashMap<>(promptChat("p.call", Map.of("account", "A")));
        both.put("messages", List.of(Map.of("role", "USER", "content", "hi")));
        assertEquals(400, chat(consumer, "k-" + UUID.randomUUID(), both).status());

        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM invocation_ledger WHERE tenant_id = ?",
                Integer.class, tenant));
    }

    private Reply chatWith(String consumer) {
        Reply reply = chat(consumer, "k-" + UUID.randomUUID(), promptChat("recon.summary", Map.of("account", "ACC-1")));
        assertEquals(200, reply.status(), () -> "chat failed: " + reply.body());
        return reply;
    }

    private int ledgerVersionOf(Reply reply) {
        return jdbc.queryForObject("SELECT prompt_version FROM invocation_ledger WHERE id = ?::uuid",
                Integer.class, reply.text("invocationId"));
    }

    private String ledgerHashOf(Reply reply) {
        return jdbc.queryForObject("SELECT resolved_prompt_hash FROM invocation_ledger WHERE id = ?::uuid",
                String.class, reply.text("invocationId"));
    }

    private int versionOfHash(String tenant, String hash) {
        return jdbc.queryForObject("SELECT prompt_version FROM invocation_ledger WHERE tenant_id = ? "
                + "AND resolved_prompt_hash = ? LIMIT 1", Integer.class, tenant, hash);
    }
}
