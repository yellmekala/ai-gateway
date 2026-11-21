// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.persistence.review;

import com.explore.aigateway.adapters.persistence.json.JsonColumns;
import com.explore.aigateway.core.review.ReviewItem;
import com.explore.aigateway.core.review.ReviewLabel;
import com.explore.aigateway.core.review.ReviewQueueStore;
import com.explore.aigateway.core.review.ReviewReason;
import com.explore.aigateway.core.review.ReviewStatus;
import com.fasterxml.jackson.core.type.TypeReference;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/** Plain JDBC so {@link #append} joins the ledger transaction. Every query carries the tenant. */
@Component
public class JdbcReviewQueueStore implements ReviewQueueStore {

    private static final String COLUMNS = """
            id, tenant_id, caller_subject, ledger_id, correlation_id, prompt_id, prompt_version, prompt_hash, reasons,
            risk_score, risk_action, data_sensitivity, detector_counts::text AS detector_counts, status, label, reviewer,
            created_at, decided_at""";

    private static final RowMapper<ReviewItem> ROW = (rs, n) -> {
        Timestamp decided = rs.getTimestamp("decided_at");
        String label = rs.getString("label");
        return new ReviewItem(rs.getObject("id", UUID.class), rs.getString("tenant_id"),
                rs.getString("caller_subject"), rs.getObject("ledger_id", UUID.class),
                rs.getObject("correlation_id", UUID.class), rs.getString("prompt_id"),
                (Integer) rs.getObject("prompt_version"), rs.getString("prompt_hash"),
                Arrays.stream(rs.getString("reasons").split(",")).map(ReviewReason::valueOf).toList(),
                rs.getBigDecimal("risk_score"), rs.getString("risk_action"), rs.getString("data_sensitivity"),
                JsonColumns.read(rs.getString("detector_counts"), new TypeReference<Map<String, Integer>>() {
                }),
                ReviewStatus.valueOf(rs.getString("status")), label == null ? null : ReviewLabel.valueOf(label),
                rs.getString("reviewer"), rs.getTimestamp("created_at").toInstant(),
                decided == null ? null : decided.toInstant());
    };

    private final JdbcClient jdbc;

    public JdbcReviewQueueStore(DataSource dataSource) {
        this.jdbc = JdbcClient.create(dataSource);
    }

    @Override
    public void append(ReviewItem item) {
        jdbc.sql("""
                        INSERT INTO review_item (id, tenant_id, caller_subject, ledger_id, correlation_id, prompt_id,
                            prompt_version, prompt_hash, reasons, risk_score, risk_action, data_sensitivity,
                            detector_counts, status, created_at)
                        VALUES (:id, :tenantId, :caller, :ledgerId, :correlationId, :promptId, :promptVersion,
                            :promptHash, :reasons, :riskScore, :riskAction, :sensitivity, CAST(:counts AS jsonb),
                            'PENDING', :createdAt)
                        """)
                .param("id", item.id())
                .param("tenantId", item.tenantId())
                .param("caller", item.callerSubject())
                .param("ledgerId", item.ledgerId())
                .param("correlationId", item.correlationId())
                .param("promptId", item.promptId())
                .param("promptVersion", item.promptVersion())
                .param("promptHash", item.promptHash())
                .param("reasons", item.reasons().stream().map(Enum::name).collect(Collectors.joining(",")))
                .param("riskScore", item.riskScore())
                .param("riskAction", item.riskAction())
                .param("sensitivity", item.dataSensitivity())
                .param("counts", JsonColumns.write(item.detectorCounts()))
                .param("createdAt", item.createdAt().atOffset(ZoneOffset.UTC))
                .update();
    }

    @Override
    public List<ReviewItem> list(String tenantId, ReviewStatus status, int limit) {
        return jdbc.sql("SELECT " + COLUMNS + """
                         FROM review_item
                        WHERE tenant_id = :tenantId AND (CAST(:status AS VARCHAR) IS NULL OR status = :status)
                        ORDER BY created_at DESC, id
                        LIMIT :limit
                        """)
                .param("tenantId", tenantId)
                .param("status", status == null ? null : status.name())
                .param("limit", limit)
                .query(ROW)
                .list();
    }

    @Override
    public Optional<ReviewItem> find(String tenantId, UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM review_item WHERE tenant_id = :tenantId AND id = :id")
                .param("tenantId", tenantId)
                .param("id", id)
                .query(ROW)
                .optional();
    }

    @Override
    public boolean decide(String tenantId, UUID id, ReviewStatus decision, ReviewLabel label, String reviewer,
                          Instant at) {
        return jdbc.sql("""
                        UPDATE review_item SET status = :status, label = :label, reviewer = :reviewer, decided_at = :at
                        WHERE tenant_id = :tenantId AND id = :id AND status = 'PENDING'
                        """)
                .param("status", decision.name())
                .param("label", label.name())
                .param("reviewer", reviewer)
                .param("at", at.atOffset(ZoneOffset.UTC))
                .param("tenantId", tenantId)
                .param("id", id)
                .update() == 1;
    }
}
