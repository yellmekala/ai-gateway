// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.outbox;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * The relay's view of the outbox. Separate from {@link OutboxStore}, which the request path uses and which only
 * appends.
 */
public interface OutboxRelayStore {

    /**
     * In one transaction: claim up to {@code limit} unpublished rows below the poison threshold, oldest first,
     * skipping rows another relay holds ({@code FOR UPDATE SKIP LOCKED}); hand them to {@code work}; record each
     * outcome; commit.
     * <p>
     * Recording: {@link PublishOutcome.Published} sets {@code published_at}, the durable publish marker. An
     * event-specific {@link PublishOutcome.Failed} adds one attempt. A broker failure records the error and adds
     * no attempt. {@link PublishOutcome.Rejected} sets attempts to the threshold, poisoning the row at once.
     * <p>
     * If the process dies after the broker acknowledged but before the commit, the rows are claimed and published
     * again. That duplicate is the price of never losing an event, and consumers deduplicate by event id.
     */
    BatchResult relayBatch(int limit, int poisonThreshold,
                           Function<List<OutboxEvent>, Map<UUID, PublishOutcome>> work);

    /** Deletes up to {@code limit} rows published before {@code cutoff}. Never touches an unpublished row. */
    int deletePublishedBefore(Instant cutoff, int limit);

    /** Rows that stopped being retried, oldest first. */
    List<PoisonedEvent> poisoned(int poisonThreshold, int limit);

    /**
     * Resets a poisoned row's attempts so the relay picks it up again, and returns the row as it was. Empty if no
     * such row is poisoned (unknown, published, or still being retried).
     */
    Optional<PoisonedEvent> requeue(UUID eventId, int poisonThreshold);

    /** Backlog figures for the operator and the gauges. No tenant breakdown: that would be a label per tenant. */
    Backlog backlog(int poisonThreshold);

    record BatchResult(int claimed, int published, int deferred, int failed, int rejected, int newlyPoisoned) {
        public static final BatchResult EMPTY = new BatchResult(0, 0, 0, 0, 0, 0);
    }

    /** A row the relay gave up on. {@code lastError} is an error class name or a policy code, never content. */
    record PoisonedEvent(UUID id, String tenantId, String topic, String eventType, int attempts,
                         String lastError, Instant createdAt) {
    }

    record Backlog(long pending, long poisoned, Optional<Instant> oldestPending) {
    }
}
