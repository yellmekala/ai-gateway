// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval;

import com.explore.aigateway.core.security.PatternDetector;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A versioned, immutable set of cases for one prompt. The rules are checked here so the API and the
 * CI module apply the same ones:
 * <ul>
 *   <li>between 1 and {@value #MAX_CASES} cases, unique case keys;</li>
 *   <li><b>synthetic only.</b> If the structured-identifier detectors find anything in a case's
 *       variables the dataset is refused. A dataset is stored as text in the database and replayed to
 *       a provider on every run; it is a fixture, never somewhere real customer data belongs. The check
 *       is pattern-based, so it catches structured identifiers and nothing else: a name or an address
 *       would pass. The rule for authors is the same as the rule for the detectors' blind spots.</li>
 * </ul>
 */
public record EvalDataset(String promptId, int datasetVersion, List<EvalCase> cases) {

    public static final int MAX_CASES = 50;
    private static final PatternDetector DETECTOR = new PatternDetector();

    public EvalDataset {
        if (datasetVersion < 1) {
            throw new EvalRuleViolation(EvalRuleViolation.Rule.INVALID_DATASET, "datasetVersion starts at 1.");
        }
        cases = cases == null ? List.of() : List.copyOf(cases);
        if (cases.isEmpty() || cases.size() > MAX_CASES) {
            throw new EvalRuleViolation(EvalRuleViolation.Rule.INVALID_DATASET,
                    "A dataset has between 1 and " + MAX_CASES + " cases.");
        }
        Set<String> keys = new HashSet<>();
        for (EvalCase c : cases) {
            if (!keys.add(c.caseKey())) {
                throw new EvalRuleViolation(EvalRuleViolation.Rule.INVALID_DATASET,
                        "caseKey '" + c.caseKey() + "' appears more than once.");
            }
            for (String value : c.variables().values()) {
                if (!DETECTOR.detect(value).isEmpty()) {
                    throw new EvalRuleViolation(EvalRuleViolation.Rule.DATASET_NOT_SYNTHETIC,
                            "Case '" + c.caseKey() + "' contains what looks like a structured identifier. "
                                    + "Datasets must be synthetic.");
                }
            }
        }
    }

    @Override
    public String toString() {
        return "EvalDataset[promptId=" + promptId + ", datasetVersion=" + datasetVersion + ", cases=" + cases.size()
                + "]";
    }
}
