// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.provider;

/**
 * The transport a model lives behind. Routing never selects one of these directly; it selects a
 * model, and the model knows its provider.
 */
public enum ProviderId {
    STUB,
    OPENAI,
    BEDROCK
}
