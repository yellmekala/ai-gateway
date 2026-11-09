package com.explore.aigateway.aggregator.dlq;

import java.time.Instant;
import java.util.UUID;

/** A dead-lettered record's workflow state. Holds where the record is and why, never what it said. */
public record DeadLetter(UUID id, String tenantId, UUID eventId, String sourceTopic, int sourcePartition,
                         long sourceOffset, String dlqTopic, int dlqPartition, long dlqOffset, String reasonCode,
                         int attempts, Instant firstFailureAt, Instant enteredAt, Status status,
                         String requestedAction, String requestedBy, Instant requestedAt, String requestReason,
                         String ticket, String decidedBy, Instant decidedAt) {

    public enum Status { PENDING, REPLAY_REQUESTED, DISCARD_REQUESTED, REPLAYED, DISCARDED }

    /** Why an operator says a record should be dropped. A code, not a sentence: sentences can hold content. */
    public enum DiscardReason { NOT_RECOVERABLE, TEST_DATA, SUPERSEDED, OTHER }
}
