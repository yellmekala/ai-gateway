// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
package com.explore.aigateway.api.security;

import com.explore.aigateway.api.config.ConsoleProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.cors.CorsConfiguration;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

@DisplayName("CORS origins from configuration")
class CorsSourceTest {

    private static ConsoleProperties props(List<String> origins) {
        return new ConsoleProperties(origins, 5, Duration.ofMinutes(10), Duration.ofSeconds(15));
    }

    private static CorsConfiguration resolve(ConsoleProperties p) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/invocations");
        request.setServletPath("/api/v1/invocations");
        return SecurityConfig.corsSource(p).getCorsConfiguration(request);
    }

    @Test
    @DisplayName("several exact origins are all allowed, and credentials are never allowed")
    void multipleOrigins() {
        CorsConfiguration c = resolve(props(List.of("http://localhost:5173", "https://console.example.test")));
        assertEquals(List.of("http://localhost:5173", "https://console.example.test"), c.getAllowedOrigins());
        assertFalse(Boolean.TRUE.equals(c.getAllowCredentials()));
    }

    @Test
    @DisplayName("no origin configured means no CORS configuration")
    void emptyMeansNone() {
        assertNull(resolve(props(List.of())));
    }

    @Test
    @DisplayName("a wildcard origin is refused at startup")
    void wildcardRefused() {
        assertThrows(IllegalStateException.class, () -> SecurityConfig.corsSource(props(List.of("*"))));
    }
}
