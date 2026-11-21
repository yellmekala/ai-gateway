// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.sensitivity;

import com.explore.aigateway.core.security.DetectorType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.EnumMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("Sensitivity classification is a pure function of detector counts and the tenant minimum (13.2, ADR-20)")
class SensitivityClassifierTest {

    private final SensitivityClassifier classifier = new SensitivityClassifier(SensitivityPolicy.none());

    private static Map<DetectorType, Integer> found(Object... pairs) {
        Map<DetectorType, Integer> m = new EnumMap<>(DetectorType.class);
        for (int i = 0; i < pairs.length; i += 2) {
            m.put((DetectorType) pairs[i], (Integer) pairs[i + 1]);
        }
        return m;
    }

    @Test
    @DisplayName("nothing detected is PUBLIC, and so is a null summary")
    void nothingIsPublic() {
        assertEquals(DataSensitivity.PUBLIC, classifier.classify("t", Map.of()));
        assertEquals(DataSensitivity.PUBLIC, classifier.classify("t", null));
    }

    @ParameterizedTest(name = "{0} is RESTRICTED")
    @EnumSource(value = DetectorType.class, names = {"PAYMENT_CARD", "IBAN", "US_SSN", "IN_PAN", "IN_AADHAAR"})
    @DisplayName("identifiers that identify a person or an account are RESTRICTED")
    void identifiersAreRestricted(DetectorType type) {
        assertEquals(DataSensitivity.RESTRICTED, classifier.classify("t", found(type, 1)));
    }

    @ParameterizedTest(name = "{0} is INTERNAL")
    @EnumSource(value = DetectorType.class, names = {"EMAIL", "PHONE_INTERNATIONAL"})
    @DisplayName("contact details are INTERNAL")
    void contactDetailsAreInternal(DetectorType type) {
        assertEquals(DataSensitivity.INTERNAL, classifier.classify("t", found(type, 3)));
    }

    @Test
    @DisplayName("the highest level found wins, however many of the lower ones there are")
    void highestWins() {
        assertEquals(DataSensitivity.RESTRICTED,
                classifier.classify("t", found(DetectorType.EMAIL, 40, DetectorType.PAYMENT_CARD, 1)));
    }

    @Test
    @DisplayName("a count of zero is not a detection")
    void zeroIsNothing() {
        assertEquals(DataSensitivity.PUBLIC, classifier.classify("t", found(DetectorType.PAYMENT_CARD, 0)));
    }

    @Test
    @DisplayName("the tenant minimum raises the level and never lowers it")
    void policyOnlyRaises() {
        SensitivityClassifier strict = new SensitivityClassifier(new SensitivityPolicy(DataSensitivity.PUBLIC,
                Map.of("regulated", DataSensitivity.INTERNAL, "vault", DataSensitivity.RESTRICTED)));
        assertEquals(DataSensitivity.PUBLIC, strict.classify("ordinary", Map.of()));
        assertEquals(DataSensitivity.INTERNAL, strict.classify("regulated", Map.of()), "no detection, policy raises");
        assertEquals(DataSensitivity.RESTRICTED, strict.classify("regulated", found(DetectorType.IBAN, 1)),
                "a detection above the minimum still wins");
        assertEquals(DataSensitivity.RESTRICTED, strict.classify("vault", found(DetectorType.EMAIL, 1)),
                "a minimum above the detection wins");
    }

    @Test
    @DisplayName("every detector type has a level, and a detector with no mapping is treated as RESTRICTED")
    void unmappedDetectorIsRestricted() {
        for (DetectorType type : DetectorType.values()) {
            assertTrue(classifier.classify("t", found(type, 1)).compareTo(DataSensitivity.PUBLIC) > 0,
                    type + " must never be PUBLIC");
        }
        SensitivityClassifier bare = new SensitivityClassifier(SensitivityPolicy.none(), Map.of());
        assertEquals(DataSensitivity.RESTRICTED, bare.classify("t", found(DetectorType.EMAIL, 1)));
    }

    @Test
    @DisplayName("clearance is ordered: RESTRICTED covers everything, PUBLIC only itself")
    void clearanceIsOrdered() {
        assertTrue(DataSensitivity.RESTRICTED.clears(DataSensitivity.PUBLIC));
        assertTrue(DataSensitivity.RESTRICTED.clears(DataSensitivity.RESTRICTED));
        assertTrue(DataSensitivity.INTERNAL.clears(DataSensitivity.INTERNAL));
        assertFalse(DataSensitivity.INTERNAL.clears(DataSensitivity.RESTRICTED));
        assertFalse(DataSensitivity.PUBLIC.clears(DataSensitivity.INTERNAL));
    }
}
