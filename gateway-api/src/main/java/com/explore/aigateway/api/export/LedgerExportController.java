// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.export;

import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.api.security.TenantContextFactory;
import com.explore.aigateway.core.audit.AuditAction;
import com.explore.aigateway.core.audit.AuditEvent;
import com.explore.aigateway.core.audit.AuditStore;
import com.explore.aigateway.core.tenant.TenantContext;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Ledger metadata export (ADR-19, plan 11.12), for operators ({@code GATEWAY_OPERATOR}, under {@code /api/v1/admin}).
 * <p>
 * Same shape as the other operator endpoints: the tenant is a path segment checked against the tenant pattern, the
 * acting operator comes from the token, and each export and purge writes an audit row with counts and the key only.
 * The window is bounded (at most 31 days, as the ledger explorer); a window with too many rows is refused rather than
 * exported partly. Present only when {@code gateway.export.enabled} is true.
 */
@RestController
@Validated
@ConditionalOnProperty(prefix = "gateway.export", name = "enabled", havingValue = "true")
@RequestMapping("/api/v1/admin/ledger-exports")
public class LedgerExportController {

    private static final String TENANT_PATTERN = "[A-Za-z0-9][A-Za-z0-9._-]{0,63}";
    private static final Duration MAX_WINDOW = Duration.ofDays(31);

    public record ExportRequest(@NotNull Instant from, @NotNull Instant to) {
    }

    public record ExportView(String tenantId, String key, int rows) {
    }

    public record ListView(String tenantId, List<String> keys) {
    }

    public record PurgeView(String tenantId, int objectsRemoved) {
    }

    private final LedgerExportService exports;
    private final AuditStore audit;
    private final TenantContextFactory tenants;
    private final Clock clock;

    public LedgerExportController(LedgerExportService exports, AuditStore audit, TenantContextFactory tenants,
                                  Clock clock) {
        this.exports = exports;
        this.audit = audit;
        this.tenants = tenants;
        this.clock = clock;
    }

    @PostMapping("/{tenantId}")
    public ExportView export(@PathVariable @Pattern(regexp = TENANT_PATTERN) String tenantId,
                             @RequestBody @Validated ExportRequest request) {
        if (!request.from().isBefore(request.to()) || Duration.between(request.from(), request.to()).compareTo(MAX_WINDOW) > 0) {
            throw new GatewayException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST",
                    "The window must have from before to and be at most 31 days.", null, null);
        }
        TenantContext operator = tenants.current();
        LedgerExportService.ExportResult result;
        try {
            result = exports.export(tenantId, request.from(), request.to());
        } catch (LedgerExportService.TooManyRows tooMany) {
            throw new GatewayException(HttpStatus.UNPROCESSABLE_ENTITY, "EXPORT_TOO_LARGE",
                    "Too many ledger rows in this window for one export. Export a shorter window.", null, null);
        } catch (software.amazon.awssdk.core.exception.SdkException storeFailure) {
            throw new GatewayException(HttpStatus.SERVICE_UNAVAILABLE, "EXPORT_STORE_UNAVAILABLE",
                    "The export store did not accept the object. Nothing was confirmed written; retry.", null, null);
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("from", request.from().toString());
        details.put("to", request.to().toString());
        details.put("rows", result.rows());
        details.put("key", result.key());
        audit.append(new AuditEvent(UUID.randomUUID(), tenantId, operator.subject(), AuditAction.LEDGER_EXPORTED,
                "ledger_export", result.key(), details, clock.instant()));
        return new ExportView(tenantId, result.key(), result.rows());
    }

    @GetMapping("/{tenantId}")
    public ListView list(@PathVariable @Pattern(regexp = TENANT_PATTERN) String tenantId) {
        return new ListView(tenantId, exports.keys(tenantId));
    }

    @DeleteMapping("/{tenantId}")
    public PurgeView purge(@PathVariable @Pattern(regexp = TENANT_PATTERN) String tenantId) {
        TenantContext operator = tenants.current();
        int removed = exports.purge(tenantId);
        audit.append(new AuditEvent(UUID.randomUUID(), tenantId, operator.subject(), AuditAction.LEDGER_EXPORT_PURGED,
                "ledger_export", tenantId, Map.of("objectsRemoved", removed), clock.instant()));
        return new PurgeView(tenantId, removed);
    }
}
