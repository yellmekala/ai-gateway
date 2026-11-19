// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.telemetry;

import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.ledger.LedgerEntry;
import com.explore.aigateway.core.provider.ModelProvider;
import com.explore.aigateway.core.provider.ProviderId;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;

import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Spans for one governed invocation (Phase 10.2), through the Micrometer Tracing API, bridged to OpenTelemetry.
 * <p>
 * The shape: the HTTP server span, then {@code gateway.invocation}, with children for the exact-cache lookup, the
 * budget reservation, every provider attempt ({@code chat <model>}, a client span with {@code gen_ai.*} attributes,
 * see {@link TracedModelProvider}) and the ledger write. A retry or a failover is a second attempt span beside the
 * first; an unknown outcome has none after it, which is ADR-12 visible in a trace.
 * <p>
 * <strong>Attributes are identifiers, enums and numbers. Nothing else.</strong> No prompt or response text, no
 * message, no tenant, no subject, no client-supplied key, no prompt id: a span is joined to the ledger through the
 * gateway's own {@code gateway.correlation_id} and {@code gateway.invocation_id}, which identify a call without
 * saying whose it is. That is what "redacted correlation ids" means here. The allowed keys are
 * {@link #ALLOWED_ATTRIBUTES}; {@code TracePrivacyIT} fails on any other, and on any payload fragment. Content
 * capture does not exist: there is no code path that puts a message on a span, so there is nothing to switch on.
 * <p>
 * A failure is recorded with {@link SpanFailure}, a stackless exception whose message is the status or the API's
 * error code, so the exception event a tracer writes can never carry a provider's message or a request's text.
 */
public final class InvocationTracing {

    public static final InvocationTracing NOOP = new InvocationTracing(Tracer.NOOP);

    /** Every attribute key the gateway's own spans may carry. */
    public static final Set<String> ALLOWED_ATTRIBUTES = Set.of(
            "gen_ai.operation.name", "gen_ai.provider.name", "gen_ai.request.model", "gen_ai.request.temperature",
            "gen_ai.request.max_tokens", "gen_ai.response.finish_reasons", "gen_ai.usage.input_tokens",
            "gen_ai.usage.output_tokens", "error.type",
            "gateway.task_class", "gateway.streaming", "gateway.correlation_id", "gateway.invocation_id",
            "gateway.status", "gateway.execution_certainty", "gateway.model_key", "gateway.fallback",
            "gateway.cache_tier", "gateway.usage_source", "gateway.cache.result");

    /** Outcomes that are failures of the system, not decisions of a policy: the span is marked as an error. */
    static final Set<InvocationStatus> FAILED = EnumSet.of(InvocationStatus.NOT_SENT,
            InvocationStatus.RETRYABLE_FAILURE, InvocationStatus.PROVIDER_CONTRACT_FAILURE,
            InvocationStatus.UNKNOWN_OUTCOME, InvocationStatus.PARTIAL_STREAM, InvocationStatus.GOVERNANCE_UNAVAILABLE);

    private final Tracer tracer;

    public InvocationTracing(Tracer tracer) {
        this.tracer = tracer;
    }

    /** Starts {@code gateway.invocation} as a child of the current span (the HTTP request's), not yet in scope. */
    public Invocation start(TaskClass taskClass, boolean streaming) {
        Span span = tracer.nextSpan().name("gateway.invocation")
                .tag("gen_ai.operation.name", "chat")
                .tag("gateway.task_class", taskClass.name())
                .tag("gateway.streaming", String.valueOf(streaming))
                .start();
        return new Invocation(span);
    }

    /** A child span around one step of the invocation. A step that throws is marked failed with its type only. */
    public <T> T step(String name, Supplier<T> body) {
        Span span = tracer.nextSpan().name(name).start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            return body.get();
        } catch (RuntimeException e) {
            span.tag("error.type", errorType(e));
            span.error(new SpanFailure(errorType(e)));
            throw e;
        } finally {
            span.end();
        }
    }

    /** Tags the current span, if any. Used inside a {@link #step} for a bounded result such as a cache hit. */
    public void tagCurrent(String key, String value) {
        Span current = tracer.currentSpan();
        if (current != null) {
            current.tag(key, value);
        }
    }

    /** The provider wrapped so that each attempt is its own client span. */
    public ModelProvider traced(ModelProvider provider) {
        return tracer == Tracer.NOOP ? provider : new TracedModelProvider(provider, tracer);
    }

    Tracer tracer() {
        return tracer;
    }

    static String providerName(ProviderId id) {
        return switch (id) {
            case OPENAI -> "openai";
            case BEDROCK -> "aws.bedrock";
            case STUB -> "stub";
        };
    }

    static String errorType(Throwable e) {
        if (e instanceof GatewayException g) {
            return g.code();
        }
        return e.getClass().getSimpleName();
    }

    /** The open {@code gateway.invocation} span. Ended exactly once, from whichever path finishes the call. */
    public final class Invocation {

        private final Span span;
        private final AtomicBoolean ended = new AtomicBoolean();

        private Invocation(Span span) {
            this.span = span;
        }

        /** Puts the span in scope on this thread until the returned scope is closed. */
        public Tracer.SpanInScope open() {
            return tracer.withSpan(span);
        }

        public void correlationId(UUID correlationId) {
            span.tag("gateway.correlation_id", correlationId.toString());
        }

        /** What the ledger row says, which is what the span says. Called once the row is written. */
        public void row(LedgerEntry row) {
            span.tag("gateway.invocation_id", row.id().toString());
            span.tag("gateway.status", row.status().name());
            span.tag("gateway.execution_certainty", row.executionCertainty().name());
            span.tag("gateway.fallback", String.valueOf(row.fallback()));
            span.tag("gateway.usage_source", row.usageSource().name());
            if (row.modelKey() != null) {
                span.tag("gateway.model_key", row.modelKey());
            }
            if (row.provider() != null) {
                for (ProviderId id : ProviderId.values()) {
                    if (id.name().equals(row.provider())) {
                        span.tag("gen_ai.provider.name", providerName(id));
                    }
                }
            }
            if (row.cacheTier() != null) {
                span.tag("gateway.cache_tier", row.cacheTier());
            }
            if (row.inputTokens() != null) {
                span.tag("gen_ai.usage.input_tokens", row.inputTokens().longValue());
            }
            if (row.outputTokens() != null) {
                span.tag("gen_ai.usage.output_tokens", row.outputTokens().longValue());
            }
            if (FAILED.contains(row.status())) {
                span.tag("error.type", row.status().name());
                span.error(new SpanFailure(row.status().name()));
            }
        }

        /**
         * Plan 13.1: an event named {@code first_token} at the moment the first content chunk arrived. No attributes:
         * the event's own timestamp is the timing.
         */
        public void firstToken(long epochMillis) {
            span.event("first_token", epochMillis, java.util.concurrent.TimeUnit.MILLISECONDS);
        }

        /** The call ended with an exception: a refusal before any row, or after one. Server errors mark the span. */
        public void failed(RuntimeException e) {
            boolean serverError = !(e instanceof GatewayException g) || g.status().is5xxServerError();
            if (serverError) {
                span.tag("error.type", errorType(e));
                span.error(new SpanFailure(errorType(e)));
            }
        }

        public void end() {
            if (ended.compareAndSet(false, true)) {
                span.end();
            }
        }
    }

    /**
     * What a span records as its exception: the status or code as the message, no stack. A real exception's message
     * can carry a provider's error body or a fragment of a request; this one cannot.
     */
    static final class SpanFailure extends RuntimeException {

        SpanFailure(String code) {
            super(code, null, false, false);
        }
    }
}
