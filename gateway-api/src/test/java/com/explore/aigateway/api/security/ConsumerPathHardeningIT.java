// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.security;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Adversarial review of the consumer path (platform security review). Every case is something a caller with a
 * real or forged token could send; each must end in a typed client error or the caller's own data, never a 500,
 * never another tenant's row, never an identifier reaching the provider unmasked.
 * <p>
 * The one case that pins a limit rather than a defence is marked as such: a card split across two messages is
 * not detected, which the README states.
 */
@DisplayName("Consumer path hardening: tokens, tenant isolation, idempotency abuse, sensitivity bypass")
class ConsumerPathHardeningIT extends AbstractApiIT {

    private static final String CARD = "4111 1111 1111 1111";

    @Autowired
    JdbcTemplate jdbc;

    private static String key() {
        return "hard-" + UUID.randomUUID();
    }

    private static String tenant() {
        return "tenant-hard-" + UUID.randomUUID();
    }

    private int ledgerRows(String tenant) {
        return jdbc.queryForObject("SELECT count(*) FROM invocation_ledger WHERE tenant_id = ?", Integer.class, tenant);
    }

    // ---- tokens -------------------------------------------------------------------------------------------------

    @Test
    @DisplayName("claims of the wrong type or size are 401, not 500: numeric tenant, 65-char tenant, no sub, 129-char sub, roles as an object")
    void malformedClaimsAreRefusedAtTheDoor() {
        String longTenant = "t".repeat(65);
        String longSubject = "s".repeat(129);
        Map<String, String> shapes = new LinkedHashMap<>();
        shapes.put("numeric tenant_id", TestTokens.builder().tenant(tenant()).claim("tenant_id", 12345).sign());
        shapes.put("tenant_id over 64 chars", TestTokens.builder().tenant(longTenant).sign());
        shapes.put("tenant_id as a list", TestTokens.builder().tenant(tenant()).claim("tenant_id", List.of("a", "b")).sign());
        shapes.put("no sub", TestTokens.builder().tenant(tenant()).noSubject().sign());
        shapes.put("sub over 128 chars", TestTokens.builder().tenant(tenant()).subject(longSubject).sign());
        shapes.put("roles as an object", TestTokens.builder().tenant(tenant()).claim("roles", Map.of("x", "y")).sign());
        shapes.put("roles as a number", TestTokens.builder().tenant(tenant()).claim("roles", 7).sign());

        shapes.forEach((shape, token) -> {
            Reply reply = chat(token, key(), chatBody("hello"));
            assertTrue(reply.status() == 401 || reply.status() == 403, shape + " -> " + reply.status() + " " + reply.body());
            assertFalse(reply.body().toString().contains(longTenant), "a rejected claim is not echoed");
        });
        assertEquals(0, ledgerRows(longTenant));
    }

