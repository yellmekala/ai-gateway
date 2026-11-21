// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.bedrock;

/** Bedrock answered and the answer is not a completion. The message is a fixed phrase, never response text. */
final class BedrockResponseException extends RuntimeException {
    BedrockResponseException(String reason) {
        super(reason, null, false, false);
    }
}
