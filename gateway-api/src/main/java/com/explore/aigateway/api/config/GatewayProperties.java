package com.explore.aigateway.api.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;
import java.util.List;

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
                                @Valid @NotNull Security security,
                                @Valid @NotNull Routing routing,
                                @Valid @NotNull Provider provider,
                                @Valid Openai openai) {

    public record Idempotency(@NotNull Duration claimTtl) {
    }

    public record Ledger(@Min(1) int partitionMonthsAhead) {
    }

    /** Model keys in the operator's order of preference (ADR-6: consumers never choose). */
    public record Routing(@NotEmpty List<@NotBlank String> models) {
    }

    /** {@code maxAttempts} includes the first call; only NOT_SENT and RETRYABLE_FAILURE are ever repeated. */
    public record Provider(@Min(1) @Max(5) int maxAttempts, @NotNull Duration retryBackoff) {
    }

    /** Read only under the {@code real-provider} profile. The key comes from the environment, never a file in the repo. */
    public record Openai(@NotBlank String baseUrl, String apiKey, @NotNull Duration connectTimeout,
                         @NotNull Duration readTimeout) {
        @Override
        public String toString() {
            return "Openai[baseUrl=" + baseUrl + ", apiKey=<redacted>]";
        }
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
