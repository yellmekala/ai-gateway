// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.telemetry;

import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.UsageReport;
import com.explore.aigateway.core.provider.Capability;
import com.explore.aigateway.core.provider.FailureClassification;
import com.explore.aigateway.core.provider.ModelProvider;
import com.explore.aigateway.core.provider.ProviderId;
import com.explore.aigateway.core.provider.StreamListener;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;

import java.util.Set;

/**
 * One client span per provider attempt, named {@code chat <provider model>} as the OpenTelemetry GenAI conventions
 * name it, with the request's model and generation settings and, when the attempt ends, the usage and finish reason or
 * the failure's classification as {@code error.type}. It wraps the guarded provider, so an attempt the breaker or the
 * bulkhead refused is a span too, classified {@code NOT_SENT}.
 * <p>
 * Never the messages, never the output: {@code gen_ai.input.messages} and {@code gen_ai.output.messages} are opt-in in
 * the conventions and are not written here, at all.
 */
final class TracedModelProvider implements ModelProvider {

    private final ModelProvider delegate;
    private final Tracer tracer;

    TracedModelProvider(ModelProvider delegate, Tracer tracer) {
        this.delegate = delegate;
        this.tracer = tracer;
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
        Span span = attempt(request);
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            CompletionResult result = delegate.complete(request);
            succeeded(span, result);
            return result;
        } catch (RuntimeException failure) {
            failed(span, failure);
            throw failure;
        } finally {
            span.end();
        }
    }

    @Override
    public void stream(NormalizedCompletionRequest request, StreamListener listener) {
        // The delegate blocks until the stream is over, so the span covers the whole stream.
        Span span = attempt(request);
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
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
                public void onUsage(UsageReport usage) {
                    usage(span, usage);
                    listener.onUsage(usage);
                }

                @Override
                public void onComplete(CompletionResult result) {
                    succeeded(span, result);
                    listener.onComplete(result);
                }

                @Override
                public void onError(Throwable error) {
                    failed(span, error);
                    listener.onError(error);
                }

                @Override
                public boolean cancelled() {
                    return listener.cancelled();
                }
            });
        } finally {
            span.end();
        }
    }

    @Override
    public FailureClassification classify(Throwable failure, ExecutionCertainty certainty) {
        return delegate.classify(failure, certainty);
    }

    private Span attempt(NormalizedCompletionRequest request) {
        Span span = tracer.spanBuilder()
                .name("chat " + request.providerModelId())
                .kind(Span.Kind.CLIENT)
                .start();
        span.tag("gen_ai.operation.name", "chat");
        span.tag("gen_ai.provider.name", InvocationTracing.providerName(delegate.id()));
        span.tag("gen_ai.request.model", request.providerModelId());
        span.tag("gateway.model_key", request.modelKey());
        GenerationSettings settings = request.settings();
        if (settings != null) {
            if (settings.temperature() != null) {
                span.tag("gen_ai.request.temperature", settings.temperature().doubleValue());
            }
            if (settings.maxOutputTokens() != null) {
                span.tag("gen_ai.request.max_tokens", settings.maxOutputTokens().longValue());
            }
        }
        return span;
    }

    private static void succeeded(Span span, CompletionResult result) {
        if (result.finishReason() != null) {
            span.tag("gen_ai.response.finish_reasons", result.finishReason().name().toLowerCase());
        }
        usage(span, result.usage());
    }

    private static void usage(Span span, UsageReport usage) {
        if (usage != null) {
            span.tag("gen_ai.usage.input_tokens", (long) usage.inputTokens());
            span.tag("gen_ai.usage.output_tokens", (long) usage.outputTokens());
        }
    }

    private void failed(Span span, Throwable failure) {
        // The classification, never the exception's message: a provider error body could quote the request.
        String type = delegate.classify(failure, ExecutionCertainty.UNKNOWN).status().name();
        span.tag("error.type", type);
        span.error(new InvocationTracing.SpanFailure(type));
    }
}
