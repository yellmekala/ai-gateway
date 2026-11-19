// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.eval;

import com.explore.aigateway.api.support.AbstractApiIT;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D1.2.4, the CI-run drift check: the frozen baseline in gateway-eval is re-run through the real governed path on the
 * stub provider (no key, no spend) and must match what was recorded. A baseline that records a better result than
 * the stub gives breaches and sets the alert metric; a baseline whose prompt checksum does not match is refused.
 */
@DisplayName("Drift against the frozen baseline, stub provider (D1.2.4)")
class EvalDriftIT extends AbstractApiIT {

    static final String FROZEN = "file:../gateway-eval/src/main/resources/baselines/drift.stub-smoke/v1.baseline.json";

    @Autowired
    EvalDriftJob job;

    @Autowired
    MeterRegistry meters;

    private double gauge(String name, String baseline) {
        return meters.get(name).tag("baseline", baseline).gauge().value();
    }

    @Test
    @DisplayName("the frozen baseline re-runs to the recorded result: no drift, breached = 0, calls in the ledger")
    void frozenBaselineHolds() {
        EvalDriftJob.Run run = job.run(FROZEN);
        assertEquals("ok", run.outcome(), String.valueOf(run.report()));
        assertFalse(run.report().breached());
        assertEquals(new BigDecimal("80.00"), run.report().currentScorePct());
        assertTrue(run.report().newlyFailing().isEmpty());
        assertEquals(0.0, gauge("gateway.eval.drift.breached", "drift.stub-smoke@v1"));
        assertEquals(0.0, gauge("gateway.eval.drift.score.delta.pct", "drift.stub-smoke@v1"));
        assertTrue(gauge("gateway.eval.drift.last.success.timestamp.seconds", "drift.stub-smoke@v1") > 0);

        // Governed like any call: one ledger row per case under the drift tenant, and a second run reuses the version.
        Integer rows = evidenceJdbc.queryForObject(
                "SELECT count(*) FROM invocation_ledger WHERE tenant_id = 'eval-drift' AND prompt_id = 'drift.stub-smoke'",
                Integer.class);
        assertTrue(rows != null && rows >= 5);
        assertEquals("ok", job.run(FROZEN).outcome());
        assertEquals(1, evidenceJdbc.queryForObject(
                "SELECT count(*) FROM prompt_template WHERE tenant_id = 'eval-drift' AND prompt_id = 'drift.stub-smoke'",
                Integer.class));
        assertTrue(meters.get("gateway.eval.drift.runs").tag("outcome", "ok").counter().count() >= 2);
    }

    @Test
    @DisplayName("a regression against the baseline breaches and sets the alert metric to 1")
    void regressionBreaches() {
        EvalDriftJob.Run run = job.run("classpath:drift/breached.baseline.json");
        assertEquals("breached", run.outcome());
        assertEquals(List.of("exact-label"), run.report().newlyFailing());
        assertEquals(new BigDecimal("-20.00"), run.report().scoreDeltaPct());
        assertEquals(1.0, gauge("gateway.eval.drift.breached", "drift.test-breach@v1"));
        assertEquals(1.0, gauge("gateway.eval.drift.newly.failing.cases", "drift.test-breach@v1"));
    }

    @Test
    @DisplayName("a baseline whose prompt checksum does not match is refused, not measured")
    void mismatchRefused() {
        EvalDriftJob.Run run = job.run("classpath:drift/mismatch.baseline.json");
        assertEquals("baseline_mismatch", run.outcome());
        assertNull(run.report());
        assertEquals("baseline_unreadable", job.run("classpath:drift/does-not-exist.json").outcome());
    }
}
