// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.feed;

import com.explore.aigateway.adapters.redis.RedisConnector;
import com.explore.aigateway.api.config.ConsoleProperties;
import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.api.ledger.LedgerCommitListener;
import com.explore.aigateway.core.ledger.LedgerEntry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * The console's live feed: a Redis pub/sub hint that a ledger row was written.
 * <p>
 * <strong>Best-effort by design.</strong> Pub/sub has no ordering guarantee across publishers, no replay, no
 * acknowledgement and no memory of a disconnected subscriber. Nothing here pretends otherwise: a message published while
 * a client was not connected is gone, and the client's remedy is to read the ledger (the authoritative record) for the
 * interval it missed. The feed therefore carries only what a row's list view already shows, and only identifiers,
 * enums and a time: no tenant name inside the message (the channel carries it), no text, no cost.
 * <p>
 * Publishing never slows serving. It runs after the ledger transaction commits, on one bounded queue; when the queue
 * is full or Redis is unreachable the message is dropped and counted in the log, because a missed hint costs the
 * console one refresh and a blocked request costs a user.
 * <p>
 * The channel is per tenant, and a subscription is for the caller's own tenant only, from the token.
 */
@Component
public class LiveFeed implements AutoCloseable, LedgerCommitListener {

    private static final Logger log = LoggerFactory.getLogger(LiveFeed.class);
    static final String CHANNEL_PREFIX = "gw:feed:";

    private final RedisConnector redis;
    private final ConsoleProperties properties;
    private final ThreadPoolExecutor publisher = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1000), r -> {
                Thread t = new Thread(r, "live-feed-publisher");
                t.setDaemon(true);
                return t;
            }, new ThreadPoolExecutor.DiscardPolicy());
    private final ScheduledExecutorService heartbeats = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "live-feed-heartbeat");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, Set<Sink>> subscribers = new ConcurrentHashMap<>();
    private final Object listenLock = new Object();
    private volatile boolean listening;

    public LiveFeed(@Qualifier("cacheRedis") RedisConnector redis, ConsoleProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    /** Called by {@code ObservedLedgerStore} after the row's transaction commits. */
    @Override
    public void committed(LedgerEntry row) {
        announce(row);
    }

    /** Queues a hint for the row. Returns at once; never throws. */
    public void announce(LedgerEntry row) {
        String message = "{\"id\":\"" + row.id() + "\",\"status\":\"" + row.status().name() + "\",\"taskClass\":\""
                + row.taskClass().name() + "\",\"modelKey\":" + quoted(row.modelKey()) + ",\"at\":\"" + row.createdAt()
                + "\"}";
        String channel = CHANNEL_PREFIX + row.tenantId();
        try {
            publisher.execute(() -> {
                try {
                    redis.publish(channel, message);
                } catch (RuntimeException e) {
                    log.debug("Live feed hint dropped: {}", e.getClass().getSimpleName());
                }
            });
        } catch (RuntimeException e) {
            log.debug("Live feed hint dropped: {}", e.getClass().getSimpleName());
        }
    }

    /**
     * Registers a receiver for one tenant. Throws 429 past the per-tenant cap. The returned handle must be closed.
     */
    public Handle subscribe(String tenantId, Sink sink) {
        Set<Sink> set = subscribers.computeIfAbsent(tenantId, t -> new CopyOnWriteArraySet<>());
        synchronized (set) {
            if (set.size() >= properties.feedMaxPerTenant()) {
                // A closed browser tab is noticed only when the server next writes to it. Probe before refusing, so
                // connections that are already gone do not hold the cap until the next heartbeat.
                // Two passes: the first write to a socket the peer closed usually succeeds (it only provokes the reset);
                // the write after the reset arrives is the one that fails. Only on the at-cap path, so the pause is rare.
                set.removeIf(s -> !s.send(null));
                pause(Duration.ofMillis(50));
                set.removeIf(s -> !s.send(null));
            }
            if (set.size() >= properties.feedMaxPerTenant()) {
                throw new GatewayException(HttpStatus.TOO_MANY_REQUESTS, "FEED_LIMIT",
                        "Too many live feeds are open for this tenant. Close one, or read the ledger.", null, null)
                        .retryAfter(5);
            }
            set.add(sink);
        }
        return new Handle(tenantId, sink, ensureListening());
    }

    /** True when the Redis subscription is established; false means the feed is degraded and the ledger is the source. */
    private boolean ensureListening() {
        if (listening) {
            return true;
        }
        synchronized (listenLock) {
            if (listening) {
                return true;
            }
            try {
                redis.psubscribe(CHANNEL_PREFIX + "*", this::dispatch);
                listening = true;
            } catch (RuntimeException e) {
                log.warn("Live feed cannot subscribe ({}); clients are told it is degraded",
                        e.getClass().getSimpleName());
            }
            return listening;
        }
    }

    private void dispatch(String channel, String message) {
        if (!channel.startsWith(CHANNEL_PREFIX)) {
            return;
        }
        Set<Sink> set = subscribers.get(channel.substring(CHANNEL_PREFIX.length()));
        if (set != null) {
            set.forEach(s -> s.send(message));
        }
    }

    public ScheduledFuture<?> scheduleHeartbeat(Runnable task) {
        Duration d = properties.feedHeartbeat();
        return heartbeats.scheduleAtFixedRate(task, d.toMillis(), d.toMillis(), TimeUnit.MILLISECONDS);
    }

    public Duration maxLife() {
        return properties.feedMaxLife();
    }

    private static void pause(Duration d) {
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String quoted(String s) {
        return s == null ? "null" : "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    @Override
    public void close() {
        publisher.shutdownNow();
        heartbeats.shutdownNow();
    }

    /**
     * One receiver. {@code send(null)} is a probe (a comment line); the return value says whether the write reached the
     * connection, so a dead receiver can be dropped at once.
     */
    @FunctionalInterface
    public interface Sink {
        boolean send(String messageOrNullForProbe);
    }

    /** One open subscription. */
    public final class Handle implements AutoCloseable {
        private final String tenantId;
        private final Sink sink;
        private final boolean live;

        private Handle(String tenantId, Sink sink, boolean live) {
            this.tenantId = tenantId;
            this.sink = sink;
            this.live = live;
        }

        /** False when Redis was unreachable at subscribe time. */
        public boolean live() {
            return live;
        }

        @Override
        public void close() {
            Set<Sink> set = subscribers.get(tenantId);
            if (set != null) {
                synchronized (set) {
                    set.remove(sink);
                    if (set.isEmpty()) {
                        subscribers.remove(tenantId, set);
                    }
                }
            }
        }
    }
}
