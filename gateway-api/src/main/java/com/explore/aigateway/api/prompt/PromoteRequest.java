// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.prompt;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * Body of the promote endpoint.
 * <p>
 * {@code candidateChecksum} is the checksum the caller reviewed (it is on the version and diff
 * responses). {@code expectedActiveVersion} is the version the caller believes is active now, or
 * null if they believe none is. Both are required in spirit: a promotion that does not say what it
 * reviewed and what it replaces cannot be checked against either.
 * <p>
 * {@code evalRunId} names the evaluation run that cleared this version (Phase 6). It is required for a version
 * that has never been active, and not needed to roll back to one that was.
 */
public record PromoteRequest(@NotNull @Pattern(regexp = "[0-9a-f]{64}") String candidateChecksum,
                             Integer expectedActiveVersion,
                             java.util.UUID evalRunId) {
}
