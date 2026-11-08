package com.explore.aigateway.api.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * Everything the gateway reads from configuration, validated at startup.
 * <p>
 * A missing issuer or audience fails the boot rather than producing a resource server that accepts
 * tokens meant for someone else.
 */
@Validated
@ConfigurationProperties(prefix = "gateway")
public record GatewayProperties(@NotBlank String policyVersion,
                                @Valid @NotNull Idempotency idempotency,
                                @Valid @NotNull Ledger ledger,
                                @Valid @NotNull Security security) {

    public record Idempotency(@NotNull Duration claimTtl) {
    }

    public record Ledger(@Min(1) int partitionMonthsAhead) {
    }

    /**
     * Exactly one of {@code jwkSetUri} or {@code publicKeyLocation} must be set. JWK set for a real
     * issuer (rotation for free); a public key file for local runs and tests.
     */
    public record Security(@NotBlank String issuer,
                           @NotBlank String audience,
                           String jwkSetUri,
                           String publicKeyLocation,
                           @NotNull Duration clockSkew) {
    }
}
