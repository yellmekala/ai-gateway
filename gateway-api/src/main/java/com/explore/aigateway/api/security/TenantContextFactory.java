// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.security;

import com.explore.aigateway.core.tenant.TenantContext;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The single place a {@link TenantContext} is built, and it reads only the validated JWT.
 */
@Component
public class TenantContextFactory {

    public static final String TENANT_CLAIM = "tenant_id";
    public static final String ROLES_CLAIM = "roles";
    public static final String AZP_CLAIM = "azp";
    public static final String CLIENT_ID_CLAIM = "client_id";

    public TenantContext current() {
        if (!(SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken token)) {
            // Unreachable for authenticated endpoints; failing loudly beats a request with no tenant.
            throw new IllegalStateException("No JWT authentication in the security context");
        }
        return fromJwt(token.getToken());
    }

    static TenantContext fromJwt(Jwt jwt) {
        return new TenantContext(jwt.getClaimAsString(TENANT_CLAIM), jwt.getSubject(), roles(jwt), clientId(jwt));
    }

    /**
     * D1.3.1: the OAuth client the token was issued to, which keys the tool allow-list. {@code azp} first (what an
     * OIDC provider such as a Keycloak realm emits), then {@code client_id} (RFC 9068 access tokens). A value that is
     * not a plain string is ignored rather than coerced; the caller then has no client and may offer no tools.
     */
    static String clientId(Jwt jwt) {
        for (String claim : new String[]{AZP_CLAIM, CLIENT_ID_CLAIM}) {
            if (jwt.getClaims().get(claim) instanceof String value && !value.isBlank() && value.length() <= 128) {
                return value;
            }
        }
        return null;
    }

    static Collection<GrantedAuthority> authorities(Jwt jwt) {
        return roles(jwt).stream()
                .map(role -> (GrantedAuthority) new SimpleGrantedAuthority("ROLE_" + role))
                .toList();
    }

    private static Set<String> roles(Jwt jwt) {
        List<String> roles = jwt.getClaimAsStringList(ROLES_CLAIM);
        return roles == null ? Set.of() : new LinkedHashSet<>(roles);
    }
}
