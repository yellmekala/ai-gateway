// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.dlq;

import java.util.Map;
import java.util.Optional;

/**
 * The broker side of the dead-letter policy, behind an interface so the approval rules can be tested without one.
 * Implementations are blocking and bounded: every call either completes or fails within a send timeout.
 */
public interface DeadLetterTransport {

    record Published(int partition, long offset) {
    }

    record DlqRecord(String key, byte[] value) {
    }

    /** Writes the original record, untouched, to the dead-letter topic with failure metadata in headers. */
    Published sendToDlq(String key, byte[] value, Map<String, String> headers);

    /** Reads one record back by position. Empty if it is gone (the DLQ topic has its own retention). */
    Optional<DlqRecord> readDlq(int partition, long offset);

    /** Puts the original record back on the source topic so the consumer sees it again. */
    void republish(String key, byte[] value, String deadLetterId);

    /** The broker could not be reached, or did not acknowledge in time. Not the record's fault. */
    class TransportException extends RuntimeException {
        public TransportException(String code, Throwable cause) {
            super(code, cause, false, false);
        }
    }
}
