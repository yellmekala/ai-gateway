// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.redis;

import io.lettuce.core.ClientOptions;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisConnectionException;
import io.lettuce.core.RedisException;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.TimeoutOptions;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import io.lettuce.core.pubsub.RedisPubSubAdapter;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.codec.RedisCodec;
import io.lettuce.core.codec.StringCodec;

import java.time.Duration;
import java.util.Objects;

/**
 * One Redis endpoint, connected lazily and failing fast.
 * <ul>
 *   <li>Startup never needs Redis. A gateway that cannot reach Redis must still boot, report not
 *       ready, and answer {@code GOVERNANCE_UNAVAILABLE}; it must not crash-loop.</li>
 *   <li>Commands are rejected while disconnected instead of being queued. Queued commands would turn
 *       an outage into a pile of requests waiting on a timeout, holding threads, with an outcome
 *       nobody can reason about.</li>
 *   <li>Every command has an explicit timeout. A timed-out write has an unknown outcome (the Phase 0
 *       spike proved the server may have applied it), which is why projections are versioned.</li>
 *   <li>Connecting is bounded too, and a failed attempt is not repeated for {@link #RETRY_AFTER}.
 *       Lettuce's default connect timeout is ten seconds. If Redis is not refusing but silent (a
 *       dropped route, a blackholed address), every request thread would otherwise queue behind one
 *       ten-second attempt after another. Here a thread fails at once, and one thread per interval
 *       probes.</li>
 * </ul>
 * The budget projection and the L2 cache each get their own connector, and may point at different
 * Redis instances: the two namespaces have opposite failure semantics (ADR-3).
 */
public final class RedisConnector implements AutoCloseable {

    /** A Redis that takes longer than this to accept a connection is treated as down. */
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(1);
    /** After a failed connect, threads fail at once for this long before one tries again. */
    static final Duration RETRY_AFTER = Duration.ofSeconds(1);

    private final RedisClient client;
    private final Object connectLock = new Object();
    private volatile StatefulRedisConnection<String, String> strings;
    private volatile StatefulRedisConnection<String, byte[]> bytes;
    private volatile StatefulRedisPubSubConnection<String, String> pubSub;
    /** nanoTime has an arbitrary origin and may be negative, so "now" is the starting point, not zero. */
    private volatile long retryNotBeforeNanos = System.nanoTime();

    public RedisConnector(String uri, Duration commandTimeout) {
        RedisURI redisUri = RedisURI.create(Objects.requireNonNull(uri, "uri"));
        redisUri.setTimeout(commandTimeout);
        this.client = RedisClient.create(redisUri);
        this.client.setOptions(ClientOptions.builder()
                .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                .autoReconnect(true)
                .socketOptions(SocketOptions.builder().connectTimeout(CONNECT_TIMEOUT).build())
                .timeoutOptions(TimeoutOptions.enabled(commandTimeout))
                .build());
    }

    public RedisCommands<String, String> strings() {
        StatefulRedisConnection<String, String> c = strings;
        if (c != null && c.isOpen()) {
            return c.sync();
        }
        synchronized (connectLock) {
            if (strings == null || !strings.isOpen()) {
                strings = connect(() -> client.connect(StringCodec.UTF8));
            }
            return strings.sync();
        }
    }

    /** String keys, binary values: for ciphertext. */
    public RedisCommands<String, byte[]> binary() {
        StatefulRedisConnection<String, byte[]> c = bytes;
        if (c != null && c.isOpen()) {
            return c.sync();
        }
        synchronized (connectLock) {
            if (bytes == null || !bytes.isOpen()) {
                bytes = connect(() -> client.connect(RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE)));
            }
            return bytes.sync();
        }
    }

    /** Fire-and-forget fan-out. The number of receivers is returned; zero is normal and not an error. */
    public long publish(String channel, String message) {
        return strings().publish(channel, message);
    }

    /**
     * Subscribes to every channel matching {@code pattern} and calls {@code listener} with (channel, message). The
     * connection is created once and Lettuce re-subscribes it after a reconnect; messages published while it was
     * disconnected are gone, which is the contract of pub/sub and why the console treats the feed as a hint.
     */
    public void psubscribe(String pattern, java.util.function.BiConsumer<String, String> listener) {
        synchronized (connectLock) {
            if (pubSub == null || !pubSub.isOpen()) {
                pubSub = connect(() -> client.connectPubSub(StringCodec.UTF8));
                pubSub.addListener(new RedisPubSubAdapter<String, String>() {
                    @Override
                    public void message(String pattern, String channel, String message) {
                        listener.accept(channel, message);
                    }
                });
            }
            pubSub.sync().psubscribe(pattern);
        }
    }

    /** Called with the lock held: at most one connect attempt at a time, and none inside the back-off. */
    private <T> T connect(java.util.function.Supplier<T> attempt) {
        if (System.nanoTime() - retryNotBeforeNanos < 0) {
            throw new RedisConnectionException("Redis connect failed a moment ago; not retrying yet");
        }
        try {
            return attempt.get();
        } catch (RedisException e) {
            retryNotBeforeNanos = System.nanoTime() + RETRY_AFTER.toNanos();
            throw e;
        }
    }

    @Override
    public void close() {
        if (strings != null) {
            strings.close();
        }
        if (pubSub != null) {
            pubSub.close();
        }
        if (bytes != null) {
            bytes.close();
        }
        client.shutdown();
    }
}
