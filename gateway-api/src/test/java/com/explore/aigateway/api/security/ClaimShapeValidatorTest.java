// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V-6 boundary: a {@code tenant_id} of exactly 64 characters fits the {@code VARCHAR(64)} ledger columns and is
 * accepted; 65 characters is rejected at the door (401), never truncated or hashed, so no ledger row can be written
 * under a tenant other than the one the token names.
 */
class ClaimShapeValidatorTest {

    private final ClaimShapeValidator validator = new ClaimShapeValidator();

    private static Jwt token(Object tenant) {
        Jwt.Builder b = Jwt.withTokenValue("t").header("alg", "RS256")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60))
                .subject("svc-client").claim("roles", List.of("USER"));
        if (tenant != null) b.claim(TenantContextFactory.TENANT_CLAIM, tenant);
        return b.build();
    }

    @Test
    @DisplayName("tenant_id of exactly 64 characters is accepted")
    void sixtyFourAccepted() {
        assertFalse(validator.validate(token("t".repeat(64))).hasErrors());
    }

    @Test
    @DisplayName("tenant_id of 65 characters, blank, missing or non-string is rejected")
    void outOfShapeRejected() {
        assertTrue(validator.validate(token("t".repeat(65))).hasErrors());
        assertTrue(validator.validate(token(" ")).hasErrors());
        assertTrue(validator.validate(token(null)).hasErrors());
        assertTrue(validator.validate(token(42)).hasErrors());
    }
}
