// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.bedrock;

/** The normalized request asks for something Converse cannot express; it is never sent. Fixed phrase only. */
final class BedrockRequestNotExpressibleException extends RuntimeException {
    BedrockRequestNotExpressibleException(String reason) {
        super(reason, null, false, false);
    }
}
