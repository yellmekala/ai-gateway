// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.openai;

/** A response arrived and does not fit the contract: no choices, no message, no text. */
public class ProviderResponseException extends RuntimeException {

    public ProviderResponseException(String reason) {
        super(reason);
    }
}
