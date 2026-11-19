// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.bedrock;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;

/**
 * Connection settings for the Bedrock adapter (Phase 11.1).
 * <p>
 * There is no key here. Credentials come from the AWS default chain at call time: environment, profile, or the ECS
 * task role in a deployment (11.5). {@code endpoint} is null in a deployment, where the SDK derives
 * {@code bedrock-runtime.<region>.amazonaws.com}; tests set it to a local fake.
 * <p>
 * {@code connectTimeout} is shorter than {@code readTimeout}, as for OpenAI, but see
 * {@link BedrockFailureTranslator}: the URL-connection client reports both as the same exception type, so the
 * distinction is not available to the classifier here.
 */
public record BedrockSettings(String region, URI endpoint, Duration connectTimeout, Duration readTimeout) {

    public BedrockSettings {
        Objects.requireNonNull(region, "region");
        Objects.requireNonNull(connectTimeout, "connectTimeout");
        Objects.requireNonNull(readTimeout, "readTimeout");
        if (region.isBlank()) {
            throw new IllegalArgumentException("a Bedrock region is required");
        }
        if (connectTimeout.compareTo(readTimeout) >= 0) {
            throw new IllegalArgumentException("connectTimeout must be shorter than readTimeout");
        }
    }

    /** The host the SDK will call, for the egress check before any client exists. */
    public String baseUrl() {
        return endpoint != null ? endpoint.toString() : "https://bedrock-runtime." + region + ".amazonaws.com";
    }
}
