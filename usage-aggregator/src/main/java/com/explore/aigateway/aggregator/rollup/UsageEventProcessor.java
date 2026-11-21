// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.rollup;

import com.explore.aigateway.aggregator.event.ParsedEvent;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/**
 * Applies one call event to the rollups, counted once per event id whatever the delivery count (EVENTS.md section 8).
 * <p>
 * <b>One transaction.</b> Record the event id, then add to its bucket. Both commit or neither does, so a crash
 * cannot leave an id recorded with no count, or a count with no id (which a redelivery would then add again). The
 * insert uses {@code ON CONFLICT DO NOTHING}: the primary key on {@code event_id} is the concurrency control, so
 * two consumers handed the same event at once cannot both apply it.
 * <p>
 * <b>Addition is commutative.</b> Applying events in any order gives the same rollups, and a late event for an
 * old hour adds to that hour. Buckets are UTC hours of {@code occurredAt}, the ledger row's time, so they line up
 * with the gateway's SQL rollup.
 */
@Component
public class UsageEventProcessor {

    public enum Outcome { APPLIED, DUPLICATE }

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;

    public UsageEventProcessor(JdbcClient jdbc, TransactionTemplate tx, Clock clock) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.clock = clock;
    }

    public Outcome apply(ParsedEvent event) {
        Outcome outcome = tx.execute(status -> {
            int inserted = jdbc.sql("""
                            INSERT INTO usage_agg.processed_event (event_id, tenant_id, processed_at)
                            VALUES (:id, :tenant, :at) ON CONFLICT (event_id) DO NOTHING
                            """)
                    .param("id", event.eventId())
                    .param("tenant", event.tenantId())
                    .param("at", clock.instant().atOffset(ZoneOffset.UTC))
                    .update();
            if (inserted == 0) {
                return Outcome.DUPLICATE;
            }
            ParsedEvent.Call call = event.call();
            Instant bucket = event.occurredAt().truncatedTo(ChronoUnit.HOURS);
            jdbc.sql("""
                            INSERT INTO usage_agg.usage_rollup (tenant_id, bucket_start, model_key, status, calls,
                                input_tokens, output_tokens, actual_cost_usd, estimated_calls)
                            VALUES (:tenant, :bucket, :model, :status, 1, :in, :out, :cost, :estimated)
                            ON CONFLICT (tenant_id, bucket_start, model_key, status) DO UPDATE SET
                                calls           = usage_agg.usage_rollup.calls + 1,
                                input_tokens    = usage_agg.usage_rollup.input_tokens + EXCLUDED.input_tokens,
                                output_tokens   = usage_agg.usage_rollup.output_tokens + EXCLUDED.output_tokens,
                                actual_cost_usd = usage_agg.usage_rollup.actual_cost_usd + EXCLUDED.actual_cost_usd,
                                estimated_calls = usage_agg.usage_rollup.estimated_calls + EXCLUDED.estimated_calls
                            """)
                    .param("tenant", event.tenantId())
                    .param("bucket", bucket.atOffset(ZoneOffset.UTC))
                    .param("model", call.modelKey())
                    .param("status", call.status())
                    .param("in", call.inputTokens())
                    .param("out", call.outputTokens())
                    .param("cost", call.actualCostUsd())
                    .param("estimated", call.estimated() ? 1 : 0)
                    .update();
            return Outcome.APPLIED;
        });
        return outcome == null ? Outcome.DUPLICATE : outcome;
    }

    /** Drops processed ids older than the dedupe window. Bounded, so one run cannot hold a long lock. */
    public int deleteProcessedBefore(Instant cutoff, int limit) {
        return jdbc.sql("""
                        DELETE FROM usage_agg.processed_event WHERE event_id IN (
                            SELECT event_id FROM usage_agg.processed_event WHERE processed_at < :cutoff
                             ORDER BY processed_at LIMIT :limit)
                        """)
                .param("cutoff", cutoff.atOffset(ZoneOffset.UTC))
                .param("limit", limit)
                .update();
    }
}
