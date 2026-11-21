// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.outbox;

import java.util.Objects;

/**
 * What happened to one event the relay tried to publish.
 * <p>
 * The distinction that matters is between a failure of <em>this event</em> and a failure of <em>the broker</em>.
 * Only the first counts toward poisoning a row. If a broker outage counted, five failed passes during a
 * five-second outage would poison every pending event, and an operator would have to requeue a backlog that
 * was never wrong.
 */
public sealed interface PublishOutcome {

    /** The broker acknowledged the event. */
    record Published() implements PublishOutcome {
    }

    /**
     * Not published. {@code eventSpecific} is true when retrying this event cannot succeed on its own (too large,
     * serialization), false when the broker was unreachable or slow and the event is fine. {@code code} is a
     * short error class name, never a message: messages can quote record content.
     */
    record Failed(String code, boolean eventSpecific) implements PublishOutcome {
        public Failed {
            Objects.requireNonNull(code, "code");
        }
    }

    /** Refused before publication by {@link EventPayloadPolicy}. Never retried: it poisons the row at once. */
    record Rejected(String code) implements PublishOutcome {
        public Rejected {
            Objects.requireNonNull(code, "code");
        }
    }

    PublishOutcome PUBLISHED = new Published();
}
