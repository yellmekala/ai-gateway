package com.explore.aigateway.core.tenant;

import java.util.Objects;
import java.util.Set;

/**
 * Who is calling, as established by a validated token and nothing else.
 * <p>
 * There is deliberately no constructor path from a header, a body field or a path variable. The
 * api module builds this from the verified JWT and passes it down; every repository read takes the
 * tenant from here. If you find yourself creating one from request data, stop: that is the
 * cross-tenant bug this type exists to make awkward.
 */
public record TenantContext(String tenantId, String subject, Set<String> roles) {

    public TenantContext {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId is required");
        }
        if (subject == null || subject.isBlank()) {
            throw new IllegalArgumentException("subject is required");
        }
        roles = roles == null ? Set.of() : Set.copyOf(roles);
    }

    public boolean hasRole(String role) {
        return roles.contains(Objects.requireNonNull(role));
    }
}
