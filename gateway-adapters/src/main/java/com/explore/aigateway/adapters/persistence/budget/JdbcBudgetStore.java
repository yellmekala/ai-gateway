// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.budget;

import com.explore.aigateway.core.budget.BudgetArithmetic;
import com.explore.aigateway.core.budget.BudgetLimit;
import com.explore.aigateway.core.budget.BudgetStore;
import com.explore.aigateway.core.budget.BudgetUsage;
import com.explore.aigateway.core.budget.BudgetWindow;
import com.explore.aigateway.core.budget.Enforcement;
import com.explore.aigateway.core.budget.Reservation;
import com.explore.aigateway.core.budget.ReservationRequest;
import com.explore.aigateway.core.budget.ReservationState;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Authoritative budget state (ADR-11).
 * <p>
 * {@link #reserve} runs in a new transaction: insert the window row if absent, take it
 * {@code FOR UPDATE}, check, add the reservation, commit. The Phase 0 spike proved the same
 * read-compute-write loses updates without that lock. Settle, release and hold join the caller's
 * transaction so they commit with the ledger row.
 * <p>
 * Lock order is always reservation row, then window row; {@code reserve} only inserts a new
 * reservation, so it never waits on one. No cycle, no deadlock.
 */
@Component
public class JdbcBudgetStore implements BudgetStore {

    private static final String USAGE_COLUMNS =
            "settled_tokens, settled_cost_usd, active_reserved_tokens, active_reserved_cost_usd, version";

    private static final RowMapper<BudgetUsage> USAGE = (rs, n) -> new BudgetUsage(
            rs.getLong("settled_tokens"), rs.getBigDecimal("settled_cost_usd"),
            rs.getLong("active_reserved_tokens"), rs.getBigDecimal("active_reserved_cost_usd"), rs.getLong("version"));

    private static final RowMapper<Reservation> RESERVATION = (rs, n) -> new Reservation(
            rs.getObject("id", UUID.class), rs.getString("tenant_id"), rs.getTimestamp("window_start").toInstant(),
            rs.getString("idempotency_key"), rs.getString("model_key"), rs.getLong("estimated_tokens"),
            rs.getBigDecimal("estimated_cost_usd"), ReservationState.valueOf(rs.getString("state")),
            rs.getBoolean("projected_to_cache"), rs.getTimestamp("reserved_at").toInstant(),
            rs.getTimestamp("expires_at").toInstant());

    private final JdbcClient jdbc;
    private final TransactionTemplate newTransaction;

    public JdbcBudgetStore(DataSource dataSource, PlatformTransactionManager transactionManager) {
        this.jdbc = JdbcClient.create(dataSource);
        this.newTransaction = new TransactionTemplate(transactionManager);
        this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public Optional<BudgetLimit> findLimit(String tenantId) {
        return jdbc.sql("""
                        SELECT tenant_id, token_limit, cost_ceiling_usd, window_seconds, enforcement, updated_by, updated_at
                          FROM budget_limit WHERE tenant_id = :tenantId
                        """)
                .param("tenantId", tenantId)
                .query((rs, n) -> new BudgetLimit(rs.getString("tenant_id"), (Long) rs.getObject("token_limit"),
                        rs.getBigDecimal("cost_ceiling_usd"), rs.getInt("window_seconds"),
                        Enforcement.valueOf(rs.getString("enforcement")), rs.getString("updated_by"),
                        rs.getTimestamp("updated_at").toInstant()))
                .optional();
    }

    @Override
    public void upsertLimit(BudgetLimit limit) {
        jdbc.sql("""
                        INSERT INTO budget_limit (id, tenant_id, token_limit, cost_ceiling_usd, window_seconds, enforcement,
                                                  updated_by, updated_at)
                        VALUES (:id, :tenantId, :tokens, :cost, :window, :enforcement, :by, :at)
                        ON CONFLICT (tenant_id) DO UPDATE
                           SET token_limit = EXCLUDED.token_limit, cost_ceiling_usd = EXCLUDED.cost_ceiling_usd,
                               window_seconds = EXCLUDED.window_seconds, enforcement = EXCLUDED.enforcement,
                               updated_by = EXCLUDED.updated_by, updated_at = EXCLUDED.updated_at
                        """)
                .param("id", UUID.randomUUID())
                .param("tenantId", limit.tenantId())
                .param("tokens", limit.tokenLimit())
                .param("cost", limit.costCeilingUsd())
                .param("window", limit.windowSeconds())
                .param("enforcement", limit.enforcement().name())
                .param("by", limit.updatedBy())
                .param("at", utc(limit.updatedAt()))
                .update();
    }

    @Override
    public BudgetUsage usage(String tenantId, Instant windowStart) {
        return jdbc.sql("SELECT " + USAGE_COLUMNS + " FROM budget_window_usage"
                        + " WHERE tenant_id = :tenantId AND window_start = :start")
                .param("tenantId", tenantId)
                .param("start", utc(windowStart))
                .query(USAGE)
                .optional()
                .orElse(BudgetUsage.EMPTY);
    }

    @Override
    public ReserveOutcome reserve(ReservationRequest request, BudgetLimit limit, BudgetWindow window) {
        return newTransaction.execute(tx -> {
            jdbc.sql("""
                            INSERT INTO budget_window_usage (id, tenant_id, window_start, updated_at)
                            VALUES (:id, :tenantId, :start, :at)
                            ON CONFLICT (tenant_id, window_start) DO NOTHING
                            """)
                    .param("id", UUID.randomUUID())
                    .param("tenantId", request.tenantId())
                    .param("start", utc(window.start()))
                    .param("at", utc(request.at()))
                    .update();
            BudgetUsage current = jdbc.sql("SELECT " + USAGE_COLUMNS + " FROM budget_window_usage"
                            + " WHERE tenant_id = :tenantId AND window_start = :start FOR UPDATE")
                    .param("tenantId", request.tenantId())
                    .param("start", utc(window.start()))
                    .query(USAGE)
                    .single();
            if (!BudgetArithmetic.admits(limit, current, request.tokens(), request.costUsd())) {
                return new ReserveOutcome.Denied(BudgetArithmetic.available(limit, current));
            }
            BudgetUsage after = jdbc.sql("""
                            UPDATE budget_window_usage
                               SET active_reserved_tokens = active_reserved_tokens + :tokens,
                                   active_reserved_cost_usd = active_reserved_cost_usd + :cost,
                                   version = version + 1, updated_at = :at
                             WHERE tenant_id = :tenantId AND window_start = :start
                         RETURNING\s""" + USAGE_COLUMNS)
                    .param("tokens", request.tokens())
                    .param("cost", request.costUsd())
                    .param("at", utc(request.at()))
                    .param("tenantId", request.tenantId())
                    .param("start", utc(window.start()))
                    .query(USAGE)
                    .single();
            Reservation reservation = new Reservation(UUID.randomUUID(), request.tenantId(), window.start(),
                    request.idempotencyKey(), request.modelKey(), request.tokens(), request.costUsd(),
                    ReservationState.RESERVED, false, request.at(), request.expiresAt());
            jdbc.sql("""
                            INSERT INTO budget_reservation (id, tenant_id, window_start, idempotency_key, model_key,
                                   estimated_tokens, estimated_cost_usd, state, projected_to_cache, reserved_at, expires_at)
                            VALUES (:id, :tenantId, :start, :key, :model, :tokens, :cost, 'RESERVED', FALSE, :at, :expires)
                            """)
                    .param("id", reservation.id())
                    .param("tenantId", reservation.tenantId())
                    .param("start", utc(window.start()))
                    .param("key", reservation.idempotencyKey())
                    .param("model", reservation.modelKey())
                    .param("tokens", reservation.estimatedTokens())
                    .param("cost", reservation.estimatedCostUsd())
                    .param("at", utc(reservation.reservedAt()))
                    .param("expires", utc(reservation.expiresAt()))
                    .update();
            return new ReserveOutcome.Reserved(reservation, after);
        });
    }

    @Override
    public void markProjected(UUID reservationId) {
        jdbc.sql("UPDATE budget_reservation SET projected_to_cache = TRUE WHERE id = :id AND state = 'RESERVED'")
                .param("id", reservationId)
                .update();
    }

    @Override
    public BudgetUsage settle(UUID reservationId, long actualTokens, BigDecimal actualCostUsd, UUID ledgerId,
                              Instant at) {
        Optional<Reservation> open = lockOpen(reservationId);
        if (open.isEmpty()) {
            return usageOf(reservationId);
        }
        Reservation r = open.get();
        BudgetUsage after = moveOut(r, actualTokens, actualCostUsd, at);
        jdbc.sql("""
                        UPDATE budget_reservation
                           SET state = 'SETTLED', actual_tokens = :tokens, actual_cost_usd = :cost,
                               ledger_id = COALESCE(:ledgerId, ledger_id), settled_at = :at
                         WHERE id = :id
                        """)
                .param("tokens", actualTokens)
                .param("cost", actualCostUsd)
                .param("ledgerId", ledgerId)
                .param("at", utc(at))
                .param("id", reservationId)
                .update();
        return after;
    }

    @Override
    public BudgetUsage release(UUID reservationId, ReservationState to, Instant at) {
        if (to != ReservationState.RELEASED && to != ReservationState.EXPIRED) {
            throw new IllegalArgumentException("release ends in RELEASED or EXPIRED, not " + to);
        }
        Optional<Reservation> open = lockOpen(reservationId);
        if (open.isEmpty()) {
            return usageOf(reservationId);
        }
        BudgetUsage after = moveOut(open.get(), 0, BigDecimal.ZERO, at);
        jdbc.sql("UPDATE budget_reservation SET state = :state, settled_at = :at WHERE id = :id")
                .param("state", to.name())
                .param("at", utc(at))
                .param("id", reservationId)
                .update();
        return after;
    }

    @Override
    public void holdUnknown(UUID reservationId, UUID ledgerId) {
        jdbc.sql("""
                        UPDATE budget_reservation SET state = 'UNKNOWN_OUTCOME', ledger_id = COALESCE(:ledgerId, ledger_id)
                         WHERE id = :id AND state = 'RESERVED'
                        """)
                .param("ledgerId", ledgerId)
                .param("id", reservationId)
                .update();
    }

    @Override
    public Optional<Reservation> find(UUID reservationId) {
        return jdbc.sql("SELECT * FROM budget_reservation WHERE id = :id")
                .param("id", reservationId)
                .query(RESERVATION)
                .optional();
    }

    @Override
    public List<Reservation> findUnprojected(Instant reservedBefore) {
        return jdbc.sql("""
                        SELECT * FROM budget_reservation
                         WHERE state = 'RESERVED' AND projected_to_cache = FALSE AND reserved_at < :before
                        """)
                .param("before", utc(reservedBefore))
                .query(RESERVATION)
                .list();
    }

    @Override
    public List<Reservation> findExpired(Instant now) {
        return jdbc.sql("""
                        SELECT * FROM budget_reservation
                         WHERE state = 'RESERVED' AND projected_to_cache = TRUE AND expires_at < :now
                        """)
                .param("now", utc(now))
                .query(RESERVATION)
                .list();
    }

    @Override
    public List<Reservation> findUnknownReservedBefore(Instant reservedBefore) {
        return jdbc.sql("SELECT * FROM budget_reservation WHERE state = 'UNKNOWN_OUTCOME' AND reserved_at < :before")
                .param("before", utc(reservedBefore))
                .query(RESERVATION)
                .list();
    }

    @Override
    public Held held() {
        return jdbc.sql("""
                        SELECT count(*) FILTER (WHERE state = 'RESERVED')          AS reserved,
                               count(*) FILTER (WHERE state = 'UNKNOWN_OUTCOME')   AS unknown_outcome,
                               min(reserved_at) FILTER (WHERE state = 'UNKNOWN_OUTCOME') AS oldest_unknown
                          FROM budget_reservation
                         WHERE state IN ('RESERVED', 'UNKNOWN_OUTCOME')
                        """)
                .query((rs, n) -> new Held(rs.getLong("reserved"), rs.getLong("unknown_outcome"),
                        Optional.ofNullable(rs.getTimestamp("oldest_unknown")).map(java.sql.Timestamp::toInstant)))
                .single();
    }

    @Override
    public List<String> tenantsActiveSince(Instant since) {
        return jdbc.sql("""
                        SELECT tenant_id FROM budget_window_usage WHERE updated_at >= :since
                        UNION
                        SELECT tenant_id FROM budget_limit WHERE updated_at >= :since
                        """)
                .param("since", utc(since))
                .query(String.class)
                .list();
    }

    /** The reservation, locked, if it still holds capacity. A second settle or release is a no-op. */
    private Optional<Reservation> lockOpen(UUID reservationId) {
        return jdbc.sql("""
                        SELECT * FROM budget_reservation
                         WHERE id = :id AND state IN ('RESERVED', 'UNKNOWN_OUTCOME') FOR UPDATE
                        """)
                .param("id", reservationId)
                .query(RESERVATION)
                .optional();
    }

    private BudgetUsage moveOut(Reservation r, long settleTokens, BigDecimal settleCost, Instant at) {
        return jdbc.sql("""
                        UPDATE budget_window_usage
                           SET active_reserved_tokens = active_reserved_tokens - :estTokens,
                               active_reserved_cost_usd = active_reserved_cost_usd - :estCost,
                               settled_tokens = settled_tokens + :tokens,
                               settled_cost_usd = settled_cost_usd + :cost,
                               version = version + 1, updated_at = :at
                         WHERE tenant_id = :tenantId AND window_start = :start
                     RETURNING\s""" + USAGE_COLUMNS)
                .param("estTokens", r.estimatedTokens())
                .param("estCost", r.estimatedCostUsd())
                .param("tokens", settleTokens)
                .param("cost", settleCost)
                .param("at", utc(at))
                .param("tenantId", r.tenantId())
                .param("start", utc(r.windowStart()))
                .query(USAGE)
                .single();
    }

    private BudgetUsage usageOf(UUID reservationId) {
        return find(reservationId).map(r -> usage(r.tenantId(), r.windowStart())).orElse(BudgetUsage.EMPTY);
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
