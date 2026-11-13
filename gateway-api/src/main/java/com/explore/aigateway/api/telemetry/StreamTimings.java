package com.explore.aigateway.api.telemetry;

import com.explore.aigateway.core.invocation.InvocationStatus;

/**
 * Plan 13.1: where a finished stream reports its timing, once, after its ledger row has committed.
 * <p>
 * Called from the same terminal that wrote the row, so a stream is timed exactly as often as it is recorded. The
 * arguments are a catalogue model key and an enum; never a tenant, an id or any text.
 */
public interface StreamTimings {

    /** Records nothing: for tests and contexts without metrics. */
    StreamTimings NONE = (modelKey, outcome, firstTokenMs, durationMs) -> {
    };

    /**
     * @param modelKey     the catalogue model that streamed, or null if none was reached
     * @param outcome      the ledger row's status
     * @param firstTokenMs provider send to the first content chunk; null when the stream ended before one
     * @param durationMs   provider send to the terminal
     */
    void streamEnded(String modelKey, InvocationStatus outcome, Integer firstTokenMs, int durationMs);
}
