// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.feed;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.SseClient;
import com.explore.aigateway.api.support.TestTokens;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 9.5: the live feed is a best-effort hint and the ledger is the record after a reconnect.
 * <p>
 * The test does what the console does: listen, disconnect, let calls happen while away, reconnect, and reconcile by
 * reading the ledger from the last time it saw. The feed does not replay what was missed, and the ledger read returns
 * every row, which is the whole claim.
 */
@DisplayName("Console live feed and reconnect (plan 9.5)")
class ConsoleReconnectIT extends AbstractApiIT {

    private static SseClient.Event nextWithin(SseClient client, long seconds) {
        try {
            return CompletableFuture.supplyAsync(client::next).get(seconds, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError("no feed event within " + seconds + "s", e);
        }
    }

    private SseClient.Event nextCall(SseClient client) {
        for (int i = 0; i < 10; i++) {
            SseClient.Event e = nextWithin(client, 10);
            assertNotNull(e, "the feed closed unexpectedly");
            if ("call".equals(e.name())) {
                return e;
            }
        }
        throw new AssertionError("no call event");
    }

    private JsonNode json(String data) {
        try {
            return objectMapper.readTree(data);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String chatId(String token) {
        Reply reply = chat(token, "feed-" + UUID.randomUUID(), chatBody("feed check"));
        assertEquals(200, reply.status(), reply.body().toString());
        return reply.text("invocationId");
    }

    @Test
    @DisplayName("a call is announced; calls made while disconnected are not replayed; the ledger has all of them")
    void ledgerIsAuthoritativeAfterReconnect() {
        String tenant = "tenant-feed-" + UUID.randomUUID();
        String token = TestTokens.consumer(tenant);
        Instant start = Instant.now().minus(1, ChronoUnit.MINUTES);

        String seenId;
        Instant lastSeen;
        try (SseClient feed = SseClient.openGet(port, "/api/v1/feed", token)) {
            assertEquals(200, feed.status());
            SseClient.Event hello = nextWithin(feed, 10);
            assertEquals("hello", hello.name());
            assertTrue(json(hello.data()).get("live").asBoolean(), "Redis is up, so the feed is live");

            String id = chatId(token);
            JsonNode call = json(nextCall(feed).data());
            assertEquals(id, call.get("id").asText());
            assertEquals("OK", call.get("status").asText());
            assertFalse(call.has("tenantId"), "the channel carries the tenant, the message does not");
            assertFalse(call.has("actualCostUsd"));
            seenId = id;
            lastSeen = Instant.parse(call.get("at").asText());
        }

        // Away: three calls the feed cannot deliver to anybody.
        Set<String> missed = new HashSet<>();
        for (int i = 0; i < 3; i++) {
            missed.add(chatId(token));
        }

        try (SseClient feed = SseClient.openGet(port, "/api/v1/feed", token)) {
            assertEquals("hello", nextWithin(feed, 10).name());
            String fresh = chatId(token);
            assertEquals(fresh, json(nextCall(feed).data()).get("id").asText(),
                    "the first call event after reconnecting is the new call: nothing missed was replayed");

            // Reconcile from the ledger, as the console does.
            Reply page = get("/api/v1/invocations?from=" + lastSeen + "&to=" + Instant.now().plusSeconds(5)
                    + "&limit=50", token);
            assertEquals(200, page.status(), page.body().toString());
            List<String> ids = new ArrayList<>();
            page.body().get("rows").forEach(r -> ids.add(r.get("id").asText()));
            assertTrue(ids.containsAll(missed), "every call made while disconnected is in the ledger");
            assertTrue(ids.contains(fresh));
        }

        Reply all = get("/api/v1/invocations?from=" + start + "&to=" + Instant.now().plusSeconds(5), token);
        assertEquals(5, all.body().get("rows").size());
        assertEquals(seenId, all.body().get("rows").get(4).get("id").asText(), "newest first");
    }

    @Test
    @DisplayName("a feed hears only its own tenant")
    void feedIsTenantScoped() {
        String mine = "tenant-feed-mine-" + UUID.randomUUID();
        String other = "tenant-feed-other-" + UUID.randomUUID();
        try (SseClient feed = SseClient.openGet(port, "/api/v1/feed", TestTokens.consumer(mine))) {
            assertEquals("hello", nextWithin(feed, 10).name());
            chatId(TestTokens.consumer(other));
            String own = chatId(TestTokens.consumer(mine));
            assertEquals(own, json(nextCall(feed).data()).get("id").asText(),
                    "the other tenant's call was never delivered here");
        }
    }

    @Test
    @DisplayName("the feed needs a token, and a tenant parameter is refused")
    void feedNeedsIdentity() {
        try (SseClient anonymous = SseClient.openGet(port, "/api/v1/feed", null)) {
            assertEquals(401, anonymous.status());
        }
        try (SseClient override = SseClient.openGet(port, "/api/v1/feed?tenantId=someone-else",
                TestTokens.consumer("tenant-feed-x"))) {
            assertEquals(400, override.status());
        }
    }

    @Test
    @DisplayName("past the per-tenant cap, a further feed is 429 with Retry-After")
    void feedConnectionsAreCapped() {
        String tenant = "tenant-feed-cap-" + UUID.randomUUID();
        String token = TestTokens.consumer(tenant);
        List<SseClient> open = new ArrayList<>();
        try {
            for (int i = 0; i < 5; i++) {
                SseClient c = SseClient.openGet(port, "/api/v1/feed", token);
                assertEquals(200, c.status());
                assertEquals("hello", nextWithin(c, 10).name());
                open.add(c);
            }
            try (SseClient sixth = SseClient.openGet(port, "/api/v1/feed", token)) {
                assertEquals(429, sixth.status());
                assertTrue(sixth.headers().containsKey("retry-after"));
                assertTrue(sixth.body().contains("FEED_LIMIT"));
            }
        } finally {
            open.forEach(SseClient::close);
        }
    }

    @Test
    @DisplayName("closed feeds do not hold the cap: a reconnect right after closing is accepted, not 429")
    void closedFeedsReleaseTheCap() {
        String token = TestTokens.consumer("tenant-feed-release-" + UUID.randomUUID());
        for (int round = 0; round < 3; round++) {
            List<SseClient> open = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                SseClient c = SseClient.openGet(port, "/api/v1/feed", token);
                assertEquals(200, c.status(), "round " + round + ", feed " + i);
                assertEquals("hello", nextWithin(c, 10).name());
                open.add(c);
            }
            open.forEach(SseClient::close);
        }
    }
}
