// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.config;

import com.explore.aigateway.adapters.export.S3LedgerExportSink;
import com.explore.aigateway.api.export.LedgerExportService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;

import java.net.URI;

/**
 * Phase 11.12. The export exists only when enabled with a bucket. Credentials from the AWS default chain: the task role
 * in the reference deployment, environment variables for MinIO locally. Nothing is read from this configuration that
 * is a secret.
 */
@Configuration
@ConditionalOnProperty(prefix = "gateway.export", name = "enabled", havingValue = "true")
public class ExportWiring {

    @Bean
    S3LedgerExportSink ledgerExportSink(GatewayProperties properties) {
        GatewayProperties.Export export = properties.export();
        if (export.bucket() == null || export.bucket().isBlank()) {
            throw new IllegalStateException("gateway.export.enabled needs gateway.export.bucket");
        }
        URI endpoint = export.endpoint() == null || export.endpoint().isBlank() ? null : URI.create(export.endpoint());
        return new S3LedgerExportSink(new S3LedgerExportSink.Settings(export.bucket(), export.region(), endpoint,
                export.pathStyle(), export.timeout()), DefaultCredentialsProvider.builder().build());
    }

    @Bean
    LedgerExportService ledgerExportService(JdbcTemplate jdbc, S3LedgerExportSink sink, GatewayProperties properties) {
        return new LedgerExportService(jdbc, sink, properties.export().maxRows());
    }
}
