// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.error;

import org.springframework.http.HttpStatus;

import java.util.UUID;

/**
 * A failure the API answers deliberately, with a stable code and status.
 * <p>
 * Thrown by the invocation service for idempotency conflicts and terminal provider failures, and by
 * lookups for "not found". Cross-tenant access uses {@link #notFound} like any other miss: a 403
 * would confirm that the id exists for somebody else.
 */
public class GatewayException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final UUID correlationId;
    private final UUID invocationId;

    public GatewayException(HttpStatus status, String code, String message, UUID correlationId, UUID invocationId) {
        super(message);
        this.status = status;
        this.code = code;
        this.correlationId = correlationId;
        this.invocationId = invocationId;
    }

    private Long retryAfterSeconds;
    private java.util.Map<String, Object> details;

    /** Structured, payload-free facts for the caller: ids, codes, counts. Never prompt or response text. */
    public GatewayException withDetails(java.util.Map<String, Object> details) {
        this.details = details;
        return this;
    }

    /** Sets a {@code Retry-After} header: a budget reset, an overload, a tenant cap. */
    public GatewayException retryAfter(long seconds) {
        this.retryAfterSeconds = Math.max(1, seconds);
        return this;
    }

    public Long retryAfterSeconds() {
        return retryAfterSeconds;
    }

    public static GatewayException notFound(String what) {
        return new GatewayException(HttpStatus.NOT_FOUND, "NOT_FOUND", what + " not found.", null, null);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public ApiError toApiError() {
        return ApiError.of(code, getMessage(), correlationId, invocationId, details);
    }
}
