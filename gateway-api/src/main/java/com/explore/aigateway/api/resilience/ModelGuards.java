// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.resilience;

import com.explore.aigateway.api.config.GatewayProperties;
import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.provider.Capability;
import com.explore.aigateway.core.provider.FailureClassification;
import com.explore.aigateway.core.provider.ModelProvider;
import com.explore.aigateway.core.provider.ProviderId;
import com.explore.aigateway.core.provider.StreamListener;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * A circuit breaker and a bulkhead per provider-model, not per provider: one degrading model must
 * not open the circuit for a healthy sibling on the same provider.
 * <p>
 * Both are used through their programmatic API, so the accounting follows the
 * {@link FailureClassification}, not the exception type:
 * <ul>
 *   <li>NOT_SENT, RETRYABLE_FAILURE and UNKNOWN_OUTCOME count against the breaker: the model is not
 *       answering properly.</li>
 *   <li>A contract failure does not: the model answered, the answer was bad. That is a different
 *       problem and opening the circuit would not fix it.</li>
 *   <li>An open breaker or a full bulkhead is classified NOT_SENT: provably nothing left the gateway,
 *       so retry and failover are safe.</li>
 * </ul>
 * Ordering: the bulkhead permit is taken first and held only for the call itself; retry backoff
 * happens outside both (in the executor), so no slot is held while sleeping.
 */
public final class ModelGuards {

    /** Raised instead of calling the provider. Always classified NOT_SENT. */
    public static final class Refused extends RuntimeException {
        private final String code;

        Refused(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    public static final String CIRCUIT_OPEN = "CIRCUIT_OPEN";
    public static final String OVERLOADED = "OVERLOADED";

    private final CircuitBreakerRegistry breakers;
    private final BulkheadRegistry bulkheads;

    public ModelGuards(GatewayProperties.Resilience config) {
        this.breakers = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(config.breakerWindowCalls())
                .minimumNumberOfCalls(config.breakerMinimumCalls())
                .failureRateThreshold(config.breakerFailureRatePercent())
                .waitDurationInOpenState(config.breakerOpenDuration())
                .permittedNumberOfCallsInHalfOpenState(2)
                .automaticTransitionFromOpenToHalfOpenEnabled(false)
                .build());
        this.bulkheads = BulkheadRegistry.of(BulkheadConfig.custom()
                .maxConcurrentCalls(config.bulkheadMaxConcurrent())
                .maxWaitDuration(config.bulkheadMaxWait())
                .build());
    }

    public ModelProvider guard(ModelProvider provider, String modelKey) {
        return new Guarded(provider, breakers.circuitBreaker(modelKey), bulkheads.bulkhead(modelKey));
    }

    public CircuitBreaker.State state(String modelKey) {
        return breakers.circuitBreaker(modelKey).getState();
    }

    /**
     * Whether calls to this model are being let through right now. An OPEN circuit refuses by itself;
     * FORCED_OPEN is an operator holding it shut. Both mean "not accepting", and readiness counts
     * neither. HALF_OPEN is accepting: it is letting trial calls through.
     */
    public boolean accepting(String modelKey) {
        CircuitBreaker.State state = state(modelKey);
        return state != CircuitBreaker.State.OPEN && state != CircuitBreaker.State.FORCED_OPEN;
    }

    /**
     * Breaker and bulkhead state as metrics (Phase 10), tagged by name, which is the model key: bounded by the
     * catalogue. Breakers created later, on a model's first call, are bound when they are created.
     */
    public void bindTo(io.micrometer.core.instrument.MeterRegistry meters) {
        io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(breakers)
                .bindTo(meters);
        io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics.ofBulkheadRegistry(bulkheads).bindTo(meters);
    }

    /** Test and operations hook: force a model's circuit open or closed. */
    public CircuitBreaker breaker(String modelKey) {
        return breakers.circuitBreaker(modelKey);
    }

    private static final class Guarded implements ModelProvider {
        private final ModelProvider delegate;
        private final CircuitBreaker breaker;
        private final Bulkhead bulkhead;

        Guarded(ModelProvider delegate, CircuitBreaker breaker, Bulkhead bulkhead) {
            this.delegate = delegate;
            this.breaker = breaker;
            this.bulkhead = bulkhead;
        }

