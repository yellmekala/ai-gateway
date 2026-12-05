// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.console;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Runtime settings for the console build baked into the image, served as {@code /console-config.js}. All optional:
 * blank issuer or client means no SSO button (paste sign-in only); blank api base means same origin.
 * None of these is a secret: the issuer and the public client id are visible to every browser anyway.
 */
@ConfigurationProperties(prefix = "gateway.console.ui")
public record ConsoleUiProperties(String oidcIssuer, String oidcClientId, String apiBase) {
}
