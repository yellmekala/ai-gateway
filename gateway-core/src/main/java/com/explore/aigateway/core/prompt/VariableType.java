// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.prompt;

/**
 * Types a template variable can declare. Deliberately small: every value is substituted as text, so
 * the type exists to validate input, not to drive formatting or logic.
 */
public enum VariableType {
    STRING,
    INTEGER,
    ENUM
}