        @Override
        public ProviderId id() {
            return delegate.id();
        }

        @Override
        public Set<Capability> capabilities(String modelKey) {
            return delegate.capabilities(modelKey);
        }

        @Override
        public CompletionResult complete(NormalizedCompletionRequest request) {
            try {
                bulkhead.acquirePermission();
            } catch (BulkheadFullException e) {
                throw new Refused(OVERLOADED, "model " + request.modelKey() + " is at its concurrency limit");
            }
            try {
                try {
                    breaker.acquirePermission();
                } catch (CallNotPermittedException e) {
                    throw new Refused(CIRCUIT_OPEN, "circuit open for " + request.modelKey());
                }
                long start = System.nanoTime();
                try {
                    CompletionResult result = delegate.complete(request);
                    breaker.onSuccess(System.nanoTime() - start, TimeUnit.NANOSECONDS);
                    return result;
                } catch (RuntimeException failure) {
                    FailureClassification c = delegate.classify(failure, ExecutionCertainty.UNKNOWN);
                    if (c.status() == InvocationStatus.PROVIDER_CONTRACT_FAILURE) {
                        breaker.onSuccess(System.nanoTime() - start, TimeUnit.NANOSECONDS);
                    } else {
                        breaker.onError(System.nanoTime() - start, TimeUnit.NANOSECONDS, failure);
                    }
                    throw failure;
                }
            } finally {
                bulkhead.onComplete();
            }
        }

        @Override
        public void stream(NormalizedCompletionRequest request, StreamListener listener) {
            // The same two guards as a plain call, held for the whole stream. A refusal arrives through the
            // listener as NOT_SENT, exactly as complete() would have thrown it.
            try {
                bulkhead.acquirePermission();
            } catch (BulkheadFullException e) {
                listener.onError(new Refused(OVERLOADED, "model " + request.modelKey() + " is at its concurrency limit"));
                return;
            }
            try {
                try {
                    breaker.acquirePermission();
                } catch (CallNotPermittedException e) {
                    listener.onError(new Refused(CIRCUIT_OPEN, "circuit open for " + request.modelKey()));
                    return;
                }
                long start = System.nanoTime();
                java.util.concurrent.atomic.AtomicBoolean recorded = new java.util.concurrent.atomic.AtomicBoolean();
                delegate.stream(request, new StreamListener() {
                    @Override
                    public void onOpen(Runnable cancel) {
                        listener.onOpen(cancel);
                    }

                    @Override
                    public void onChunk(String text) {
                        listener.onChunk(text);
                    }

                    @Override
                    public void onUsage(com.explore.aigateway.core.invocation.UsageReport usage) {
                        listener.onUsage(usage);
                    }

                    @Override
                    public void onComplete(CompletionResult result) {
                        if (recorded.compareAndSet(false, true)) {
                            breaker.onSuccess(System.nanoTime() - start, TimeUnit.NANOSECONDS);
                        }
                        listener.onComplete(result);
                    }

                    @Override
                    public void onError(Throwable error) {
                        if (recorded.compareAndSet(false, true)) {
                            FailureClassification c = delegate.classify(error, ExecutionCertainty.UNKNOWN);
                            if (c.status() == InvocationStatus.PROVIDER_CONTRACT_FAILURE) {
                                breaker.onSuccess(System.nanoTime() - start, TimeUnit.NANOSECONDS);
                            } else {
                                breaker.onError(System.nanoTime() - start, TimeUnit.NANOSECONDS, error);
                            }
                        }
                        listener.onError(error);
                    }

                    @Override
                    public boolean cancelled() {
                        return listener.cancelled();
                    }
                });
                if (recorded.compareAndSet(false, true)) {
                    // Cancelled by the client: the model neither succeeded nor failed, so the breaker is not told.
                    breaker.releasePermission();
                }
            } finally {
                bulkhead.onComplete();
            }
        }

        @Override
        public FailureClassification classify(Throwable failure, ExecutionCertainty certainty) {
            if (failure instanceof Refused refused) {
                return FailureClassification.notSent(refused.code());
            }
            return delegate.classify(failure, certainty);
        }
    }
}
