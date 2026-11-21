// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.ledger;

import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.api.security.TenantContextFactory;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.ledger.LedgerEntry;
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
 * Ledger reads for the caller's own tenant: one row by id, and a bounded list for the console's explorer (plan 9.4).
 * <p>
 * Another tenant's id returns 404, exactly like an id that does not exist. The tenant goes into the
 * query itself, so there is no "load then check" step that could leak through timing or a mistaken
 * branch. The list has no tenant parameter at all.
 */
@RestController
@RequestMapping("/api/v1/invocations")
public class InvocationQueryController {

    /** One page of the explorer. {@code nextCursor} is opaque to the client and absent on the last page. */
    public record InvocationPage(Instant from, Instant to, List<LedgerSearch.Row> rows, String nextCursor) {
    }

    private final LedgerStore ledgerStore;
    private final LedgerSearch ledgerSearch;
    private final TenantContextFactory tenants;

    public InvocationQueryController(LedgerStore ledgerStore, LedgerSearch ledgerSearch, TenantContextFactory tenants) {
        this.ledgerStore = ledgerStore;
        this.ledgerSearch = ledgerSearch;
        this.tenants = tenants;
    }

    @GetMapping("/{invocationId}")
    public InvocationView get(@PathVariable UUID invocationId) {
        LedgerEntry entry = ledgerStore.findById(tenants.current().tenantId(), invocationId)
                .orElseThrow(() -> GatewayException.notFound("Invocation"));
        return InvocationView.from(entry);
    }

    @GetMapping
    public InvocationPage list(@RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
                               @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
                               @RequestParam(required = false) Set<InvocationStatus> status,
                               @RequestParam(defaultValue = "50") int limit,
                               @RequestParam(required = false) String cursor) {
        LedgerSearch.Query query;
        try {
            query = new LedgerSearch.Query(tenants.current().tenantId(), status, from, to, limit, decode(cursor));
        } catch (IllegalArgumentException e) {
            throw new GatewayException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", e.getMessage(), null, null);
        }
        LedgerSearch.Page page = ledgerSearch.search(query);
        return new InvocationPage(from, to, page.rows(), encode(page.next()));
    }

    /** {@code <epoch-micros>_<uuid>}: readable in a log, meaningless as a tenant handle, rejected if malformed. */
    public static String encode(LedgerSearch.Cursor c) {
        if (c == null) {
            return null;
        }
        long micros = c.createdAt().getEpochSecond() * 1_000_000L + c.createdAt().getNano() / 1_000;
        return micros + "_" + c.id();
    }

    public static LedgerSearch.Cursor decode(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        int sep = cursor.indexOf('_');
        if (sep < 1 || cursor.length() > 64) {
            throw new IllegalArgumentException("cursor is malformed");
        }
        try {
            long micros = Long.parseLong(cursor.substring(0, sep));
            Instant at = Instant.ofEpochSecond(Math.floorDiv(micros, 1_000_000L), Math.floorMod(micros, 1_000_000L) * 1_000L);
            return new LedgerSearch.Cursor(at, UUID.fromString(cursor.substring(sep + 1)));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("cursor is malformed");
        }
    }
}
