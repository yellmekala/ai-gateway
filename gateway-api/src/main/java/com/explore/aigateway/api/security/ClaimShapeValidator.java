// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.security;

import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.Collection;

/**
 * The identity claims must have the type and size the ledger columns hold: {@code tenant_id} a string of 1 to 64
 * characters, {@code sub} a string of 1 to 128, {@code roles} absent or a list of strings. A wrong shape is a 401 at
 * the door; before this check a numeric {@code tenant_id} reached the application and became a 500.
 */
final class ClaimShapeValidator implements OAuth2TokenValidator<Jwt> {

    private static final OAuth2TokenValidatorResult INVALID = OAuth2TokenValidatorResult.failure(
            new OAuth2Error("invalid_token", "An identity claim has the wrong type or size.", null));

    @Override
    public OAuth2TokenValidatorResult validate(Jwt jwt) {
        boolean ok = boundedString(jwt.getClaims().get(TenantContextFactory.TENANT_CLAIM), 64)
                && boundedString(jwt.getClaims().get("sub"), 128)
                && rolesShape(jwt.getClaims().get(TenantContextFactory.ROLES_CLAIM));
        return ok ? OAuth2TokenValidatorResult.success() : INVALID;
    }

    private static boolean boundedString(Object value, int max) {
        return value instanceof String s && !s.isBlank() && s.length() <= max;
    }

    private static boolean rolesShape(Object value) {
        return value == null
                || (value instanceof Collection<?> c && c.stream().allMatch(r -> boundedString(r, 64)));
    }
}
