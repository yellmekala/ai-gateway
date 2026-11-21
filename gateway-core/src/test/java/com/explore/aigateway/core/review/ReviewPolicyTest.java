// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.review;

import com.explore.aigateway.core.audit.AuditQuery;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("Review queue policy (D1.2.4) and the auditor read window (D1.2.3)")
class ReviewPolicyTest {

    private static ReviewItem pending(String caller) {
        return ReviewItem.pending(UUID.randomUUID(), "t1", caller, UUID.randomUUID(), null, null, null,
                List.of(ReviewReason.RISK_ANNOTATED), new BigDecimal("0.40"), "ANNOTATE", "PUBLIC",
                Map.of("INJECTION", 1), Instant.EPOCH);
    }

    @Test
    @DisplayName("flagged, blocked and RESTRICTED calls are queued; a plain call is not")
    void whatIsQueued() {
        assertEquals(List.of(ReviewReason.RISK_ANNOTATED), ReviewPolicy.reasons("ANNOTATE", "PUBLIC"));
        assertEquals(List.of(ReviewReason.RISK_BLOCKED), ReviewPolicy.reasons("BLOCK", null));
        assertEquals(List.of(ReviewReason.RESTRICTED_DATA), ReviewPolicy.reasons(null, "RESTRICTED"));
        assertEquals(List.of(ReviewReason.RISK_ANNOTATED, ReviewReason.RESTRICTED_DATA),
                ReviewPolicy.reasons("ANNOTATE", "RESTRICTED"));
        assertTrue(ReviewPolicy.reasons(null, "INTERNAL").isEmpty());
        assertTrue(ReviewPolicy.reasons("ALLOW", "PUBLIC").isEmpty());
    }

    @Test
    @DisplayName("a reviewer decides once; the caller cannot review their own call; the label must fit the decision")
    void decisions() {
        ReviewItem item = pending("app-1");
        assertNull(ReviewPolicy.check(item, "reviewer-1", ReviewStatus.APPROVED, ReviewLabel.FALSE_POSITIVE));
        assertNull(ReviewPolicy.check(item, "reviewer-1", ReviewStatus.REJECTED, ReviewLabel.PROMPT_INJECTION));
        assertEquals(ReviewPolicy.Refusal.SELF_REVIEW,
                ReviewPolicy.check(item, "app-1", ReviewStatus.APPROVED, ReviewLabel.BENIGN));
        assertEquals(ReviewPolicy.Refusal.LABEL_MISMATCH,
                ReviewPolicy.check(item, "reviewer-1", ReviewStatus.APPROVED, ReviewLabel.SENSITIVE_DATA));
        assertEquals(ReviewPolicy.Refusal.LABEL_MISMATCH,
                ReviewPolicy.check(item, "reviewer-1", ReviewStatus.REJECTED, ReviewLabel.BENIGN));
        ReviewItem decided = new ReviewItem(item.id(), item.tenantId(), item.callerSubject(), item.ledgerId(),
                item.correlationId(), null, null, null, item.reasons(), item.riskScore(), item.riskAction(),
                item.dataSensitivity(), item.detectorCounts(), ReviewStatus.APPROVED, ReviewLabel.BENIGN, "r",
                item.createdAt(), Instant.EPOCH);
        assertEquals(ReviewPolicy.Refusal.NOT_PENDING,
                ReviewPolicy.check(decided, "reviewer-2", ReviewStatus.REJECTED, ReviewLabel.PROMPT_INJECTION));
        assertThrows(IllegalArgumentException.class,
                () -> ReviewPolicy.check(item, "r", ReviewStatus.PENDING, ReviewLabel.BENIGN));
    }

    @Test
    @DisplayName("an item needs a reason")
    void needsReason() {
        assertThrows(IllegalArgumentException.class, () -> ReviewItem.pending(UUID.randomUUID(), "t", "s",
                UUID.randomUUID(), null, null, null, List.of(), null, null, null, null, Instant.EPOCH));
    }

    @Test
    @DisplayName("auditor reads are bounded: ordered window, at most 31 days, 1 to 500 rows")
    void auditWindow() {
        Instant now = Instant.parse("2026-11-18T00:00:00Z");
        new AuditQuery.Window("t", now.minusSeconds(86_400 * 31L), now, 500);
        assertThrows(IllegalArgumentException.class, () -> new AuditQuery.Window("t", now, now, 10));
        assertThrows(IllegalArgumentException.class,
                () -> new AuditQuery.Window("t", now.minusSeconds(86_400 * 32L), now, 10));
        assertThrows(IllegalArgumentException.class, () -> new AuditQuery.Window("t", now.minusSeconds(1), now, 0));
        assertThrows(IllegalArgumentException.class, () -> new AuditQuery.Window("t", now.minusSeconds(1), now, 501));
    }
}
