// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.openai;

import java.time.Duration;
import java.util.Objects;

/**
 * Connection settings for the OpenAI adapter.
 * <p>
 * {@code connectTimeout} is kept shorter than {@code readTimeout} on purpose. A connect timeout is
 * proof the request never left, so it classifies as {@code NOT_SENT}; if the overall read timeout
 * fired first during a slow connect, the same failure would look post-send and be held as unknown.
 * {@code toString()} never prints the key.
 */
public record OpenAiSettings(String baseUrl, String apiKey, Duration connectTimeout, Duration readTimeout) {

    public OpenAiSettings {
        Objects.requireNonNull(baseUrl, "baseUrl");
        Objects.requireNonNull(connectTimeout, "connectTimeout");
        Objects.requireNonNull(readTimeout, "readTimeout");
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("an OpenAI API key is required when the OpenAI adapter is enabled "
                    + "(set OPENAI_API_KEY in the environment)");
        }
        if (connectTimeout.compareTo(readTimeout) >= 0) {
            throw new IllegalArgumentException("connectTimeout must be shorter than readTimeout");
        }
    }

    @Override
    public String toString() {
        return "OpenAiSettings[baseUrl=" + baseUrl + ", apiKey=<redacted>, connectTimeout=" + connectTimeout
                + ", readTimeout=" + readTimeout + "]";
    }
}
