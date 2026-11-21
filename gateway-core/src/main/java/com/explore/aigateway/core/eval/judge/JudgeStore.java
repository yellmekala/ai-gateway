// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval.judge;

import java.util.Optional;
import java.util.UUID;

/** Insert-only, tenant-scoped persistence for judge records. Another tenant's record is absent. */
public interface JudgeStore {

    void insert(JudgeRun run);

    Optional<JudgeRun> findForEvalRun(String tenantId, UUID evalRunId);
}
