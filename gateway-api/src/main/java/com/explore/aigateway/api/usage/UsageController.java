// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.usage;

import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.api.security.TenantContextFactory;
import com.explore.aigateway.core.usage.UsageRollupQuery;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Usage rollups straight from the ledger (plan 8.2). The tenant is the caller's, from the token; there is no
 * tenant parameter to get wrong. This works with no broker and no aggregator, and it is the authoritative answer:
 * the aggregator's rollups are eventually correct, the ledger is correct now.
 */
@RestController
@RequestMapping("/api/v1/usage")
public class UsageController {

    public record RollupView(String tenantId, Instant from, Instant to, UsageRollupQuery.Granularity granularity,
                             String source, long calls, BigDecimal actualCostUsd,
                             List<UsageRollupQuery.Bucket> buckets) {
    }

    private final UsageRollupQuery rollups;
    private final TenantContextFactory tenants;

    public UsageController(UsageRollupQuery rollups, TenantContextFactory tenants) {
        this.rollups = rollups;
        this.tenants = tenants;
    }

    @GetMapping("/rollups")
    public RollupView rollups(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                              @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                              @RequestParam(defaultValue = "HOUR") UsageRollupQuery.Granularity granularity) {
        if (!from.isBefore(to)) {
            throw invalid("from must be before to.");
        }
        if (Duration.between(from, to).compareTo(granularity.maxRange()) > 0) {
            throw invalid("The range is too wide for " + granularity + " buckets (at most "
                    + granularity.maxRange().toDays() + " days).");
        }
        String tenant = tenants.current().tenantId();
        List<UsageRollupQuery.Bucket> buckets = rollups.rollup(tenant, from, to, granularity);
        long calls = buckets.stream().mapToLong(UsageRollupQuery.Bucket::calls).sum();
        BigDecimal cost = buckets.stream().map(UsageRollupQuery.Bucket::actualCostUsd)
                .reduce(BigDecimal.ZERO.setScale(8), BigDecimal::add);
        return new RollupView(tenant, from, to, granularity, "ledger", calls, cost, buckets);
    }

    private static GatewayException invalid(String message) {
        return new GatewayException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", message, null, null);
    }
}
