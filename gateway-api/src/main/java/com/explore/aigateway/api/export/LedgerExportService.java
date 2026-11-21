// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.export;

import com.explore.aigateway.core.export.LedgerExportPolicy;
import com.explore.aigateway.core.export.LedgerExportSink;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.ByteArrayOutputStream;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Copies one tenant's ledger metadata for a time window to object storage (ADR-19, plan 11.12).
 * <p>
 * Read-only over the append-only ledger: one {@code SELECT}, tenant in the {@code WHERE} clause, and nothing else. The
 * column list is generated from {@link LedgerExportPolicy#FIELDS}, so a column that is not on the allow-list is never
 * even read; every value is then checked against its declared kind before a byte is written. Output is JSON Lines,
 * one row per line, money as decimal strings. A repeated run writes a new object (new run id); objects are never
 * edited.
 */
public class LedgerExportService {

    public record ExportResult(String key, int rows) {
    }

    /** The export would be too large for one run. Carries the count, never row content. */
    public static class TooManyRows extends RuntimeException {
        public TooManyRows(int limit) {
            super("more than " + limit + " ledger rows in the window", null, false, false);
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SELECT = "SELECT " + LedgerExportPolicy.FIELDS.stream()
            .map(f -> switch (f.column()) {
                // Text forms chosen here so each value meets its kind: ISO-8601 UTC, decimal strings, UUID strings.
                case "created_at" -> "to_char(created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD\"T\"HH24:MI:SS.US\"Z\"') AS created_at";
                case "estimated_cost_usd", "actual_cost_usd" -> f.column() + "::text AS " + f.column();
                case "id", "correlation_id" -> f.column() + "::text AS " + f.column();
                default -> f.column();
            })
            .collect(Collectors.joining(", "))
            + " FROM invocation_ledger WHERE tenant_id = ? AND created_at >= ? AND created_at < ?"
            + " ORDER BY created_at, id LIMIT ?";

    private final JdbcTemplate jdbc;
    private final LedgerExportSink sink;
    private final int maxRows;

    public LedgerExportService(JdbcTemplate jdbc, LedgerExportSink sink, int maxRows) {
        this.jdbc = jdbc;
        this.sink = sink;
        this.maxRows = maxRows;
    }

    public ExportResult export(String tenantId, Instant from, Instant to) {
        String key = LedgerExportPolicy.objectKey(tenantId, from, to, UUID.randomUUID());
        List<Map<String, Object>> rows = jdbc.queryForList(SELECT, tenantId, Timestamp.from(from), Timestamp.from(to),
                maxRows + 1);
        if (rows.size() > maxRows) {
            throw new TooManyRows(maxRows);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Map<String, Object> row : rows) {
            try {
                out.writeBytes(JSON.writeValueAsBytes(LedgerExportPolicy.record(tenantId, row)));
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("export row could not be serialised", e);
            }
            out.write('\n');
        }
        sink.put(tenantId, key, out.toByteArray());
        return new ExportResult(key, rows.size());
    }

    public List<String> keys(String tenantId) {
        return sink.keys(tenantId);
    }

    public int purge(String tenantId) {
        return sink.purge(tenantId);
    }

    static String selectStatement() {
        return SELECT;
    }

}
