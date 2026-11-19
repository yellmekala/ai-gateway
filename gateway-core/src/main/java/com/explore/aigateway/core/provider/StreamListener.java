// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.provider;

import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.UsageReport;

/**
 * Callback for a streamed completion. The adapter calls it on the thread that runs {@code stream}, and
 * {@code stream} returns only when the call is over, so a caller that wants to cancel does it from another
 * thread through the handle given to {@link #onOpen}.
 * <p>
 * Exactly one of {@link #onComplete} or {@link #onError} ends a stream that nobody cancelled. A cancelled
 * stream ends with neither: the adapter notices {@link #cancelled()} (or its connection being closed through
 * the handle) and returns.
 * <p>
 * Chunk text is a payload. Implementations must not log it, label a metric with it or put it on an event.
 */
public interface StreamListener {

    /**
     * The adapter's way of stopping its own call, offered once the request is in flight: closing the
     * connection is how a stream is cancelled where the provider supports it. Default: not offered.
     */
    default void onOpen(Runnable cancel) {
    }

    void onChunk(String text);

    /**
     * The provider reported usage before the stream ended. OpenAI reports it only in the last chunk, so a stream
     * cut earlier carries none; a provider that reports as it goes lets a cut stream settle on reported numbers.
     */
    default void onUsage(UsageReport usage) {
    }

    /**
     * The provider ended the stream normally. The text was delivered through {@link #onChunk}; the result's
     * output is empty, so the text is held once, by the caller.
     */
    void onComplete(CompletionResult result);

    void onError(Throwable error);

    /** Polled between chunks. True means stop reading and return without calling {@link #onComplete}. */
    default boolean cancelled() {
        return false;
    }
}
