// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.cache;

import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.sensitivity.DataSensitivity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RELEASE-BLOCKING (plan 4.1). An exact-cache key that leaves out one identity field serves one
 * caller's answer to a request that differs in that field. This test makes the omission mechanical
 * to catch rather than a matter of review.
 * <p>
 * Property-based in the plain-JUnit sense: many random identities from a fixed seed, so a failure is
 * reproducible. For each one, changing any single component must change the key.
 */
@DisplayName("Cache key completeness (plan 4.1, release-blocking)")
class CacheKeyCompletenessTest {

    private static final int TRIALS = 300;
    private static final Random RANDOM = new Random(20261109L);

    @Test
    @DisplayName("changing any single identity component changes the key, across random identities")
    void everyComponentChangesTheKey() throws Exception {
        RecordComponent[] components = CacheIdentity.class.getRecordComponents();
        for (int trial = 0; trial < TRIALS; trial++) {
            Object[] values = randomValues(components);
            String base = CacheKeys.exact(build(values));
            for (int i = 0; i < components.length; i++) {
                Object[] changed = values.clone();
                changed[i] = different(components[i], values[i]);
                String other = CacheKeys.exact(build(changed));
                assertNotEquals(base, other, "component '" + components[i].getName()
                        + "' does not affect the cache key: two requests differing only in it would share an answer");
            }
        }
    }

    @Test
    @DisplayName("every generation setting is a component of the cache identity")
    void everyGenerationSettingIsInTheIdentity() {
        Set<String> identity = new HashSet<>();
        for (RecordComponent c : CacheIdentity.class.getRecordComponents()) {
            identity.add(c.getName());
        }
        for (RecordComponent setting : GenerationSettings.class.getRecordComponents()) {
            assertTrue(identity.contains(setting.getName()), "GenerationSettings." + setting.getName()
                    + " is not in CacheIdentity. A new setting changes responses, so it must be in the key.");
        }
    }

    @Test
    @DisplayName("the same identity always gives the same key, and equivalent numbers are canonical")
    void keysAreDeterministicAndCanonical() {
        NormalizedCompletionRequest a = request(new BigDecimal("0.7"), List.of("END"), "hello");
        NormalizedCompletionRequest b = request(new BigDecimal("0.70"), List.of("END"), "hello");
        assertEquals(CacheKeys.exact(CacheIdentity.of("t1", a, "p1", DataSensitivity.PUBLIC)), CacheKeys.exact(CacheIdentity.of("t1", a, "p1", DataSensitivity.PUBLIC)));
        assertEquals(CacheKeys.exact(CacheIdentity.of("t1", a, "p1", DataSensitivity.PUBLIC)), CacheKeys.exact(CacheIdentity.of("t1", b, "p1", DataSensitivity.PUBLIC)),
                "0.7 and 0.70 are the same temperature");
    }

    @Test
    @DisplayName("stop-sequence order and message content are significant")
    void orderAndContentMatter() {
        String ab = CacheKeys.exact(CacheIdentity.of("t1", request(null, List.of("A", "B"), "x"), "p1", DataSensitivity.PUBLIC));
        String ba = CacheKeys.exact(CacheIdentity.of("t1", request(null, List.of("B", "A"), "x"), "p1", DataSensitivity.PUBLIC));
        String other = CacheKeys.exact(CacheIdentity.of("t1", request(null, List.of("A", "B"), "y"), "p1", DataSensitivity.PUBLIC));
        assertNotEquals(ab, ba);
        assertNotEquals(ab, other);
    }

    @Test
    @DisplayName("keys are tenant-namespaced in clear and the tenant is inside the digest")
    void keysAreTenantNamespaced() {
        NormalizedCompletionRequest r = request(null, List.of(), "same question");
        String a = CacheKeys.exact(CacheIdentity.of("tenant-a", r, "p1", DataSensitivity.PUBLIC));
        String b = CacheKeys.exact(CacheIdentity.of("tenant-b", r, "p1", DataSensitivity.PUBLIC));
        assertTrue(a.startsWith(CacheKeys.tenantPrefix("tenant-a")));
        assertNotEquals(a.substring(a.lastIndexOf(':')), b.substring(b.lastIndexOf(':')),
                "the digest itself differs, so a key cannot be moved under another tenant's prefix");
    }

