// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.admin;

import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.api.security.TenantContextFactory;
import com.explore.aigateway.core.audit.AuditAction;
import com.explore.aigateway.core.audit.AuditEvent;
import com.explore.aigateway.core.audit.AuditStore;
import com.explore.aigateway.core.budget.BudgetArithmetic;
import com.explore.aigateway.core.budget.BudgetGate;
import com.explore.aigateway.core.budget.BudgetLimit;
import com.explore.aigateway.core.budget.BudgetSnapshot;
import com.explore.aigateway.core.budget.Enforcement;
import com.explore.aigateway.core.budget.GovernanceUnavailableException;
import com.explore.aigateway.core.cache.ResponseCache;
import com.explore.aigateway.core.cache.SemanticCache;
import com.explore.aigateway.core.tenant.TenantContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.transaction.support.TransactionOperations;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Platform operator actions (role {@code GATEWAY_OPERATOR}): set a tenant's budget limit, read its
 * balance, purge its cached responses.
 * <p>
 * The tenant in the path is the <em>target</em> of a platform action, not the caller's identity: the
 * caller is still whoever the token says, and that is who the audit record names. Consumers cannot
 * reach these endpoints. Every change writes an audit record with numbers, never content.
 */
@RestController
@Validated
@RequestMapping("/api/v1/admin")
public class OperatorController {

    private static final String TENANT_PATTERN = "[A-Za-z0-9._-]{1,64}";

    public record BudgetLimitRequest(@Min(0) Long tokenLimit,
                                     @DecimalMin("0.0") BigDecimal costCeilingUsd,
                                     @NotNull @Min(60) @Max(2_678_400) Integer windowSeconds,
                                     @NotNull Enforcement enforcement) {
    }

    public record BudgetView(String tenantId, Long tokenLimit, BigDecimal costCeilingUsd, int windowSeconds,
                             Enforcement enforcement, Instant windowStart, Instant resetsAt, long settledTokens,
                             BigDecimal settledCostUsd, long reservedTokens, BigDecimal reservedCostUsd,
                             Long availableTokens, BigDecimal availableCostUsd) {

        static BudgetView of(BudgetSnapshot s) {
            BudgetArithmetic.Availability a = BudgetArithmetic.available(s.limit(), s.usage());
            return new BudgetView(s.limit().tenantId(), s.limit().tokenLimit(), s.limit().costCeilingUsd(),
                    s.limit().windowSeconds(), s.limit().enforcement(), s.window().start(), s.window().end(),
                    s.usage().settledTokens(), s.usage().settledCostUsd(), s.usage().reservedTokens(),
                    s.usage().reservedCostUsd(), a.tokens(), a.costUsd());
        }
    }

    public record PurgeView(String tenantId, long exactEntriesRemoved, long semanticEntriesRemoved) {
    }

    private final BudgetGate budget;
    private final ResponseCache cache;
    private final SemanticCache semanticCache;
    private final AuditStore audit;
    private final TenantContextFactory tenants;
    private final TransactionOperations transactions;
    private final Clock clock;

    public OperatorController(BudgetGate budget, ResponseCache cache, SemanticCache semanticCache, AuditStore audit,
                              TenantContextFactory tenants, TransactionOperations transactions, Clock clock) {
        this.budget = budget;
        this.cache = cache;
        this.semanticCache = semanticCache;
        this.audit = audit;
        this.tenants = tenants;
        this.transactions = transactions;
        this.clock = clock;
    }

    @GetMapping("/budgets/{tenantId}")
    public BudgetView budget(@PathVariable @Pattern(regexp = TENANT_PATTERN) String tenantId) {
        try {
            return BudgetView.of(budget.rebuild(tenantId, clock.instant()));
        } catch (RuntimeException e) {
            throw unavailable();
        }
    }

    @PutMapping("/budgets/{tenantId}")
    public BudgetView setBudget(@PathVariable @Pattern(regexp = TENANT_PATTERN) String tenantId,
                                @Valid @RequestBody BudgetLimitRequest request) {
        TenantContext operator = tenants.current();
        if (request.tokenLimit() == null && request.costCeilingUsd() == null) {
            throw new GatewayException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                    "Set tokenLimit, costCeilingUsd, or both.", null, null);
        }
        Instant now = clock.instant();
        BudgetLimit limit = new BudgetLimit(tenantId, request.tokenLimit(), request.costCeilingUsd(),
                request.windowSeconds(), request.enforcement(), operator.subject(), now);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("tokenLimit", limit.tokenLimit());
        details.put("costCeilingUsd", limit.costCeilingUsd() == null ? null : limit.costCeilingUsd().toPlainString());
        details.put("windowSeconds", limit.windowSeconds());
        details.put("enforcement", limit.enforcement().name());
        details.values().removeIf(java.util.Objects::isNull);
        // Saved and audited together, and committed before Redis is touched: an unreachable cache must
        // not undo a durable operator decision.
        transactions.executeWithoutResult(tx -> {
            budget.changeLimit(limit);
            audit.append(new AuditEvent(UUID.randomUUID(), tenantId, operator.subject(),
                    AuditAction.BUDGET_LIMIT_CHANGED, "budget_limit", tenantId, details, now));
        });
        try {
            return BudgetView.of(budget.rebuild(tenantId, now));
        } catch (RuntimeException e) {
            throw new GatewayException(HttpStatus.SERVICE_UNAVAILABLE, "GOVERNANCE_UNAVAILABLE",
                    "The new limit is saved and audited, but the budget projection could not be refreshed, so "
                            + "enforcement may lag until the next reconciliation (within about a minute).", null, null)
                    .retryAfter(5);
        }
    }

    @DeleteMapping("/cache/{tenantId}")
    public PurgeView purge(@PathVariable @Pattern(regexp = TENANT_PATTERN) String tenantId) {
        TenantContext operator = tenants.current();
        long exact;
        try {
            exact = cache.purgeTenant(tenantId);
        } catch (RuntimeException e) {
            throw new GatewayException(HttpStatus.SERVICE_UNAVAILABLE, "CACHE_UNAVAILABLE",
                    "The cache could not be purged right now. Nothing was confirmed removed; retry.", null, null);
        }
        long semantic = semanticCache.purgeTenant(tenantId);
        audit.append(new AuditEvent(UUID.randomUUID(), tenantId, operator.subject(), AuditAction.CACHE_PURGED,
                "cache", tenantId, Map.of("exactEntriesRemoved", exact, "semanticEntriesRemoved", semantic),
                clock.instant()));
        return new PurgeView(tenantId, exact, semantic);
    }

    private static GatewayException unavailable() {
        return new GatewayException(HttpStatus.SERVICE_UNAVAILABLE, "GOVERNANCE_UNAVAILABLE",
                "The budget projection is unavailable. The limit may be saved; check again shortly.", null, null);
    }
}
