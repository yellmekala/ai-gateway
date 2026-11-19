// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.security;

/** Append-only. Called inside the transaction that writes the ledger row, so the two cannot disagree. */
public interface SecurityAuditStore {

    void append(SecurityAuditEntry entry);
}
