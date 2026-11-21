// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.invocation;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.FakeProviderServer;
import com.explore.aigateway.api.support.TestTokens;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RELEASE-BLOCKING (plan 3.6, ADR-12). A post-send timeout is never retried.
 * <p>
 * The whole application runs under the {@code real-provider} profile, with the OpenAI adapter pointed
 * at a local fake that accepts the request and then answers too late. Three attempts are allowed,
 * so if anything in the stack retried on a timeout, the fake would see it. The Phase 3 demo, in test
 * form: one request reaches the provider, so there is at most one charge, not two.
 * <p>
 * The contrast case proves the retry machinery is live: a 503 is retried and the call succeeds.
 */
@ActiveProfiles("real-provider")
@DisplayName("Unknown outcome is never retried (plan 3.6, release-blocking)")
class UnknownOutcomeIT extends AbstractApiIT {

    private static final FakeProviderServer PROVIDER = new FakeProviderServer();
    private static final long READ_TIMEOUT_MS = 500;

    @Autowired
    private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void provider(DynamicPropertyRegistry registry) {
        registry.add("gateway.openai.base-url", PROVIDER::baseUrl);
        registry.add("gateway.openai.api-key", () -> "sk-test-not-a-real-key");
        registry.add("gateway.openai.connect-timeout", () -> "200ms");
        registry.add("gateway.openai.read-timeout", () -> READ_TIMEOUT_MS + "ms");
        registry.add("gateway.provider.max-attempts", () -> "3");
        registry.add("gateway.provider.retry-backoff", () -> "10ms");
    }

    @AfterAll
    static void stop() {
        PROVIDER.close();
    }

    @BeforeEach
    void reset() {
        PROVIDER.reset();
    }

    @Test
    @DisplayName("timeout after send: one request, UNKNOWN_OUTCOME, unpriced, key held, resubmission refused")
    void postSendTimeoutIsNeverRetried() throws InterruptedException {
        String tenant = "tenant-unknown-" + UUID.randomUUID();
        String key = "k-" + UUID.randomUUID();
        PROVIDER.script(new FakeProviderServer.Reply(200, READ_TIMEOUT_MS * 4));

        Reply reply = chat(TestTokens.consumer(tenant), key, chatBody("reconcile account 7"));

        assertEquals(504, reply.status());
        assertEquals("UNKNOWN_OUTCOME", reply.text("code"));

        Map<String, Object> row = jdbc.queryForMap("""
                SELECT status, model_key, provider, execution_certainty, actual_cost_usd, estimated_cost_usd,
                       pricing_version, region, input_tokens
                  FROM invocation_ledger WHERE tenant_id = ?
                """, tenant);
        assertEquals("UNKNOWN_OUTCOME", row.get("status"));
        assertEquals("openai-gpt-4o-mini", row.get("model_key"));
        assertEquals("OPENAI", row.get("provider"));
        assertEquals("UNKNOWN", row.get("execution_certainty"));
        assertNull(row.get("actual_cost_usd"), "unknown is not zero: the provider may have billed");
        assertTrue(((BigDecimal) row.get("estimated_cost_usd")).signum() > 0, "the exposure is on the row");
        assertEquals("openai-list-2024-07", row.get("pricing_version"));
        assertEquals("global", row.get("region"));
        assertNull(row.get("input_tokens"), "no counts claimed for a call nobody saw finish");
        assertEquals("UNKNOWN_OUTCOME", jdbc.queryForObject(
                "SELECT state FROM idempotency_record WHERE tenant_id = ?", String.class, tenant));

        // The client resubmits with the same key: the gateway refuses rather than sending it again.
        Reply again = chat(TestTokens.consumer(tenant), key, chatBody("reconcile account 7"));
        assertEquals(409, again.status());
        assertEquals("IDEMPOTENCY_UNKNOWN_OUTCOME", again.text("code"));

        // Wait past the fake's delay so a late retry, if any existed, would have arrived.
        Thread.sleep(READ_TIMEOUT_MS * 4);
        assertEquals(1, PROVIDER.requestCount(), "ADR-12: one send for one logical call, however many attempts are allowed");
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM invocation_ledger WHERE tenant_id = ?",
                Integer.class, tenant), "the refused resubmission is not an invocation");
    }

    @Test
    @DisplayName("contrast: a 503 is retried, the call succeeds, and the cost is priced from reported usage")
    void retryableFailureIsRetried() {
        String tenant = "tenant-retry-" + UUID.randomUUID();
        PROVIDER.script(new FakeProviderServer.Reply(503, 0));

        Reply reply = chat(TestTokens.consumer(tenant), "k-" + UUID.randomUUID(), chatBody("hello"));

        assertEquals(200, reply.status(), () -> "chat failed: " + reply.body());
        assertEquals(2, PROVIDER.requestCount());
        assertEquals("PROVIDER_REPORTED", reply.body().get("usage").get("source").asText());

        Map<String, Object> row = jdbc.queryForMap("""
                SELECT status, routing_reason, input_tokens, output_tokens, actual_cost_usd, usage_source
                  FROM invocation_ledger WHERE tenant_id = ?
                """, tenant);
        assertEquals("OK", row.get("status"));
        assertTrue(((String) row.get("routing_reason")).contains("attempts=2"));
        assertEquals(21, row.get("input_tokens"));
        // (21 * 0.00015 + 4 * 0.0006) / 1000 at the seeded list price
        assertEquals(0, new BigDecimal("0.00000555").compareTo((BigDecimal) row.get("actual_cost_usd")));
        assertEquals("PROVIDER_REPORTED", row.get("usage_source"));
    }
}
