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

    public TenantContext current() {
        if (!(SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken token)) {
            // Unreachable for authenticated endpoints; failing loudly beats a request with no tenant.
            throw new IllegalStateException("No JWT authentication in the security context");
        }
        return fromJwt(token.getToken());
    }

    static TenantContext fromJwt(Jwt jwt) {
        return new TenantContext(jwt.getClaimAsString(TENANT_CLAIM), jwt.getSubject(), roles(jwt));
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
