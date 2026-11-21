// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.export;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.explore.aigateway.adapters.export.S3LedgerExportSink;
import com.explore.aigateway.core.export.LedgerExportPolicy;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RELEASE-BLOCKING (plan 11.12, ADR-19). The cross-tenant negative tests for the export, in the same spirit as the
 * repository ones: an export of tenant A holds none of B's rows, is listed only under A, and a purge of A leaves B's
 * objects in place. Tenant ids that could step outside their prefix are refused before any request. Never delete or
 * weaken these.
 */
@DisplayName("Ledger export tenant isolation (plan 11.12, release-blocking)")
class ExportTenantIsolationIT extends AbstractExportIT {

    @Autowired
    private S3LedgerExportSink sink;

    private Reply exportNow(String tenant) {
        Instant now = Instant.now();
        return post("/api/v1/admin/ledger-exports/" + tenant, OPERATOR, Map.of(),
                Map.of("from", now.minus(1, ChronoUnit.HOURS).toString(), "to", now.plusSeconds(60).toString()));
    }

    @Test
    @DisplayName("A's export holds only A's rows; listing A shows none of B's objects; purging A leaves B")
    void isolation() {
        String a = tenantWithCalls("tenant-iso-a", 2);
        String b = tenantWithCalls("tenant-iso-b", 3);
        // A tenant whose id is a prefix of the other's must not see it either: tenants/x/ vs tenants/x-y/.
        String aPrefixed = a + "x";

        Reply exportA = exportNow(a);
        Reply exportB = exportNow(b);
        Reply exportAPrefixed = exportNow(aPrefixed);
        assertEquals(200, exportA.status());
        assertEquals(2, exportA.body().get("rows").asInt(), "A's rows only, never B's three");
        assertEquals(3, exportB.body().get("rows").asInt());
        assertEquals(0, exportAPrefixed.body().get("rows").asInt(), "a longer id sharing a prefix sees nothing of A");

        List<String> keysA = sink.keys(a);
        assertEquals(1, keysA.size());
        assertTrue(keysA.get(0).startsWith(LedgerExportPolicy.tenantPrefix(a)));
        assertFalse(keysA.stream().anyMatch(k -> k.contains(b)), "no object of B listed under A");
        assertFalse(sink.keys(aPrefixed).stream().anyMatch(k -> k.equals(keysA.get(0))),
                "listing a tenant whose id extends A's does not return A's objects");

        assertEquals(1, sink.purge(a));
        assertEquals(0, sink.keys(a).size());
        assertEquals(1, sink.keys(b).size(), "purging A leaves B's export");
        assertEquals(1, sink.keys(aPrefixed).size(), "and the export of the tenant that extends A's id");
    }

    @Test
    @DisplayName("a key outside the tenant's prefix, or an unsafe tenant id, is refused before any request")
    void unsafeKeys() {
        String a = "tenant-iso-keys";
        assertThrows(IllegalArgumentException.class,
                () -> sink.put(a, "tenants/other-tenant/ledger/x.jsonl", new byte[] {1}));
        assertThrows(IllegalArgumentException.class,
                () -> sink.put(a, LedgerExportPolicy.tenantPrefix(a) + "../../other-tenant/ledger/x.jsonl", new byte[] {1}));
        assertThrows(IllegalArgumentException.class, () -> sink.keys(".."));
        assertThrows(IllegalArgumentException.class, () -> sink.purge(".hidden"));
        assertEquals(400, exportNow(".hidden").status(), "the endpoint refuses it too");
    }
}
