// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.sensitivity;

import java.util.Map;
import java.util.Objects;

/**
 * A tenant's minimum level. It can raise what the detectors found and never lower it: the classifier takes the
 * larger of the two. A tenant with no entry gets the default, which is {@link DataSensitivity#PUBLIC} unless the
 * operator says otherwise.
 */
public final class SensitivityPolicy {

    private final DataSensitivity defaultMinimum;
    private final Map<String, DataSensitivity> perTenant;

    public SensitivityPolicy(DataSensitivity defaultMinimum, Map<String, DataSensitivity> perTenant) {
        this.defaultMinimum = Objects.requireNonNull(defaultMinimum, "defaultMinimum");
        this.perTenant = perTenant == null ? Map.of() : Map.copyOf(perTenant);
    }

    public static SensitivityPolicy none() {
        return new SensitivityPolicy(DataSensitivity.PUBLIC, Map.of());
    }

    public DataSensitivity minimumFor(String tenantId) {
        return perTenant.getOrDefault(tenantId, defaultMinimum);
    }
}
