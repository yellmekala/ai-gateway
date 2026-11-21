// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.error;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * The one error shape this API returns, for every status from 400 to 504, including the ones
 * produced by the security filters before a controller is reached.
 * <p>
 * {@code code} is stable and machine-readable; callers branch on it. {@code message} is for people
 * and may change. {@code invocationId} is present when a ledger row was written, so an operator can
 * find the evidence for a failed call without anyone pasting a prompt into a ticket.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiError(String code, String message, UUID correlationId, UUID invocationId, Instant timestamp,
                       Map<String, Object> details) {

    public static ApiError of(String code, String message) {
        return new ApiError(code, message, null, null, Instant.now(), null);
    }

    public static ApiError of(String code, String message, UUID correlationId, UUID invocationId) {
        return new ApiError(code, message, correlationId, invocationId, Instant.now(), null);
    }

    public static ApiError of(String code, String message, UUID correlationId, UUID invocationId,
                              Map<String, Object> details) {
        return new ApiError(code, message, correlationId, invocationId, Instant.now(), details);
    }
}
