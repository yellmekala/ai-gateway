// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.outbox;

/**
 * Append-only from the application's side. The relay (Phase 8) marks rows published; nothing in the
 * request path reads them.
 */
public interface OutboxStore {

    void append(OutboxEvent event);
}
