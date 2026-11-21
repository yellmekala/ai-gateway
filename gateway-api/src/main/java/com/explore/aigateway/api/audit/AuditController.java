// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.audit;

import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.api.ledger.InvocationQueryController;
import com.explore.aigateway.api.ledger.InvocationView;
import com.explore.aigateway.api.security.TenantContextFactory;
import com.explore.aigateway.core.audit.AuditQuery;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.ledger.LedgerSearch;
import com.explore.aigateway.core.ledger.LedgerStore;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The security auditor's read set (D1.2.3), role {@code SECURITY_AUDITOR} only: ledger metadata, administrative
 * audit events, and screening decisions. GET only; the auditor has no write anywhere in the API.
 * <p>
 * What it can never return: prompt or response text (none of the three tables holds any), matched values (the
 * security audit stores type and count), and another tenant's rows (the tenant comes from the token and is inside
 * every query; there is no tenant parameter). An id from another tenant is 404, like an unknown id.
 */
@RestController
@RequestMapping("/api/v1/audit")
public class AuditController {

    public record LedgerPage(Instant from, Instant to, List<LedgerSearch.Row> rows, String nextCursor) {
    }

    public record EventPage(Instant from, Instant to, List<AuditQuery.AuditRecord> rows) {
    }

    public record DecisionPage(Instant from, Instant to, List<AuditQuery.PolicyDecision> rows) {
    }

    private final LedgerStore ledgerStore;
    private final LedgerSearch ledgerSearch;
    private final AuditQuery audit;
    private final TenantContextFactory tenants;

    public AuditController(LedgerStore ledgerStore, LedgerSearch ledgerSearch, AuditQuery audit,
                           TenantContextFactory tenants) {
        this.ledgerStore = ledgerStore;
        this.ledgerSearch = ledgerSearch;
        this.audit = audit;
        this.tenants = tenants;
    }

    @GetMapping("/ledger")
    public LedgerPage ledger(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                             @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                             @RequestParam(required = false) Set<InvocationStatus> status,
                             @RequestParam(defaultValue = "50") int limit,
                             @RequestParam(required = false) String cursor) {
        LedgerSearch.Query query;
        try {
            query = new LedgerSearch.Query(tenants.current().tenantId(), status, from, to, limit,
                    InvocationQueryController.decode(cursor));
        } catch (IllegalArgumentException e) {
            throw invalid(e);
        }
        LedgerSearch.Page page = ledgerSearch.search(query);
        return new LedgerPage(from, to, page.rows(), InvocationQueryController.encode(page.next()));
    }

    @GetMapping("/ledger/{invocationId}")
    public InvocationView ledgerRow(@PathVariable UUID invocationId) {
        return InvocationView.from(ledgerStore.findById(tenants.current().tenantId(), invocationId)
                .orElseThrow(() -> GatewayException.notFound("Invocation")));
    }

    @GetMapping("/events")
    public EventPage events(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                            @RequestParam(defaultValue = "100") int limit) {
        return new EventPage(from, to, audit.auditEvents(window(from, to, limit)));
    }

    @GetMapping("/policy-decisions")
    public DecisionPage policyDecisions(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                                        @RequestParam(defaultValue = "100") int limit) {
        return new DecisionPage(from, to, audit.policyDecisions(window(from, to, limit)));
    }

    private AuditQuery.Window window(Instant from, Instant to, int limit) {
        try {
            return new AuditQuery.Window(tenants.current().tenantId(), from, to, limit);
        } catch (IllegalArgumentException e) {
            throw invalid(e);
        }
    }

    private static GatewayException invalid(IllegalArgumentException e) {
        return new GatewayException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", e.getMessage(), null, null);
    }
}
