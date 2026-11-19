// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import com.explore.aigateway.core.budget.Enforcement;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.sensitivity.DataSensitivity;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;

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
                                @Valid Openai openai,
                                @Valid Bedrock bedrock,
                                @Valid @NotNull Budget budget,
                                @Valid @NotNull Redis redis,
                                @Valid @NotNull Cache cache,
                                @Valid @NotNull Resilience resilience,
                                @Valid @NotNull Risk risk,
                                @Valid Sensitivity sensitivity,
                                @Valid @NotNull RateLimit rateLimit,
                                @Valid @NotNull Limits limits,
                                @Valid @NotNull Egress egress,
                                @Valid @NotNull DebugCapture debugCapture,
                                @Valid @NotNull Eval eval,
                                @Valid @NotNull Streaming streaming,
                                @Valid @NotNull Outbox outbox,
                                @Valid @NotNull Export export) {

    /**
     * Ledger metadata export to object storage (Phase 11.12, ADR-19). Off by default. {@code endpoint} empty means AWS
     * S3 for the region; set for MinIO, with {@code pathStyle}. Credentials come from the AWS default chain.
     */
    public record Export(boolean enabled, String bucket, String region, String endpoint, boolean pathStyle,
                         @NotNull Duration timeout, @Min(1) @Max(1000000) int maxRows) {
    }

    /**
     * The outbox relay and its retention (Phase 8). The relay is off unless enabled with a broker address: a
     * gateway with no broker still serves, and its outbox rows wait in Postgres until a relay runs.
     * {@code poisonThreshold} counts only event-specific failures, never a broker outage.
     * {@code alertOwner} is named in every poison alert: an alert nobody owns is a disabled alert.
     */
    public record Outbox(@Valid @NotNull Relay relay, @Valid @NotNull Retention retention) {

        public record Relay(boolean enabled, String bootstrapServers, @NotNull Duration interval,
                            @Min(1) @Max(1000) int batchSize, @Min(1) @Max(100) int poisonThreshold,
                            @NotNull Duration sendTimeout, @Min(1) @Max(5) int replicationFactor,
                            boolean createTopics, @NotBlank String alertOwner) {
        }

        /** Published rows are deleted only after {@code replayWindow}; unpublished rows never. */
        public record Retention(@NotNull Duration replayWindow, @NotNull Duration interval,
                                @Min(1) @Max(100000) int batchLimit) {
        }
    }

    /**
     * The evaluation gate. The threshold is configuration, never a request field: a caller who could
     * lower it per run could clear any candidate.
     */
    public record Eval(@DecimalMin("1.00") @jakarta.validation.constraints.DecimalMax("100.00") BigDecimal thresholdPct,
                       @Valid Judge judge) {

        /**
         * Model-graded scoring (14.1, ADR-22). Off by default: every judge call is a paid call on a real provider.
         * The score is advisory and stored apart from the run; there is no setting that makes it gate promotion.
         */
        public record Judge(boolean enabled) {
        }

        public boolean judgeEnabled() {
            return judge != null && judge.enabled();
        }
    }


    /**
     * Streamed calls (Phase 7). {@code bufferChunks} is the bound between the provider thread and the writer;
     * {@code overrunWait} is how long a full buffer is tolerated before the stream ends as an overrun;
     * {@code maxDuration} caps one stream and must stay under the call deadline and the reservation TTL;
     * {@code heartbeat} is the idle interval at which a comment is written, which is also how a client that
     * vanished during a quiet stretch is noticed; {@code maxOutputChars} caps the text held for settlement.
     */
    public record Streaming(@Min(1) @Max(1024) int bufferChunks, @NotNull Duration overrunWait,
                            @NotNull Duration maxDuration, @NotNull Duration heartbeat,
                            @Min(1000) int maxOutputChars) {
    }

    public record Idempotency(@NotNull Duration claimTtl) {
    }

    public record Ledger(@Min(1) int partitionMonthsAhead) {
    }

    /** Model keys in the operator's order of preference (ADR-6: consumers never choose). */
    public record Routing(@NotEmpty List<@NotBlank String> models) {
    }

    /** {@code maxAttempts} includes the first call; only NOT_SENT and RETRYABLE_FAILURE are ever repeated. */
    /** {@code callDeadline}: the timeout budget for one logical call, across retries and failover. */
    public record Provider(@Min(1) @Max(5) int maxAttempts, @NotNull Duration retryBackoff,
                           @NotNull Duration callDeadline) {
    }

    /**
     * The default limit applies to any tenant without its own {@code budget_limit} row: governed by
     * default, never unlimited by omission.
     */
    public record Budget(Long defaultTokenLimit,
                         BigDecimal defaultCostCeilingUsd,
                         @Min(60) int windowSeconds,
                         @NotNull Enforcement defaultEnforcement,
                         @NotNull Duration reservationTtl,
                         @NotNull Duration projectionGrace,
                         @NotNull Duration unknownPolicyWindow,
                         @NotNull Duration staleClaimAfter,
                         @NotNull Duration reconcileInterval) {
    }

    /**
     * Two endpoints, which may be the same Redis: the budget projection fails closed, the cache fails
     * open (ADR-3). Pointing them at separate instances keeps a cache problem from looking like a
     * governance outage.
     */
    public record Redis(@NotBlank String budgetUrl, @NotBlank String cacheUrl, @NotNull Duration commandTimeout) {
    }

    /** {@code encryptionKey}: base64, 32 bytes, from the environment. Blank means an ephemeral key. */
    public record Cache(String encryptionKey,
                        @NotNull Duration l1Ttl,
                        @Min(1) long l1MaxEntries,
                        @NotNull Duration l2Ttl,
                        @Valid @NotNull Semantic semantic) {

        @Override
        public String toString() {
            return "Cache[l1Ttl=" + l1Ttl + ", l2Ttl=" + l2Ttl + ", encryptionKey=<redacted>]";
        }
    }

    public record Semantic(Map<String, List<TaskClass>> optIns,
                           @NotNull BigDecimal defaultThreshold,
                           Map<String, BigDecimal> thresholds,
                           @NotNull Duration ttl,
                           @Min(1) @Max(1000) int efSearch) {
    }

    /**
     * Breaker and bulkhead per provider-model; the tenant cap per replica. {@code bulkheadMaxWait} is
     * the explicit queue limit: how long a call may wait for a slot before it is refused.
     */
    public record Resilience(@Min(1) @Max(100) int breakerFailureRatePercent,
                             @Min(2) int breakerWindowCalls,
                             @Min(1) int breakerMinimumCalls,
                             @NotNull Duration breakerOpenDuration,
                             @Min(1) int bulkheadMaxConcurrent,
                             @NotNull Duration bulkheadMaxWait,
                             @Min(1) int tenantMaxConcurrent) {
    }

    /**
     * Injection risk thresholds: a score at or above {@code annotateAt} is let through and flagged, at or
     * above {@code blockAt} is refused. A tenant in {@code tenants} overrides both.
     */
    public record Risk(@NotNull BigDecimal annotateAt, @NotNull BigDecimal blockAt,
                       Map<String, Thresholds> tenants) {

        public record Thresholds(@NotNull BigDecimal annotateAt, @NotNull BigDecimal blockAt) {
        }
    }

    /**
     * Data-sensitivity routing (13.2, ADR-20). {@code defaultMinimum} is the lowest level any request gets;
     * {@code tenants} raises it for a tenant. A minimum only ever raises what the detectors found. Omitted means
     * PUBLIC for everyone, so a request is RESTRICTED only if a detector says so.
     */
    public record Sensitivity(DataSensitivity defaultMinimum, Map<String, DataSensitivity> tenants) {
    }

    /**
     * Requests per second and burst, per tenant, independent of the budget. {@code mode} {@code LOCAL} (the default)
     * keeps the bucket per replica; {@code SHARED} keeps it in the cache Redis so replicas share it, falling back to
     * the local bucket when Redis does not answer (13.5, ADR-21).
     */
    public record RateLimit(@DecimalMin("0.01") double requestsPerSecond, @Min(1) int burst,
                            Map<String, Limit> tenants, Mode mode) {

        public enum Mode { LOCAL, SHARED }

        public record Limit(@DecimalMin("0.01") double requestsPerSecond, @Min(1) int burst) {
        }
    }

    /** {@code maxRequestBytes}: the largest request body accepted, checked before the body is parsed. */
    public record Limits(@Min(1024) int maxRequestBytes) {
    }

    /**
     * Where outbound traffic may go. {@code allowLoopbackHttp} exists for local runs and tests against a
     * fake provider and must stay false anywhere that bills.
     */
    public record Egress(@NotEmpty List<@NotBlank String> allowedHosts, boolean allowLoopbackHttp) {
    }

    /**
     * Debug capture of prompt text. Off by default. Enabling it without every control stops the process
     * from starting (CaptureGuard).
     */
    public record DebugCapture(boolean enabled, List<String> approvedProfiles, boolean syntheticDataOnly,
                               String encryptionKey, Duration retention, boolean accessAudit) {

        @Override
        public String toString() {
            return "DebugCapture[enabled=" + enabled + ", encryptionKey=<redacted>]";
        }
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
     * Bedrock (Phase 11.1, profile {@code bedrock}). No key: credentials come from the AWS default chain.
     * {@code endpoint} is empty in a deployment and set to a local fake in tests.
     */
    public record Bedrock(@NotBlank String region, String endpoint, @NotNull Duration connectTimeout,
                          @NotNull Duration readTimeout) {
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
