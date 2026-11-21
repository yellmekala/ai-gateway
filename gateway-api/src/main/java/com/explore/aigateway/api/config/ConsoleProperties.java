// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.List;

/**
 * What the operator console needs from the gateway (Phase 9).
 *
 * @param allowedOrigins browser origins that may call the API. Empty (the default) means none: a browser on another
 *                       origin is refused, which is the right answer for a deployment with no console.
 * @param feedMaxPerTenant   concurrent live-feed connections per tenant per replica
 * @param feedMaxLife        a feed connection is closed after this long and the client reconnects, so a token that
 *                           expired during a long connection cannot keep a stream open
 * @param feedHeartbeat      keep-alive comment interval, so a proxy does not close an idle stream
 */
@Validated
@ConfigurationProperties(prefix = "gateway.console")
public record ConsoleProperties(@DefaultValue List<String> allowedOrigins,
                                @DefaultValue("5") @Min(1) @Max(50) int feedMaxPerTenant,
                                @DefaultValue("10m") @NotNull Duration feedMaxLife,
                                @DefaultValue("15s") @NotNull Duration feedHeartbeat) {
}
