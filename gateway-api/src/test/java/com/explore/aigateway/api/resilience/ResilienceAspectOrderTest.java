// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.resilience;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Phase 0 checklist item 7: the Resilience4j aspect order is what this design
 * assumes, asserted by a test rather than taken from documentation.
 *
 * <p>The documented nesting is
 * {@code Retry ( CircuitBreaker ( RateLimiter ( TimeLimiter ( Bulkhead ) ) ) )}.
 * Getting it wrong produces two failures that look like flakiness rather than
 * misconfiguration:
 *
 * <ul>
 *   <li>retries <em>inside</em> the breaker window, so one logical call
 *       contributes a single sample instead of several and the breaker never
 *       opens when it should;</li>
 *   <li>bulkhead slots held during retry backoff, so concurrency capacity is
 *       consumed by threads that are sleeping.</li>
 * </ul>
 *
 * <p><strong>Measured, not assumed.</strong> This does not assert the
 * aspect-order integer constants — those are version-specific and asserting
 * them would make the test a mirror of the library rather than a check on it.
 * Instead it observes behaviour: if Retry wraps CircuitBreaker, three retry
 * attempts must register as three separate calls in the breaker's metrics.
 *
 * <p>Separately, and importantly: ADR-12 requires retry to be
 * <strong>classification-driven, not annotation-driven</strong>. A declarative
 * {@code @Retry} selects on exception type and cannot distinguish a pre-send
 * connection failure from a post-send timeout — the exact distinction that
 * decides whether re-issuing charges the tenant twice. Production retry lives
 * in the executor, driven by FailureClassification. The annotation appears here
 * only to establish aspect ordering.
 */
@SpringBootTest(
        classes = ResilienceAspectOrderTest.SpikeConfiguration.class,
        properties = {
                "resilience4j.retry.instances.spike.max-attempts=3",
                "resilience4j.retry.instances.spike.wait-duration=10ms",
                // Minimum calls deliberately above the attempt count: the
                // breaker must stay CLOSED for the whole test, or it would trip
                // mid-run and truncate the count being asserted.
                "resilience4j.circuitbreaker.instances.spike.sliding-window-size=20",
                "resilience4j.circuitbreaker.instances.spike.minimum-number-of-calls=20",
                "resilience4j.circuitbreaker.instances.spike.failure-rate-threshold=100",
                "resilience4j.circuitbreaker.instances.spike.register-health-indicator=false",
                // From Phase 1, JPA and Flyway arrive transitively through
                // gateway-adapters. This spike measures aspect order and touches
                // no database, so it opts out rather than starting a container.
                "spring.autoconfigure.exclude="
                        + "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration",
                // The main application.yml names health groups (db, providers)
                // that this deliberately tiny context does not have.
                "spring.main.web-application-type=none",
                "management.endpoint.health.validate-group-membership=false",
        })
@DisplayName("Resilience4j aspect order (item 7)")
class ResilienceAspectOrderTest {

    static final String INSTANCE = "spike";
    private static final int CONFIGURED_MAX_ATTEMPTS = 3;

    @Autowired
    private AlwaysFailingCall alwaysFailingCall;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @BeforeEach
    void resetState() {
        alwaysFailingCall.reset();
        circuitBreakerRegistry.circuitBreaker(INSTANCE).reset();
    }

    @Test
    @DisplayName("Retry wraps CircuitBreaker: every attempt is recorded by the breaker")
    void retryIsOutsideTheCircuitBreaker() {
        assertThrows(IllegalStateException.class, alwaysFailingCall::invoke,
                "the spike method always fails, so the final attempt should propagate");

        assertEquals(CONFIGURED_MAX_ATTEMPTS, alwaysFailingCall.attempts(),
                "the method body should have been entered once per retry attempt");

        CircuitBreaker breaker = circuitBreakerRegistry.circuitBreaker(INSTANCE);
        int recordedFailures = breaker.getMetrics().getNumberOfFailedCalls();

        assertEquals(CONFIGURED_MAX_ATTEMPTS, recordedFailures,
                "The breaker recorded " + recordedFailures + " failed calls for "
                        + CONFIGURED_MAX_ATTEMPTS + " retry attempts. Equality means Retry "
                        + "sits OUTSIDE CircuitBreaker and each attempt passes through the "
                        + "breaker independently. If the breaker recorded 1, the order is "
                        + "inverted: retries happen inside the breaker window, one logical "
                        + "call contributes a single sample, and the breaker will not open "
                        + "under a fault it should detect. That is a silent correctness "
                        + "problem, not a tuning issue.");
    }

    @Test
    @DisplayName("the breaker stays closed while recording, so the measurement is valid")
    void breakerRemainsClosedDuringMeasurement() {
        assertThrows(IllegalStateException.class, alwaysFailingCall::invoke);

        CircuitBreaker breaker = circuitBreakerRegistry.circuitBreaker(INSTANCE);

        assertEquals(CircuitBreaker.State.CLOSED, breaker.getState(),
                "minimum-number-of-calls is set above the attempt count precisely so the "
                        + "breaker cannot trip mid-test");
    }

    @Test
    @DisplayName("breaker instances are keyed per provider-model, not per provider")
    void breakerInstancesAreIndependent() {
        CircuitBreaker first = circuitBreakerRegistry.circuitBreaker("openai:gpt-4o");
        CircuitBreaker second = circuitBreakerRegistry.circuitBreaker("openai:gpt-4-turbo");

        assertNotSame(first, second,
                "One deprecated model degrading must not open the circuit for a healthy "
                        + "sibling on the same provider. Keying breakers per provider would "
                        + "turn a single bad model into a provider-wide outage.");
    }

    /**
     * Fails every time and counts how many times it was entered.
     *
     * <p>Public, and so is {@code invoke()}: a package-private method would be
     * silently un-advised by the CGLIB proxy. The annotation would be present,
     * the aspect would never fire, and the test would pass for the wrong
     * reason. Worth knowing as its own trap.
     */
    public static class AlwaysFailingCall {

        private final AtomicInteger attempts = new AtomicInteger();

        @io.github.resilience4j.retry.annotation.Retry(name = INSTANCE)
        @io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker(name = INSTANCE)
        public String invoke() {
            attempts.incrementAndGet();
            throw new IllegalStateException("spike failure");
        }

        public int attempts() {
            return attempts.get();
        }

        public void reset() {
            attempts.set(0);
        }
    }

    /**
     * Auto-configuration without component scanning. A
     * {@code @SpringBootApplication} here would scan the enclosing package and
     * pull in whatever lands there later, making this test's context depend on
     * unrelated future code.
     */
    @Configuration
    @EnableAutoConfiguration
    static class SpikeConfiguration {

        @Bean
        AlwaysFailingCall alwaysFailingCall() {
            return new AlwaysFailingCall();
        }
    }
}
