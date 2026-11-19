// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistence port for datasets and runs. Every method takes the tenant: another tenant's run is
 * absent, not forbidden. Datasets and runs are insert-only; the database refuses updates and deletes.
 */
public interface EvalStore {

    /** Inserts a dataset version. Throws {@link DatasetExistsException} if that version already exists. */
    void insertDataset(String tenantId, EvalDataset dataset, String createdBy, java.time.Instant createdAt);

    Optional<EvalDataset> findDataset(String tenantId, String promptId, int datasetVersion);

    List<Integer> datasetVersions(String tenantId, String promptId);

    void insertRun(EvalRun run);

    Optional<EvalRun> findRun(String tenantId, UUID runId);

    List<EvalRun> runsFor(String tenantId, String promptId, int candidateVersion);

    /** A dataset version is immutable, so writing the same version twice is refused, not merged. */
    class DatasetExistsException extends RuntimeException {
        public DatasetExistsException(String promptId, int version) {
            super("Dataset v" + version + " of " + promptId + " already exists; datasets are immutable.");
        }
    }
}
