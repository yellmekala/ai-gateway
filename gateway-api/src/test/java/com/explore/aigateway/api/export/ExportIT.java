// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.export;

import com.explore.aigateway.adapters.export.S3LedgerExportSink;
import com.explore.aigateway.api.support.TestTokens;
import com.explore.aigateway.core.export.LedgerExportPolicy;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 11.12: {@code ExportIT}. One export run end to end through the operator endpoint: the object lands under the
 * tenant's prefix, encrypted on request, one JSON line per ledger row, allow-listed fields only, money as decimal
 * strings, no text; the ledger is untouched; the export and the purge are audited.
 */
@DisplayName("Ledger metadata export to object storage (plan 11.12)")
class ExportIT extends AbstractExportIT {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private S3LedgerExportSink sink;

    private static S3Client raw() {
        return S3Client.builder().region(Region.US_EAST_1).forcePathStyle(true)
                .endpointOverride(URI.create("http://" + S3.getHost() + ":" + S3.getMappedPort(9090)))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("x", "x"))).build();
    }

    @Test
    @DisplayName("export: one line per row, allow-listed fields, decimal strings, no text, under the tenant prefix, SSE requested")
    void export() throws Exception {
        String tenant = tenantWithCalls("tenant-export", 3);
        long ledgerBefore = evidenceJdbc.queryForObject("SELECT count(*) FROM invocation_ledger WHERE tenant_id = ?",
                Long.class, tenant);
        Instant from = Instant.now().minus(1, ChronoUnit.HOURS);
        Instant to = Instant.now().plus(1, ChronoUnit.MINUTES);

        Reply reply = post("/api/v1/admin/ledger-exports/" + tenant, OPERATOR, Map.of(),
                Map.of("from", from.toString(), "to", to.toString()));

        assertEquals(200, reply.status(), reply.body().toString());
        assertEquals(3, reply.body().get("rows").asInt());
        String key = reply.text("key");
        assertTrue(key.startsWith(LedgerExportPolicy.tenantPrefix(tenant)), key);
        assertEquals("AES256", sink.encryptionOf(key), "every object is written with server-side encryption requested");

        String body;
        try (S3Client s3 = raw()) {
            body = s3.getObjectAsBytes(b -> b.bucket(BUCKET).key(key)).asUtf8String();
        }
        List<String> lines = body.lines().toList();
        assertEquals(3, lines.size());
        Set<String> allowed = Set.copyOf(LedgerExportPolicy.FIELDS.stream().map(LedgerExportPolicy.Field::name).toList());
        for (String line : lines) {
            JsonNode row = JSON.readTree(line);
            row.fieldNames().forEachRemaining(f -> assertTrue(allowed.contains(f), "unexpected field " + f));
            assertEquals(tenant, row.get("tenantId").asText());
            assertEquals("OK", row.get("status").asText());
            assertTrue(row.get("actualCostUsd").isTextual(), "money is a decimal string, never a JSON number");
            assertFalse(row.has("subject"));
            assertFalse(row.has("idempotencyKey"));
            assertFalse(row.has("routingReason"));
        }
        assertFalse(body.contains("EXPORT-MARKER"), "no prompt text in the export");
        assertFalse(body.contains("summarise account"), "no prompt text in the export");
        assertFalse(body.contains("exp-"), "no idempotency key in the export");

        long ledgerAfter = evidenceJdbc.queryForObject("SELECT count(*) FROM invocation_ledger WHERE tenant_id = ?",
                Long.class, tenant);
        assertEquals(ledgerBefore, ledgerAfter, "read-only over the ledger");
        Map<String, Object> auditRow = evidenceJdbc.queryForMap(
                "SELECT actor, details::text AS details FROM audit_event WHERE tenant_id = ? AND action = 'LEDGER_EXPORTED'",
                tenant);
        assertEquals("operator-export", auditRow.get("actor"));
        assertTrue(auditRow.get("details").toString().contains("\"rows\": 3")
                || auditRow.get("details").toString().contains("\"rows\":3"), auditRow.toString());
    }

    @Test
    @DisplayName("bounds: from after to, or more than 31 days, is a 400; a consumer cannot export")
    void bounds() {
        String tenant = "tenant-export-bounds";
        Instant now = Instant.now();
        assertEquals(400, post("/api/v1/admin/ledger-exports/" + tenant, OPERATOR, Map.of(),
                Map.of("from", now.toString(), "to", now.minusSeconds(60).toString())).status());
        assertEquals(400, post("/api/v1/admin/ledger-exports/" + tenant, OPERATOR, Map.of(),
                Map.of("from", now.minus(32, ChronoUnit.DAYS).toString(), "to", now.toString())).status());
        assertEquals(403, post("/api/v1/admin/ledger-exports/" + tenant, TestTokens.consumer(tenant), Map.of(),
                Map.of("from", now.minusSeconds(60).toString(), "to", now.toString())).status());
    }

    @Test
    @DisplayName("purge removes the tenant's exports and is audited with a count")
    void purge() {
        String tenant = tenantWithCalls("tenant-purge", 1);
        Instant now = Instant.now();
        for (int i = 0; i < 2; i++) {
            assertEquals(200, post("/api/v1/admin/ledger-exports/" + tenant, OPERATOR, Map.of(),
                    Map.of("from", now.minus(1, ChronoUnit.HOURS).toString(), "to", now.plusSeconds(60).toString()))
                    .status());
        }
        assertEquals(2, get("/api/v1/admin/ledger-exports/" + tenant, OPERATOR).body().get("keys").size());

        Reply purge = delete("/api/v1/admin/ledger-exports/" + tenant, OPERATOR);
        assertEquals(200, purge.status());
        assertEquals(2, purge.body().get("objectsRemoved").asInt());
        assertEquals(0, get("/api/v1/admin/ledger-exports/" + tenant, OPERATOR).body().get("keys").size());
        assertEquals(1, evidenceJdbc.queryForObject(
                "SELECT count(*) FROM audit_event WHERE tenant_id = ? AND action = 'LEDGER_EXPORT_PURGED'",
                Integer.class, tenant));
    }
}
