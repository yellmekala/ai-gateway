// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.stream;

import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.UsageReport;
import com.explore.aigateway.core.provider.FailureClassification;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The state of one stream, safe to touch from the provider thread, the writer thread and a container callback
 * at once.
 * <p>
 * The one rule: <b>the first terminal wins</b>. A client disconnect, an overrun, a deadline and a provider
 * failure can all fire within microseconds of each other; whichever is recorded first is the stream's end, the
 * others are told they lost, and the ledger row is written once from the winner.
 * <p>
 * It also holds what the settlement needs and nothing the log may see: the received text (bounded), the chunk
 * count and the usage the provider reported. {@code toString} prints none of it.
 */
public final class StreamLifecycle {

    /** The recorded end. {@code failure} is set only for {@link StreamEnd#PROVIDER_FAILED}. */
    public record Terminal(StreamEnd end, FailureClassification failure) {

        public Terminal {
            Objects.requireNonNull(end, "end");
            if ((end == StreamEnd.PROVIDER_FAILED) != (failure != null)) {
                throw new IllegalArgumentException("a classification goes with PROVIDER_FAILED and nothing else");
            }
        }
    }

    /** What happened to a chunk offered to {@link #accept}. */
    public enum Accepted {
        YES,
        /** The output cap was hit; the stream has been ended as an overrun. */
        OVER_CAP,
        /** The stream was already over; the chunk was dropped. */
        CLOSED
    }

    private final int maxChars;
    private final AtomicReference<Terminal> terminal = new AtomicReference<>();
    private final StringBuilder text = new StringBuilder();
    private int chunks;
    private UsageReport usage;
    private FinishReason finishReason;

    public StreamLifecycle(int maxChars) {
        if (maxChars < 1) {
            throw new IllegalArgumentException("maxChars must be positive");
        }
        this.maxChars = maxChars;
    }

    public boolean open() {
        return terminal.get() == null;
    }

    /** True for the caller that recorded the end; false when the stream had already ended another way. */
    public boolean terminate(StreamEnd end) {
        return terminate(new Terminal(end, null));
    }

    public boolean terminate(FailureClassification failure) {
        return terminate(new Terminal(StreamEnd.PROVIDER_FAILED, failure));
    }

    private boolean terminate(Terminal end) {
        return terminal.compareAndSet(null, end);
    }

    public Terminal terminal() {
        return terminal.get();
    }

    /** Records a chunk the provider produced. Past the cap the stream ends as an overrun instead of growing. */
    public synchronized Accepted accept(String chunk) {
        if (!open()) {
            return Accepted.CLOSED;
        }
        if (text.length() + chunk.length() > maxChars) {
            terminate(StreamEnd.OVERRUN);
            return Accepted.OVER_CAP;
        }
        text.append(chunk);
        chunks++;
        return Accepted.YES;
    }

    public synchronized void usage(UsageReport reported) {
        this.usage = reported;
    }

    public synchronized void finishReason(FinishReason reason) {
        this.finishReason = reason;
    }

    public synchronized int chunks() {
        return chunks;
    }

    public synchronized String text() {
        return text.toString();
    }

    public synchronized UsageReport usage() {
        return usage;
    }

    public synchronized FinishReason finishReason() {
        return finishReason;
    }

    @Override
    public String toString() {
        return "StreamLifecycle[terminal=" + terminal.get() + ", chunks=" + chunks() + ", text=<redacted>]";
    }
}
