// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.prompt;

/** Another request changed the same prompt at the same moment; the caller can re-read and retry. */
public class ConcurrentPromptChangeException extends RuntimeException {

    public ConcurrentPromptChangeException(String message, Throwable cause) {
        super(message, cause);
    }
}
