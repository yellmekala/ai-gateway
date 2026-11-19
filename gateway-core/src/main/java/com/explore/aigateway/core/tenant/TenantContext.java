// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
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
 * <p>
 * {@code clientId} (D1.3.1) is the token's OAuth client ({@code azp}, else {@code client_id}), null when the token
 * names none. It keys the per-client tool allow-list; it is never a tenant and never widens one.
 */
public record TenantContext(String tenantId, String subject, Set<String> roles, String clientId) {

    public TenantContext {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId is required");
        }
        if (subject == null || subject.isBlank()) {
            throw new IllegalArgumentException("subject is required");
        }
        roles = roles == null ? Set.of() : Set.copyOf(roles);
        clientId = clientId == null || clientId.isBlank() ? null : clientId;
    }

    /** A caller whose token names no OAuth client: it may not offer tools. */
    public TenantContext(String tenantId, String subject, Set<String> roles) {
        this(tenantId, subject, roles, null);
    }

    public boolean hasRole(String role) {
        return roles.contains(Objects.requireNonNull(role));
    }
}
