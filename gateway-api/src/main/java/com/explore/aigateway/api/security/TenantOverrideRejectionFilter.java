// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.security;

import com.explore.aigateway.api.error.ApiError;
import com.explore.aigateway.api.error.ApiErrorWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;

/**
 * Refuses any request that tries to name a tenant through a header or query parameter.
 * <p>
 * Ignoring the header would also be safe, since nothing reads it. Refusing it is better: a caller
 * that sends one has a bug or is probing, and either way should find out at once. The same rule
 * applies to internal callers; a header is untrusted wherever it came from.
 * <p>
 * Not a {@code @Component}: Boot registers every servlet-filter bean in the plain servlet chain
 * as well, and this filter belongs inside the security chain only. {@link SecurityConfig} owns it.
 */
public class TenantOverrideRejectionFilter extends OncePerRequestFilter {

    private static final Set<String> TENANT_NAMES = Set.of("x-tenant-id", "x-tenant", "tenant-id", "tenant_id",
            "tenantid", "tenant");

    private final ApiErrorWriter errorWriter;

    public TenantOverrideRejectionFilter(ApiErrorWriter errorWriter) {
        this.errorWriter = errorWriter;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        boolean header = Collections.list(request.getHeaderNames()).stream()
                .anyMatch(name -> TENANT_NAMES.contains(name.toLowerCase(Locale.ROOT)));
        boolean param = request.getParameterMap().keySet().stream()
                .anyMatch(name -> TENANT_NAMES.contains(name.toLowerCase(Locale.ROOT)));
        if (header || param) {
            errorWriter.write(response, HttpStatus.BAD_REQUEST, ApiError.of("TENANT_OVERRIDE_REJECTED",
                    "Tenant is taken from the access token only. Remove the tenant header or parameter."));
            return;
        }
        chain.doFilter(request, response);
    }
}
