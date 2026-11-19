// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.ledger;

/**
 * How long a ledger row is kept. Retention works by dropping whole monthly partitions, so the class
 * is recorded per row and the drop job only removes a partition once every class in it has expired.
 */
public enum RetentionClass {
    STANDARD,
    EXTENDED
}
