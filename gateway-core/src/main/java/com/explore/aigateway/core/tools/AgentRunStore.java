// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.tools;

import java.time.Instant;

/**
 * Step and token counters for agent runs (D1.3.1, ADR-24). Postgres is the store, as for the budget (ADR-11): the
 * step is admitted by one conditional statement, and tokens are added inside the transaction that writes the step's
 * ledger row, so the counter and the evidence cannot disagree.
 * <p>
 * Every method is tenant-scoped: the same run id under two tenants is two runs.
 */
public interface AgentRunStore {

    /** What the run has used, after the step was admitted or at the moment it was refused. */
    record RunUsage(int steps, long tokens) {
    }

    sealed interface Admission {

        RunUsage usage();

        record Admitted(RunUsage usage) implements Admission {
        }

        /** {@code limit} names which limit refused it: {@code STEPS} or {@code TOKENS}. */
        record Refused(RunUsage usage, String limit) implements Admission {
        }
    }

    /** Counts one more step if the run is under both limits; otherwise counts nothing and says which limit refused. */
    Admission admitStep(String tenantId, String agentRunId, AgentRunLimits limits, Instant now);

    /** Gives back a step that was admitted but never became an invocation (an idempotency conflict or replay). */
    void returnStep(String tenantId, String agentRunId, Instant now);

    /** Adds the tokens a step was charged for. Called inside the ledger row's transaction. */
    void addTokens(String tenantId, String agentRunId, long tokens, Instant now);
}
