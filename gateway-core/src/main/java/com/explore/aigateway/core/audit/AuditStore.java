// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.audit;

/** Append-only. There is no read port yet; the console reads audit in Phase 9. */
public interface AuditStore {

    void append(AuditEvent event);
}
