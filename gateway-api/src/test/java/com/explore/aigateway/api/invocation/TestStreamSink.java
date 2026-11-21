// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.invocation;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A sink for tests. It records tokens and can play a client: leave after N tokens (the next write fails, as a
 * closed socket does) or be slow (every token write blocks for a while).
 */
final class TestStreamSink implements StreamSink {

    final List<String> tokens = new CopyOnWriteArrayList<>();
    final AtomicInteger heartbeats = new AtomicInteger();
    private final int failAfterTokens;
    private final long tokenBlockMillis;
    private volatile boolean gone;

    /** A client that stays to the end. */
    TestStreamSink() {
        this(-1, 0);
    }

    TestStreamSink(int failAfterTokens, long tokenBlockMillis) {
        this.failAfterTokens = failAfterTokens;
        this.tokenBlockMillis = tokenBlockMillis;
    }

    static TestStreamSink leavesAfter(int tokens) {
        return new TestStreamSink(tokens, 0);
    }

    static TestStreamSink slow(long millisPerToken) {
        return new TestStreamSink(-1, millisPerToken);
    }

    void disconnect() {
        gone = true;
    }

    @Override
    public void routed(String modelKey, UUID correlationId) {
    }

    @Override
    public void token(String text) throws IOException {
        if (failAfterTokens >= 0 && tokens.size() >= failAfterTokens) {
            throw new IOException("Broken pipe");
        }
        if (tokenBlockMillis > 0) {
            try {
                Thread.sleep(tokenBlockMillis);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted");
            }
        }
        tokens.add(text);
    }

    @Override
    public void heartbeat() throws IOException {
        if (failAfterTokens >= 0 && tokens.size() >= failAfterTokens) {
            throw new IOException("Broken pipe");
        }
        heartbeats.incrementAndGet();
    }

    @Override
    public boolean clientGone() {
        return gone;
    }
}
