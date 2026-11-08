package com.explore.aigateway.core.provider;

import com.explore.aigateway.core.invocation.CompletionResult;

/**
 * Callback for streamed completions. Streaming lifecycle (settlement at termination, partial
 * streams) is Phase 7; the port carries it from Phase 1 so adapters are written against the full
 * shape once.
 */
public interface StreamListener {

    void onChunk(String text);

    void onComplete(CompletionResult result);

    void onError(Throwable error);
}
