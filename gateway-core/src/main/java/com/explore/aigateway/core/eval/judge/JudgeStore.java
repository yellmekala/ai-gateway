package com.explore.aigateway.core.eval.judge;

import java.util.Optional;
import java.util.UUID;

/** Insert-only, tenant-scoped persistence for judge records. Another tenant's record is absent. */
public interface JudgeStore {

    void insert(JudgeRun run);

    Optional<JudgeRun> findForEvalRun(String tenantId, UUID evalRunId);
}
