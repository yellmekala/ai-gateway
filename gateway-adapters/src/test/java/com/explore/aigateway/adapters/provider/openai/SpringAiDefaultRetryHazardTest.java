// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.openai;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.retry.RetryUtils;
import org.springframework.web.client.ResourceAccessException;

import java.net.http.HttpTimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins the reason {@link OpenAiModelProvider} does not use {@code OpenAiChatModel} (ADR-15).
 * <p>
 * Spring AI's shipped retry templates retry {@code ResourceAccessException}. RestClient raises exactly
 * that for a read timeout after the request was sent. This test shows the shipped behaviour so that,
 * if a Spring AI upgrade changes it, the build says so and the decision can be revisited on evidence.
 * It uses the short template (100 ms backoff) to stay fast; the default one has the same rule with
 * a 2 s backoff and 10 attempts.
 */
@DisplayName("Spring AI default retry re-sends post-send timeouts (ADR-15 evidence)")
class SpringAiDefaultRetryHazardTest {

    @Test
    @DisplayName("a read timeout wrapped as ResourceAccessException is retried by the shipped template")
    void shippedTemplateRetriesTimeouts() {
        AtomicInteger sends = new AtomicInteger();
        String result = RetryUtils.SHORT_RETRY_TEMPLATE.execute(ctx -> {
            if (sends.incrementAndGet() == 1) {
                throw new ResourceAccessException("I/O error on POST", new HttpTimeoutException("request timed out"));
            }
            return "second send";
        });

        assertEquals("second send", result);
        assertEquals(2, sends.get(), "two sends of one logical call: the double charge ADR-12 forbids");
    }
}