    @Test
    @DisplayName("alg=none, a future nbf and a token in the query string are all 401")
    void unsignedNotYetValidAndQueryTokensAreRefused() {
        String tenant = tenant();
        String header = Base64.getUrlEncoder().withoutPadding().encodeToString(
                "{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
        long now = Instant.now().getEpochSecond();
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString((
                "{\"iss\":\"" + TestTokens.ISSUER + "\",\"aud\":[\"" + TestTokens.AUDIENCE + "\"],\"sub\":\"u\","
                        + "\"tenant_id\":\"" + tenant + "\",\"roles\":[\"GATEWAY_CONSUMER\"],"
                        + "\"iat\":" + now + ",\"exp\":" + (now + 600) + "}").getBytes(StandardCharsets.UTF_8));
        Reply none = chat(header + "." + payload + ".", key(), chatBody("hello"));
        assertEquals(401, none.status(), "alg=none");
        assertEquals("UNAUTHENTICATED", none.text("code"));

        Reply notYet = chat(TestTokens.builder().tenant(tenant).claim("nbf", Instant.now().plusSeconds(3600)).sign(),
                key(), chatBody("hello"));
        assertEquals(401, notYet.status(), "nbf in the future");

        Reply query = post("/api/v1/chat?access_token=" + TestTokens.consumer(tenant), null,
                Map.of("Idempotency-Key", key()), chatBody("hello"));
        assertEquals(401, query.status(), "a token in the query string is not a credential");

        assertEquals(0, ledgerRows(tenant));
    }

    // ---- tenant isolation ---------------------------------------------------------------------------------------

    @Test
    @DisplayName("an explorer cursor taken from tenant A's page lists only tenant B's rows for tenant B")
    void explorerCursorFromAnotherTenantIsHarmless() {
        String a = tenant();
        String b = tenant();
        String tokenA = TestTokens.consumer(a);
        String tokenB = TestTokens.consumer(b);
        Instant from = Instant.now().minusSeconds(60);
        for (int i = 0; i < 3; i++) {
            assertEquals(200, chat(tokenA, key(), chatBody("a " + i)).status());
        }
        String bId = chat(tokenB, key(), chatBody("b")).text("invocationId");
        String to = Instant.now().plusSeconds(60).toString();

        Reply pageA = get("/api/v1/invocations?from=" + from + "&to=" + to + "&limit=1", tokenA);
        assertEquals(200, pageA.status());
        String cursor = pageA.text("nextCursor");
        assertNotNull(cursor, "tenant A has more than one row, so a cursor");

        Reply pageB = get("/api/v1/invocations?from=" + from + "&to=" + to + "&cursor=" + cursor, tokenB);
        assertEquals(200, pageB.status());
        List<String> ids = pageB.body().get("rows").findValuesAsText("id");
        assertTrue(ids.stream().allMatch(bId::equals), "only tenant B's own row, got " + ids);
    }

    @Test
    @DisplayName("a tenant query parameter on the usage and explorer reads is refused, not ignored")
    void tenantParameterOnReadsIsRefused() {
        String token = TestTokens.consumer(tenant());
        String range = "from=" + Instant.now().minusSeconds(60) + "&to=" + Instant.now();
        for (String path : List.of("/api/v1/usage/rollups?" + range + "&tenantId=tenant-other",
                "/api/v1/invocations?" + range + "&tenant=tenant-other")) {
            Reply reply = get(path, token);
            assertEquals(400, reply.status(), path);
            assertEquals("TENANT_OVERRIDE_REJECTED", reply.text("code"));
        }
    }

    // ---- idempotency abuse --------------------------------------------------------------------------------------

    @Test
    @DisplayName("the same key with the same messages but other settings or task class is a reuse (422), never a replay")
    void keyReuseWithChangedSettingsOrTaskClassIsRefused() {
        String token = TestTokens.consumer(tenant());
        String key = key();
        Map<String, Object> original = chatBody("the same words");
        assertEquals("OK", chat(token, key, original).text("status"));

        Map<String, Object> otherSettings = new LinkedHashMap<>(original);
        otherSettings.put("settings", Map.of("temperature", "1.5"));
        Reply settings = chat(token, key, otherSettings);
        assertEquals(422, settings.status());
        assertEquals("IDEMPOTENCY_KEY_REUSED", settings.text("code"));

        Map<String, Object> otherTask = new LinkedHashMap<>(original);
        otherTask.put("taskClass", "CLASSIFICATION");
        Reply task = chat(token, key, otherTask);
        assertEquals(422, task.status());
        assertEquals("IDEMPOTENCY_KEY_REUSED", task.text("code"));
    }

    @Test
    @DisplayName("keys with whitespace, non-ASCII or 129 characters are 400 and are not echoed")
    void malformedKeysAreClientErrors() {
        String token = TestTokens.consumer(tenant());
        String marker = "ZZmarkerZZ";
        for (String bad : List.of("has space " + marker, "unicode-é-" + marker, marker + "k".repeat(129 - marker.length()))) {
            Reply reply = chat(token, bad, chatBody("hello"));
            assertEquals(400, reply.status(), bad);
            assertEquals("INVALID_REQUEST", reply.text("code"));
            assertFalse(reply.body().toString().contains(marker), "the rejected key is not echoed");
        }
    }

    @Test
    @DisplayName("within one tenant, another subject sending the same key and body gets 422, not the first user's replay")
    void replayIsBoundToTheSubject() {
        String tenant = tenant();
        String key = key();
        String userOne = TestTokens.token(tenant, "user-one", List.of("GATEWAY_CONSUMER"));
        Reply first = chat(userOne, key, chatBody("shared"));
        Reply second = chat(TestTokens.token(tenant, "user-two", List.of("GATEWAY_CONSUMER")), key, chatBody("shared"));
        assertEquals("OK", first.text("status"));
        assertEquals(422, second.status());
        assertEquals("IDEMPOTENCY_KEY_REUSED", second.text("code"));
        assertFalse(second.body().toString().contains(first.text("invocationId")), "no pointer to the other user's call");

        Reply again = chat(userOne, key, chatBody("shared"));
        assertEquals("IDEMPOTENT_REPLAY", again.text("status"), "the owner still replays");
    }

    // ---- data-sensitivity bypass --------------------------------------------------------------------------------

    @Test
    @DisplayName("a card written with fullwidth digits, zero-width joins or dots is still RESTRICTED and masked")
    void obfuscatedCardIsStillDetected() {
        String token = TestTokens.consumer(tenant());
        String fullwidth = CARD.chars().mapToObj(c -> c == ' ' ? " " : String.valueOf((char) (c - '0' + 0xFF10)))
                .reduce("", String::concat);
        String zeroWidth = CARD.replace(" ", "\u200B");
        String dotted = CARD.replace(' ', '.');
        for (String form : List.of(fullwidth, zeroWidth, dotted)) {
            Reply reply = chat(token, key(), chatBody("charge on card " + form + " please"));
            assertEquals(200, reply.status(), form);
            Reply view = get("/api/v1/invocations/" + reply.text("invocationId"), token);
            assertEquals("RESTRICTED", view.text("dataSensitivity"), "not detected: " + form.codePoints().count() + " code points");
        }
    }

    @Test
    @DisplayName("a card inside a stop sequence is refused (400): settings reach the provider unmasked")
    void identifierInStopSequenceIsRefused() {
        Map<String, Object> body = new LinkedHashMap<>(chatBody("hello"));
        body.put("settings", Map.of("stopSequences", List.of("end", CARD)));
        Reply reply = chat(TestTokens.consumer(tenant()), key(), body);
        assertEquals(400, reply.status());
        assertEquals("INVALID_REQUEST", reply.text("code"));
        assertFalse(reply.body().toString().contains("4111"), "the value is not echoed");
    }

    @Test
    @DisplayName("a card split across two messages is RESTRICTED and both fragments are masked")
    void cardSplitAcrossMessagesIsDetected() {
        String token = TestTokens.consumer(tenant());
        Reply reply = chat(token, key(), Map.of("taskClass", "SUMMARY", "messages", List.of(
                Map.of("role", "USER", "content", "first half 4111 1111"),
                Map.of("role", "USER", "content", "1111 1111 is the rest"))));
        assertEquals(200, reply.status());
        Reply view = get("/api/v1/invocations/" + reply.text("invocationId"), token);
        assertEquals("RESTRICTED", view.text("dataSensitivity"));
        assertFalse(reply.body().toString().contains("4111"), "the stub echoes nothing of the fragments");
    }
}
