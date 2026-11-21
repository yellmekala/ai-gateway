// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.invocation;

import java.io.IOException;
import java.util.UUID;

/**
 * Where a stream's events go. The web layer implements it over an SSE emitter; tests implement it over a list.
 * <p>
 * Every method that writes throws {@link IOException} when the client is gone, which is how a disconnect is
 * noticed: a write that fails. {@link #clientGone()} is the container telling us the same thing without a write.
 * Text passed to {@link #token} is a payload: implementations must not log it.
 */
public interface StreamSink {

    void routed(String modelKey, UUID correlationId) throws IOException;

    void token(String text) throws IOException;

    /** A write with no content, sent when nothing else has been for a while, so a vanished client is noticed. */
    void heartbeat() throws IOException;

    /** True once the container has reported that the client's connection is over. */
    boolean clientGone();
}
