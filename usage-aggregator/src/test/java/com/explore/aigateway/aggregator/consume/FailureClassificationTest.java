// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.consume;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.transaction.CannotCreateTransactionException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An event's own failure spends its retry budget and ends in the DLQ; the environment's failure never does, or a
 * Postgres restart would dead-letter the backlog.
 */
class FailureClassificationTest {

    @Test
    void databaseOutageIsTheEnvironmentsFault() {
        assertThat(EventConsumer.isEnvironment(new CannotGetJdbcConnectionException("x"))).isTrue();
        assertThat(EventConsumer.isEnvironment(new QueryTimeoutException("x"))).isTrue();
        assertThat(EventConsumer.isEnvironment(new CannotCreateTransactionException("x"))).isTrue();
    }

    @Test
    void aConstraintOrRangeRefusalIsTheEventsFault() {
        assertThat(EventConsumer.isEnvironment(new DataIntegrityViolationException("x"))).isFalse();
    }

    @Test
    void anythingUnexpectedIsTheEventsFault() {
        assertThat(EventConsumer.isEnvironment(new IllegalStateException("x"))).isFalse();
    }
}
