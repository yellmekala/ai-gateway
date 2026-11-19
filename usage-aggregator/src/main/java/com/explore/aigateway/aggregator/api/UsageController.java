// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.api;

import com.explore.aigateway.aggregator.config.SecurityConfig;
import com.explore.aigateway.aggregator.rollup.RollupQuery;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** The caller's own rollups as the aggregator holds them. The tenant is the token's; there is no parameter for it. */
@RestController
@RequestMapping("/api/v1/usage")
public class UsageController {

    private static final Duration MAX_RANGE = Duration.ofDays(92);

    public record RollupView(String tenantId, Instant from, Instant to, RollupQuery.Granularity granularity,
                             String source, long calls, BigDecimal actualCostUsd, List<RollupQuery.Bucket> buckets) {
    }

    private final RollupQuery query;

    public UsageController(RollupQuery query) {
        this.query = query;
    }

    @GetMapping("/rollups")
    public RollupView rollups(@AuthenticationPrincipal Jwt jwt,
                              @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                              @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                              @RequestParam(defaultValue = "HOUR") RollupQuery.Granularity granularity) {
        if (!from.isBefore(to) || Duration.between(from, to).compareTo(MAX_RANGE) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
        }
        String tenant = jwt.getClaimAsString(SecurityConfig.TENANT_CLAIM);
        List<RollupQuery.Bucket> buckets = query.rollup(tenant, from, to, granularity);
        long calls = buckets.stream().mapToLong(RollupQuery.Bucket::calls).sum();
        BigDecimal cost = buckets.stream().map(RollupQuery.Bucket::actualCostUsd)
                .reduce(BigDecimal.ZERO.setScale(8), BigDecimal::add);
        return new RollupView(tenant, from, to, granularity, "aggregator", calls, cost, buckets);
    }
}
