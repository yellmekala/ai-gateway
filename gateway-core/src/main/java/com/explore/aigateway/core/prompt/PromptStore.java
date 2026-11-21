// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.prompt;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistence port for the prompt registry. Every method takes the tenant; there is no lookup by
 * prompt id alone, because two tenants may both own a prompt called {@code recon.summary}.
 * <p>
 * There is no method that changes content. {@link #changeStatus} is the only write after insert,
 * and the database rejects anything else (V2 trigger), so this interface is not the only guard.
 */
public interface PromptStore {

    /** Summary of each prompt a tenant owns: latest version, and the active one if any. */
    record PromptSummary(String promptId, int latestVersion, Integer activeVersion) {
    }

    /**
     * Inserts the next version number for this prompt. Two concurrent inserts for the same prompt
     * both pick the same number and one fails on the unique constraint with
     * {@link ConcurrentPromptChangeException}; callers that lock first (see
     * {@link #lockVersions}) never see that unless the prompt is brand new.
     */
    PromptVersion insertNextVersion(String tenantId, PromptDefinition definition, String createdBy, Instant createdAt);

    Optional<PromptVersion> findVersion(String tenantId, String promptId, int version);

    Optional<PromptVersion> findActive(String tenantId, String promptId);

    List<PromptVersion> listVersions(String tenantId, String promptId);

    List<PromptSummary> listPrompts(String tenantId);

    /**
     * Locks every version row of one prompt ({@code SELECT ... FOR UPDATE}) and returns them in
     * version order. Must run inside a transaction; the lock is what serialises promotions.
     */
    List<PromptVersion> lockVersions(String tenantId, String promptId);

    /** {@code activatedAt} null keeps the stored value. */
    void changeStatus(String tenantId, UUID versionId, PromptStatus status, Instant activatedAt);

    /**
     * Makes a version ACTIVE and records the evaluation run that cleared it ({@code activation_eval_run}).
     * {@code evalRunId} is null for a rollback to a version that was cleared the first time it went live.
     * Like {@link #changeStatus}, only legal inside the promotion transaction.
     */
    void activate(String tenantId, UUID versionId, Instant activatedAt, UUID evalRunId);
}
