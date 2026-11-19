// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.outbox;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * When an outbox row may be deleted (SCHEMA_DESIGN.md section 10, plan 8.1).
 * <p>
 * Only a row with a publish marker, and only after the replay window has passed since it was published. Deleting
 * on publish alone would remove the ability to replay a consumer that failed after the broker acknowledged. An
 * unpublished row is never deletable, however old: a vanished unpublished row is a call that was charged and
 * never reported, which is the failure the outbox exists to prevent.
 */
public final class OutboxRetention {

    /** Shorter than this and a consumer outage over a weekend could outlive the rows it would need. */
    public static final Duration MINIMUM_REPLAY_WINDOW = Duration.ofDays(1);

    private final Duration replayWindow;

    public OutboxRetention(Duration replayWindow) {
        Objects.requireNonNull(replayWindow, "replayWindow");
        if (replayWindow.compareTo(MINIMUM_REPLAY_WINDOW) < 0) {
            throw new IllegalArgumentException("The replay window must be at least " + MINIMUM_REPLAY_WINDOW);
        }
        this.replayWindow = replayWindow;
    }

    /** Rows published strictly before this instant may be deleted. */
    public Instant cutoff(Instant now) {
        return now.minus(replayWindow);
    }

    public boolean deletable(Instant publishedAt, Instant now) {
        return publishedAt != null && publishedAt.isBefore(cutoff(now));
    }

    public Duration replayWindow() {
        return replayWindow;
    }
}
