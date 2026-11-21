// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.error;

import com.explore.aigateway.api.telemetry.ApiErrorMetrics;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import java.io.IOException;

/** Writes an {@link ApiError} from a filter, where there is no controller advice to do it. */
@Component
public class ApiErrorWriter {

    private final ObjectMapper objectMapper;
    private final ApiErrorMetrics metrics;

    public ApiErrorWriter(ObjectMapper objectMapper, ApiErrorMetrics metrics) {
        this.objectMapper = objectMapper;
        this.metrics = metrics;
    }

    public void write(HttpServletResponse response, HttpStatus status, ApiError error) throws IOException {
        metrics.record(error.code());
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), error);
    }
}
