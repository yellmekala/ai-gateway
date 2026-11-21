// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.support;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The spans the gateway really produced, kept in memory for tests: a span processor that Spring Boot's tracing
 * auto-configuration adds to the tracer provider. It keeps the most recent {@value #CAPACITY} finished spans, so a long
 * test run cannot grow it without bound. The integration tests run at sampling 1.0 ({@code application-it.yml}), so
 * every span is here the moment it ends: there is no batching to wait for.
 */
public final class RecordedSpans implements SpanProcessor {

    private static final int CAPACITY = 20_000;

    private final Deque<SpanData> spans = new ArrayDeque<>();

    @Override
    public void onStart(Context parentContext, ReadWriteSpan span) {
        // nothing to do at start
    }

    @Override
    public boolean isStartRequired() {
        return false;
    }

    @Override
    public synchronized void onEnd(ReadableSpan span) {
        if (spans.size() >= CAPACITY) {
            spans.removeFirst();
        }
        spans.addLast(span.toSpanData());
    }

    @Override
    public boolean isEndRequired() {
        return true;
    }

    public synchronized List<SpanData> all() {
        return new ArrayList<>(spans);
    }

    /** Every span of the trace that holds the invocation span for this correlation id, the invocation span first. */
    public List<SpanData> traceOfCorrelationId(String correlationId) {
        List<SpanData> snapshot = all();
        SpanData root = snapshot.stream()
                .filter(s -> s.getName().equals("gateway.invocation")
                        && correlationId.equals(s.getAttributes().get(AttributeKey.stringKey("gateway.correlation_id"))))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no gateway.invocation span for correlation id " + correlationId));
        List<SpanData> trace = snapshot.stream().filter(s -> s.getTraceId().equals(root.getTraceId()))
                .collect(Collectors.toCollection(ArrayList::new));
        trace.remove(root);
        trace.add(0, root);
        return trace;
    }

    /** Every attribute of a span as strings, for searching. */
    public static Map<String, String> attributes(SpanData span) {
        return span.getAttributes().asMap().entrySet().stream()
                .collect(Collectors.toMap(e -> e.getKey().getKey(), e -> String.valueOf(e.getValue())));
    }

    /** A span's full text for a leak search: name, attributes, event names and attributes, status description. */
    public static String text(SpanData span) {
        StringBuilder sb = new StringBuilder(span.getName()).append(' ').append(attributes(span))
                .append(' ').append(span.getStatus().getDescription());
        span.getEvents().forEach(e -> sb.append(' ').append(e.getName()).append(' ').append(e.getAttributes()));
        span.getLinks().forEach(l -> sb.append(' ').append(l.getAttributes()));
        span.getResource().getAttributes().forEach((k, v) -> sb.append(' ').append(k.getKey()).append('=').append(v));
        return sb.toString();
    }

    @TestConfiguration(proxyBeanMethods = false)
    public static class Config {

        @Bean
        RecordedSpans recordedSpans() {
            return new RecordedSpans();
        }
    }
}
