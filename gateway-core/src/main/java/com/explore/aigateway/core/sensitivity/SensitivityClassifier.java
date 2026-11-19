// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.sensitivity;

import com.explore.aigateway.core.security.DetectorType;

import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * A pure function from what the Phase 5 detectors found (a type and a count, never a value) and the tenant's
 * minimum to a {@link DataSensitivity}. It reads no text and holds no state (ADR-20).
 * <p>
 * Default mapping: structured identifiers that identify a person or an account (payment card, IBAN, national
 * ids) are {@code RESTRICTED}; contact details (email, phone) are {@code INTERNAL}; nothing detected is
 * {@code PUBLIC}. <b>The limit:</b> the level is only as good as the detectors. Names, addresses and free-form
 * confidential text have no structure to match, so they are {@code PUBLIC} unless the tenant's minimum is higher.
 */
public final class SensitivityClassifier {

    private static final Map<DetectorType, DataSensitivity> DEFAULTS = defaults();

    private final SensitivityPolicy policy;
    private final Map<DetectorType, DataSensitivity> mapping;

    public SensitivityClassifier(SensitivityPolicy policy) {
        this(policy, DEFAULTS);
    }

    public SensitivityClassifier(SensitivityPolicy policy, Map<DetectorType, DataSensitivity> mapping) {
        this.policy = Objects.requireNonNull(policy, "policy");
        EnumMap<DetectorType, DataSensitivity> complete = new EnumMap<>(DetectorType.class);
        for (DetectorType type : DetectorType.values()) {
            // A detector with no mapping is treated as the most sensitive: a new detector must be decided, not ignored.
            complete.put(type, mapping.getOrDefault(type, DataSensitivity.RESTRICTED));
        }
        this.mapping = Map.copyOf(complete);
    }

    public DataSensitivity classify(String tenantId, Map<DetectorType, Integer> detections) {
        DataSensitivity level = policy.minimumFor(tenantId);
        if (detections != null) {
            for (Map.Entry<DetectorType, Integer> found : detections.entrySet()) {
                if (found.getValue() != null && found.getValue() > 0) {
                    level = DataSensitivity.max(level, mapping.get(found.getKey()));
                }
            }
        }
        return level;
    }

    private static Map<DetectorType, DataSensitivity> defaults() {
        EnumMap<DetectorType, DataSensitivity> m = new EnumMap<>(DetectorType.class);
        m.put(DetectorType.PAYMENT_CARD, DataSensitivity.RESTRICTED);
        m.put(DetectorType.IBAN, DataSensitivity.RESTRICTED);
        m.put(DetectorType.US_SSN, DataSensitivity.RESTRICTED);
        m.put(DetectorType.IN_PAN, DataSensitivity.RESTRICTED);
        m.put(DetectorType.IN_AADHAAR, DataSensitivity.RESTRICTED);
        m.put(DetectorType.EMAIL, DataSensitivity.INTERNAL);
        m.put(DetectorType.PHONE_INTERNATIONAL, DataSensitivity.INTERNAL);
        return m;
    }
}
