// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.outbox;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Publishes outbox events to the broker. Implemented in the adapters; core never sees a Kafka type.
 * <p>
 * Blocking and bounded: returns once every event has an outcome or the implementation's send timeout has
 * passed. An event with no acknowledgement by then is {@link PublishOutcome.Failed} and not event-specific: the
 * broker may still have it, which is why consumers deduplicate by event id.
 */
public interface EventPublisher {

    /** One outcome per event id. {@code producedAt} becomes the envelope's {@code producedAt}. */
    Map<UUID, PublishOutcome> publish(List<OutboxEvent> events, Instant producedAt);
}
