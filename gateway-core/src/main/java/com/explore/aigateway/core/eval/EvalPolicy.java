// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval;

import com.explore.aigateway.core.invocation.GenerationSettings;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * How an evaluation treats nondeterminism, stated once so a run record can quote it.
 * <ol>
 *   <li><b>Settings are the candidate's own.</b> A run evaluates what would ship: the settings stored on
 *       the version and covered by its checksum. They are recorded on the run as pinned settings.</li>
 *   <li><b>Temperature zero runs once.</b> It is the most repeatable setting a provider offers and still
 *       not a guarantee, which the README says.</li>
 *   <li><b>Any other temperature (or none set) needs at least {@value #MIN_REPEATS_UNSETTLED} repeats.</b>
 *       A single draw from a sampling model is an anecdote.</li>
 *   <li><b>A case passes only if every repeat passes</b> ({@value #PASS_MODE}). One failure in several
 *       draws is a failure to report, not noise to average away.</li>
 *   <li>Repeats are capped at {@value #MAX_REPEATS}: every repeat is a paid call.</li>
 * </ol>
 */
public final class EvalPolicy {

    public static final int MIN_REPEATS_UNSETTLED = 3;
    public static final int MAX_REPEATS = 5;
    public static final String PASS_MODE = "ALL_REPEATS_MUST_PASS";

    private EvalPolicy() {
    }

    public static boolean temperaturePinned(GenerationSettings settings) {
        return settings.temperature() != null && settings.temperature().signum() == 0;
    }

    /** The repeat count to use, or a violation if the request is below what the settings require. */
    public static int repeatsFor(GenerationSettings settings, Integer requested) {
        int floor = temperaturePinned(settings) ? 1 : MIN_REPEATS_UNSETTLED;
        int repeats = requested == null ? floor : requested;
        if (repeats < floor) {
            throw new EvalRuleViolation(EvalRuleViolation.Rule.INVALID_POLICY,
                    "These generation settings are not pinned to temperature 0, so at least " + floor
                            + " repeats are required.");
        }
        if (repeats > MAX_REPEATS) {
            throw new EvalRuleViolation(EvalRuleViolation.Rule.INVALID_POLICY,
                    "At most " + MAX_REPEATS + " repeats per case.");
        }
        return repeats;
    }

    /** What the run record stores as its pinned settings: the candidate's settings plus the policy. */
    public static Map<String, Object> pinned(GenerationSettings settings, int repeats) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("temperature", settings.temperature() == null ? null : settings.temperature().toPlainString());
        m.put("topP", settings.topP() == null ? null : settings.topP().toPlainString());
        m.put("maxOutputTokens", settings.maxOutputTokens());
        m.put("seed", settings.seed());
        m.put("temperaturePinnedToZero", temperaturePinned(settings));
        m.put("repeats", repeats);
        m.put("passMode", PASS_MODE);
        return m;
    }
}
