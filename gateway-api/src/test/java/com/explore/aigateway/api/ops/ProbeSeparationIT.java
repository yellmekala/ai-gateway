// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.ops;

import com.explore.aigateway.api.support.AbstractApiIT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 1.8. Named *IT rather than the plan's ProbeSeparationTest because it needs a running server,
 * and *IT is what failsafe runs.
 * <p>
 * Liveness must not depend on anything outside the process. If it included the database, a database
 * blip would make the orchestrator restart every replica at once, turning a dependency problem into
 * a total outage.
 */
@DisplayName("Liveness and readiness are separate (plan 1.8)")
class ProbeSeparationIT extends AbstractApiIT {

    @Test
    @DisplayName("readiness includes the database and providers; liveness includes neither")
    void probesAreSeparate() {
        Reply liveness = get("/actuator/health/liveness", null);
        Reply readiness = get("/actuator/health/readiness", null);

        assertEquals(200, liveness.status());
        assertEquals(200, readiness.status());
        assertEquals("UP", readiness.text("status"));

        assertTrue(readiness.body().path("components").has("db"));
        assertTrue(readiness.body().path("components").has("providers"));
        assertFalse(liveness.body().path("components").has("db"));
        assertFalse(liveness.body().path("components").has("providers"));
    }

    @Test
    @DisplayName("probes need no token; nothing else under actuator is exposed")
    void probesArePublicButNarrow() {
        assertEquals(200, get("/actuator/health/readiness", null).status());
        int env = get("/actuator/env", null).status();
        assertTrue(env == 401 || env == 404, "actuator env must not be reachable, was " + env);
    }
}
