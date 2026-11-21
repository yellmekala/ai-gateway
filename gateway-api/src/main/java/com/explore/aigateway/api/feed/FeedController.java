// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.feed;

import com.explore.aigateway.api.security.TenantContextFactory;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Clock;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicReference;

/**
 * {@code GET /api/v1/feed}: server-sent hints that ledger rows were written for the caller's tenant (plan 9.5).
 * <p>
 * The first event is {@code hello}, carrying the server time and whether the Redis subscription is up. There is no
 * {@code Last-Event-ID} replay because there is nothing to replay from: a client that reconnects reads the ledger
 * from its own last-seen time, and that read, not the feed, is what it shows as the record. The connection closes
 * after {@code gateway.console.feed-max-life} so an expired token cannot hold a stream open.
 */
@RestController
@RequestMapping("/api/v1")
public class FeedController {

    private final LiveFeed feed;
    private final TenantContextFactory tenants;
    private final Clock clock;

    public FeedController(LiveFeed feed, TenantContextFactory tenants, Clock clock) {
        this.feed = feed;
        this.tenants = tenants;
        this.clock = clock;
    }

    @GetMapping(path = "/feed", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter feed() {
        String tenant = tenants.current().tenantId();
        SseEmitter emitter = new SseEmitter(feed.maxLife().toMillis());
        LiveFeed.Handle handle = feed.subscribe(tenant, json -> json == null
                ? send(emitter, SseEmitter.event().comment("probe"))
                : send(emitter, SseEmitter.event().name("call").data(json, MediaType.APPLICATION_JSON)));
        AtomicReference<ScheduledFuture<?>> beat = new AtomicReference<>();
        Runnable cleanup = () -> {
            handle.close();
            ScheduledFuture<?> f = beat.get();
            if (f != null) {
                f.cancel(false);
            }
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(() -> {
            cleanup.run();
            emitter.complete();
        });
        emitter.onError(e -> cleanup.run());
        send(emitter, SseEmitter.event().name("hello").reconnectTime(2000).data(
                "{\"live\":" + handle.live() + ",\"serverTime\":\"" + clock.instant()
                        + "\",\"delivery\":\"best-effort; read the ledger after reconnecting\"}",
                MediaType.APPLICATION_JSON));
        beat.set(feed.scheduleHeartbeat(() -> send(emitter, SseEmitter.event().comment("keep-alive"))));
        return emitter;
    }

    /** False when the connection is gone; the emitter is then completed and its subscription closed. */
    private static boolean send(SseEmitter emitter, SseEmitter.SseEventBuilder event) {
        try {
            emitter.send(event);
            return true;
        } catch (IOException | IllegalStateException e) {
            try {
                emitter.completeWithError(e);
            } catch (IllegalStateException ignored) {
                // Already completed.
            }
            return false;
        }
    }
}
