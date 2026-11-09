package com.explore.aigateway.core.security;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One detection event: which kind, how many, what was done. There is deliberately no field that could
 * hold the matched value, the text around it, or a sample.
 */
public record SecurityAuditEntry(UUID id, String tenantId, String subject, UUID correlationId, String detectorType,
                                 int matchCount, BigDecimal riskScore, String action, Instant createdAt) {

    public static final String INJECTION = "INJECTION";
    public static final String MASK = "MASK";
}
