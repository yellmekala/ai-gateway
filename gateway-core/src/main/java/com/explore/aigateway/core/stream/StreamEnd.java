// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.stream;

/**
 * Why a stream stopped. Exactly one is recorded per stream (see {@link StreamLifecycle}).
 */
public enum StreamEnd {
    /** The provider finished and every chunk reached the client. */
    COMPLETED,
    /** The client went away: a write failed or the connection was closed. */
    CLIENT_DISCONNECTED,
    /** The client could not keep up and the bounded buffer stayed full, or the output exceeded its cap. */
    OVERRUN,
    /** The stream ran past its maximum duration. */
    DEADLINE,
    /** The provider failed after the request was sent. */
    PROVIDER_FAILED
}
