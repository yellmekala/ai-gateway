// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.dlq;

import org.springframework.http.HttpStatus;

/** A refused dead-letter action, with the HTTP status the API answers with. */
public final class DeadLetterException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public DeadLetterException(HttpStatus status, String code, String message) {
        super(message, null, false, false);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static DeadLetterException notFound() {
        return new DeadLetterException(HttpStatus.NOT_FOUND, "DLQ_NOT_FOUND", "No such dead-letter entry.");
    }

    public static DeadLetterException wrongState(DeadLetter.Status actual) {
        return new DeadLetterException(HttpStatus.CONFLICT, "DLQ_WRONG_STATE",
                "This entry is " + actual + ", which does not allow that action.");
    }

    public static DeadLetterException selfApproval() {
        return new DeadLetterException(HttpStatus.FORBIDDEN, "DLQ_SELF_APPROVAL",
                "The person who requested this cannot approve it. A second person must.");
    }
}