    @Test
    @DisplayName("ADR-20: the same request at another sensitivity level never shares a key, in either direction")
    void sensitivityLevelSeparatesKeys() {
        NormalizedCompletionRequest r = request(null, List.of(), "same text");
        for (DataSensitivity a : DataSensitivity.values()) {
            for (DataSensitivity b : DataSensitivity.values()) {
                String keyA = CacheKeys.exact(CacheIdentity.of("t1", r, "p1", a));
                String keyB = CacheKeys.exact(CacheIdentity.of("t1", r, "p1", b));
                if (a == b) {
                    assertEquals(keyA, keyB);
                } else {
                    assertNotEquals(keyA, keyB, a + " and " + b + " must not share a cache entry");
                    assertNotEquals(CacheKeys.digest(CacheIdentity.semanticContext("t1", r, "p1", a)),
                            CacheKeys.digest(CacheIdentity.semanticContext("t1", r, "p1", b)),
                            "nor a semantic context");
                }
            }
        }
    }

    @Test
    @DisplayName("length prefixing: field boundaries cannot be forged by concatenation")
    void noConcatenationCollisions() {
        CacheIdentity one = identity("ab", "c");
        CacheIdentity two = identity("a", "bc");
        assertNotEquals(CacheKeys.digest(one), CacheKeys.digest(two));
    }

    private static CacheIdentity identity(String promptId, String checksum) {
        return new CacheIdentity("t", "m", TaskClass.SUMMARY, promptId, 1, checksum, "d", null, null, null, List.of(),
                null, null, null, null, null, "p1", DataSensitivity.PUBLIC);
    }

    private static NormalizedCompletionRequest request(BigDecimal temperature, List<String> stops, String text) {
        return new NormalizedCompletionRequest(TaskClass.SUMMARY, "stub-echo", "stub-echo", null, null, null,
                List.of(new Message(MessageRole.USER, text)),
                new GenerationSettings(temperature, null, 100, stops, null));
    }

    private static CacheIdentity build(Object[] values) throws Exception {
        Class<?>[] types = Arrays.stream(CacheIdentity.class.getRecordComponents())
                .map(RecordComponent::getType).toArray(Class<?>[]::new);
        return CacheIdentity.class.getDeclaredConstructor(types).newInstance(values);
    }

    private static Object[] randomValues(RecordComponent[] components) {
        Object[] values = new Object[components.length];
        for (int i = 0; i < components.length; i++) {
            values[i] = random(components[i]);
        }
        return values;
    }

    /** Required components are never null; optional ones are null about a third of the time. */
    private static Object random(RecordComponent c) {
        boolean required = Set.of("tenantId", "modelKey", "taskClass", "messagesDigest", "policyVersion", "sensitivity")
                .contains(c.getName());
        if (!required && RANDOM.nextInt(3) == 0) {
            return c.getType() == List.class ? List.of() : null;
        }
        Class<?> t = c.getType();
        if (t == String.class) {
            return "v" + RANDOM.nextInt(1_000_000);
        }
        if (t == Integer.class) {
            return 1 + RANDOM.nextInt(4096);
        }
        if (t == Long.class) {
            return RANDOM.nextLong();
        }
        if (t == BigDecimal.class) {
            return BigDecimal.valueOf(RANDOM.nextInt(200), 2);
        }
        if (t == TaskClass.class) {
            return TaskClass.values()[RANDOM.nextInt(TaskClass.values().length)];
        }
        if (t == DataSensitivity.class) {
            return DataSensitivity.values()[RANDOM.nextInt(DataSensitivity.values().length)];
        }
        if (t == List.class) {
            List<String> stops = new ArrayList<>();
            for (int i = RANDOM.nextInt(4); i >= 0; i--) {
                stops.add("s" + RANDOM.nextInt(1000));
            }
            return stops;
        }
        throw new IllegalStateException("no generator for " + t + "; add one, then the key must cover it");
    }

    private static Object different(RecordComponent c, Object current) {
        Class<?> t = c.getType();
        if (t == String.class) {
            return current == null ? "set" : current + "x";
        }
        if (t == Integer.class) {
            return current == null ? 7 : (Integer) current + 1;
        }
        if (t == Long.class) {
            return current == null ? 7L : (Long) current + 1;
        }
        if (t == BigDecimal.class) {
            return current == null ? BigDecimal.ONE : ((BigDecimal) current).add(new BigDecimal("0.01"));
        }
        if (t == TaskClass.class) {
            TaskClass[] all = TaskClass.values();
            return all[(((TaskClass) current).ordinal() + 1) % all.length];
        }
        if (t == DataSensitivity.class) {
            DataSensitivity[] all = DataSensitivity.values();
            return all[(((DataSensitivity) current).ordinal() + 1) % all.length];
        }
        if (t == List.class) {
            List<String> changed = new ArrayList<>((List<String>) current);
            changed.add("extra");
            return changed;
        }
        throw new IllegalStateException("no mutator for " + t);
    }
}
