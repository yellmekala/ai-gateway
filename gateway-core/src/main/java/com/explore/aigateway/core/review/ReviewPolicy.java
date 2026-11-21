// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.review;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Which calls a person must look at, and who may decide (D1.2.4). Pure: no storage, no Spring.
 * <ul>
 *   <li>A call goes to the queue when the injection screen flagged it (ANNOTATE) or refused it (BLOCK), or when
 *       its data sensitivity is RESTRICTED. PUBLIC and INTERNAL calls with no risk signal never do.</li>
 *   <li>Only a PENDING item can be decided, and only once.</li>
 *   <li>The caller who made the call cannot review it (compared by token subject), the same two-person rule as
 *       the aggregator's DLQ approval.</li>
 *   <li>APPROVED means "acceptable" and REJECTED "a real problem"; the label must agree, so a reviewer cannot
 *       approve a call labelled as an attack.</li>
 * </ul>
 */
public final class ReviewPolicy {

    public static final String ROLE_REVIEWER = "RISK_REVIEWER";

    /** Why a decision is refused. */
    public enum Refusal {
        NOT_PENDING,
        SELF_REVIEW,
        LABEL_MISMATCH
    }

    private ReviewPolicy() {
    }

    /** The reasons a call must be reviewed; empty means it is not queued. */
    public static List<ReviewReason> reasons(String riskAction, String dataSensitivity) {
        List<ReviewReason> reasons = new ArrayList<>(2);
        if ("ANNOTATE".equals(riskAction)) {
            reasons.add(ReviewReason.RISK_ANNOTATED);
        } else if ("BLOCK".equals(riskAction)) {
            reasons.add(ReviewReason.RISK_BLOCKED);
        }
        if ("RESTRICTED".equals(dataSensitivity)) {
            reasons.add(ReviewReason.RESTRICTED_DATA);
        }
        return List.copyOf(reasons);
    }

    /** Null when the decision is allowed, otherwise why not. */
    public static Refusal check(ReviewItem item, String reviewerSubject, ReviewStatus decision, ReviewLabel label) {
        Objects.requireNonNull(decision, "decision");
        Objects.requireNonNull(label, "label");
        if (decision == ReviewStatus.PENDING) {
            throw new IllegalArgumentException("a decision is APPROVED or REJECTED");
        }
        if (item.status() != ReviewStatus.PENDING) {
            return Refusal.NOT_PENDING;
        }
        if (item.callerSubject().equals(reviewerSubject)) {
            return Refusal.SELF_REVIEW;
        }
        boolean finding = label == ReviewLabel.PROMPT_INJECTION || label == ReviewLabel.SENSITIVE_DATA
                || label == ReviewLabel.POLICY_VIOLATION;
        if ((decision == ReviewStatus.APPROVED) == finding) {
            return Refusal.LABEL_MISMATCH;
        }
        return null;
    }
}
