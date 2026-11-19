// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.provider;

import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;

import java.time.Duration;
import java.util.Objects;

/**
 * Calls a provider and decides, per failure, whether another attempt is allowed.
 * <p>
 * This is where retry lives, and why it is not an annotation: the decision needs the
 * {@link FailureClassification}, and only the adapter can produce that. A {@code @Retry} on the call
 * would see an exception type and retry a post-send timeout like any other, which is the double
 * charge ADR-12 forbids. Here an attempt is repeated only when {@link FailureClassification#retryPermitted()}
 * says so; everything else, above all {@code UNKNOWN_OUTCOME}, returns after one attempt.
 * <p>
 * No database transaction is open while this runs, and none may be: a slow provider would otherwise
 * hold a pooled connection for the whole call.
 */
public final class ProviderExecutor {

    /**
     * {@code maxAttempts} counts the first call; 1 means never retry. {@code callDeadline}, when set,
     * is the timeout budget for the whole logical call: no new attempt starts if its backoff would end
     * past it. Each attempt is bounded separately by the adapter's own connect and read timeouts.
     */
    public record RetryPolicy(int maxAttempts, Duration backoff, Duration callDeadline) {

        public RetryPolicy(int maxAttempts, Duration backoff) {
            this(maxAttempts, backoff, null);
        }

        public RetryPolicy {
            if (maxAttempts < 1 || maxAttempts > 5) {
                throw new IllegalArgumentException("maxAttempts must be between 1 and 5");
            }
            Objects.requireNonNull(backoff, "backoff");
            if (backoff.isNegative()) {
                throw new IllegalArgumentException("backoff cannot be negative");
            }
        }
    }

    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;

        Sleeper THREAD = duration -> Thread.sleep(duration.toMillis());
    }

    public sealed interface Outcome {
        int attempts();

        /** Duration of the last attempt, the one whose result is recorded. */
        int lastAttemptMs();

        record Succeeded(CompletionResult result, int attempts, int lastAttemptMs) implements Outcome {
        }

        record Failed(FailureClassification classification, int attempts, int lastAttemptMs) implements Outcome {
        }
    }

    private final RetryPolicy policy;
    private final Sleeper sleeper;

    public ProviderExecutor(RetryPolicy policy, Sleeper sleeper) {
        this.policy = Objects.requireNonNull(policy, "policy");
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
    }

    public Outcome execute(ModelProvider provider, NormalizedCompletionRequest request) {
        long callStart = System.nanoTime();
        int attempt = 0;
        while (true) {
            attempt++;
            long start = System.nanoTime();
            FailureClassification classification;
            try {
                CompletionResult result = provider.complete(request);
                return new Outcome.Succeeded(result, attempt, millisSince(start));
            } catch (RuntimeException failure) {
                // The send was attempted, so the starting point is UNKNOWN. Only the adapter may narrow it.
                classification = provider.classify(failure, ExecutionCertainty.UNKNOWN);
            }
            int elapsed = millisSince(start);
            if (!classification.retryPermitted() || attempt >= policy.maxAttempts()) {
                return new Outcome.Failed(classification, attempt, elapsed);
            }
            Duration backoff = policy.backoff().multipliedBy(attempt);
            if (policy.callDeadline() != null
                    && Duration.ofNanos(System.nanoTime() - callStart).plus(backoff).compareTo(policy.callDeadline()) >= 0) {
                return new Outcome.Failed(classification, attempt, elapsed);
            }
            try {
                sleeper.sleep(backoff);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new Outcome.Failed(classification, attempt, elapsed);
            }
        }
    }

    private static int millisSince(long startNanos) {
        long ms = (System.nanoTime() - startNanos) / 1_000_000;
        return (int) Math.max(0, Math.min(ms, Integer.MAX_VALUE));
    }
}
