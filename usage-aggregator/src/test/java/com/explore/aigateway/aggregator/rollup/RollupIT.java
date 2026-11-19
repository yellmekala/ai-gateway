// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.rollup;

import com.explore.aigateway.aggregator.support.AbstractAggregatorIT;
import com.explore.aigateway.aggregator.support.Events;
import com.explore.aigateway.aggregator.support.TestTokens;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RollupIT extends AbstractAggregatorIT {

    private static final Instant HOUR = Instant.now().truncatedTo(ChronoUnit.HOURS).minus(2, ChronoUnit.HOURS);

    private String rollups(String tenant, String granularity) {
        return "/api/v1/usage/rollups?from=" + HOUR.minus(3, ChronoUnit.DAYS) + "&to=" + HOUR.plus(1, ChronoUnit.DAYS)
                + "&granularity=" + granularity;
    }

    private void send(String tenant, Instant at, String status, String cost) {
        publish(CALLS_TOPIC, tenant, Events.bytes(Events.call(tenant, UUID.randomUUID(), at, status, cost)));
    }

    @Test
    void eventsBecomeTenantScopedRollups() {
        String tenant = "tenant-rollup-" + UUID.randomUUID().toString().substring(0, 6);
        send(tenant, HOUR.plusSeconds(60), "OK", "0.00001000");
        send(tenant, HOUR.plusSeconds(120), "OK", "0.00002000");
        send(tenant, HOUR.plusSeconds(180), "BUDGET_BLOCKED", "0");
        await("three events applied", Duration.ofSeconds(30), () -> processedCount(tenant) == 3);

        var reply = get(rollups(tenant, "HOUR"), TestTokens.consumer(tenant));
        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.body().get("source").asText()).isEqualTo("aggregator");
        assertThat(reply.body().get("calls").asLong()).isEqualTo(3);
        assertThat(new BigDecimal(reply.body().get("actualCostUsd").asText())).isEqualByComparingTo("0.00003000");
        assertThat(reply.body().get("buckets")).hasSize(2); // OK and BUDGET_BLOCKED, one hour

        // Another tenant sees none of it, and gets an empty answer rather than a hint that this tenant exists.
        var other = get(rollups("x", "HOUR"), TestTokens.consumer("tenant-someone-else"));
        assertThat(other.status()).isEqualTo(200);
        assertThat(other.body().get("calls").asLong()).isZero();
    }

    @Test
    void aLateEventReopensItsBucketAndDayIsTheSumOfHours() {
        String tenant = "tenant-late-" + UUID.randomUUID().toString().substring(0, 6);
        send(tenant, HOUR.plusSeconds(10), "OK", "0.00001000");
        await("first applied", Duration.ofSeconds(30), () -> processedCount(tenant) == 1);
        send(tenant, HOUR.minus(5, ChronoUnit.HOURS), "OK", "0.00005000"); // arrives late, belongs earlier
        await("late applied", Duration.ofSeconds(30), () -> processedCount(tenant) == 2);

        var hourly = get(rollups(tenant, "HOUR"), TestTokens.consumer(tenant));
        assertThat(hourly.body().get("buckets")).hasSize(2);
        var daily = get(rollups(tenant, "DAY"), TestTokens.consumer(tenant));
        assertThat(daily.body().get("calls").asLong()).isEqualTo(2);
        assertThat(new BigDecimal(daily.body().get("actualCostUsd").asText())).isEqualByComparingTo("0.00006000");
    }

    @Test
    void anUnknownStatusIsRecordedUnderItsOwnName() {
        String tenant = "tenant-status-" + UUID.randomUUID().toString().substring(0, 6);
        send(tenant, HOUR.plusSeconds(5), "A_STATUS_FROM_THE_FUTURE", "0");
        await("applied", Duration.ofSeconds(30), () -> processedCount(tenant) == 1);
        var reply = get(rollups(tenant, "HOUR"), TestTokens.consumer(tenant));
        assertThat(reply.body().get("buckets").get(0).get("status").asText()).isEqualTo("A_STATUS_FROM_THE_FUTURE");
    }

    @Test
    void theRollupEndpointIsAuthenticatedAndRoleChecked() {
        String path = rollups("t", "HOUR");
        assertThat(get(path, null).status()).isEqualTo(401);
        assertThat(get(path, TestTokens.builder().forged().sign()).status()).isEqualTo(401);
        assertThat(get(path, TestTokens.token("t", "u", List.of("PLATFORM_OPERATOR"))).status()).isEqualTo(403);
        // The tenant comes from the token. A tenant parameter is simply not a thing: it is ignored, never trusted.
        var reply = get(path + "&tenantId=tenant-victim", TestTokens.consumer("tenant-caller"));
        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.body().get("tenantId").asText()).isEqualTo("tenant-caller");
    }

    @Test
    void aBadRangeIsRefused() {
        var reply = get("/api/v1/usage/rollups?from=2026-01-02T00:00:00Z&to=2026-01-01T00:00:00Z",
                TestTokens.consumer("t"));
        assertThat(reply.status()).isEqualTo(400);
        assertThat(reply.body().get("code").asText()).isEqualTo("INVALID_REQUEST");
    }
}
