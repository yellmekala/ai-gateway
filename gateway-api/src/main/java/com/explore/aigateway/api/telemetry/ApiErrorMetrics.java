// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.telemetry;

import com.explore.aigateway.api.error.ApiError;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.util.regex.Pattern;

/**
 * Every error response, counted by its {@code code}: {@code gateway.api.errors}.
 * <p>
 * Some refusals write no ledger row on purpose: a rate limit, an oversized body, a bad token, a tenant override, an
 * idempotency conflict (SYSTEM_DESIGN.md, "Rate limiting happens before the claim and writes nothing"). They are not
 * invocations, so the invocation metrics cannot see them; this counter is how abuse becomes visible without a database
 * row per refused request. The code is the API's own stable, machine-readable code, never a message, and it passes
 * through a {@link BoundedLabel}: shape {@code [A-Z][A-Z_]*} and at most {@value #MAX_CODES} distinct values.
 * <p>
 * Two entry points, because errors leave by two routes: filters write through {@code ApiErrorWriter}, which
 * calls {@link #record}, and controller-advice responses pass through {@link Advice}.
 */
@Component
public class ApiErrorMetrics {

    public static final String ERRORS = "gateway.api.errors";
    public static final int MAX_CODES = 64;

    private final MeterRegistry meters;
    private final BoundedLabel codes = new BoundedLabel(MAX_CODES, Pattern.compile("[A-Z][A-Z_]{1,47}"));

    public ApiErrorMetrics(MeterRegistry meters) {
        this.meters = meters;
    }

    public void record(String code) {
        meters.counter(ERRORS, "code", codes.valueOf(code)).increment();
    }

    /** Counts the {@link ApiError} bodies written by the controller advice. Leaves the body untouched. */
    @ControllerAdvice
    static class Advice implements ResponseBodyAdvice<Object> {

        private final ApiErrorMetrics metrics;

        Advice(ApiErrorMetrics metrics) {
            this.metrics = metrics;
        }

        @Override
        public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
            return true;
        }

        @Override
        public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType selectedContentType,
                                      Class<? extends HttpMessageConverter<?>> selectedConverterType,
                                      ServerHttpRequest request, ServerHttpResponse response) {
            if (body instanceof ApiError error) {
                metrics.record(error.code());
            }
            return body;
        }
    }
}
