// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.streaming;

import com.explore.aigateway.api.support.RecordedSpans;
import com.explore.aigateway.api.support.SseClient;
import com.explore.aigateway.api.support.SseClient.Event;
import com.explore.aigateway.api.telemetry.InvocationMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.opentelemetry.sdk.trace.data.EventData;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 13.1: time to first token and stream duration, recorded once from the terminal that writes the ledger row.
 * <p>
 * The stub waits {@code chunkdelay} before every chunk, so the first content chunk cannot arrive sooner than that
 * after the provider was asked. The meters are shared by the whole test context, so each case reads its own change
 * (the delta of one series), never an absolute count.
 */
@DisplayName("Stream timing: first token and duration (plan 13.1)")
class StreamTimingIT extends AbstractStreamingIT {

    private static final long DELAY_MS = 400;

    @Autowired
    MeterRegistry meters;

    private long count(String name, String outcome) {
        Timer timer = meters.find(name).tags("model", "stub-echo", "outcome", outcome).timer();
        return timer == null ? 0 : timer.count();
    }

    private double max(String name, String outcome) {
        Timer timer = meters.find(name).tags("model", "stub-echo", "outcome", outcome).timer();
        return timer == null ? 0 : timer.max(TimeUnit.MILLISECONDS);
    }

    private Integer firstTokenMs(String tenant) {
        return evidenceJdbc.queryForObject("SELECT first_token_ms FROM invocation_ledger WHERE tenant_id = ?",
                Integer.class, tenant);
    }

    @Test
    @DisplayName("a completed stream: one first-token sample at least the delay, one duration sample, the row carries it")
    void completedStreamIsTimedOnce() {
        long firstBefore = count(InvocationMetrics.STREAM_FIRST_TOKEN, "OK");
        long durationBefore = count(InvocationMetrics.STREAM_DURATION, "OK");
        String tenant = freshTenant();
        String correlationId;
        try (SseClient client = stream(tenant, key(), "[[stub:chunks=2]] [[stub:chunkdelay=" + DELAY_MS + "]] go")) {
            List<Event> events = client.readAll();
            assertEquals("completed", events.get(events.size() - 1).name());
            correlationId = json(events.get(0).data()).get("correlationId").asText();
        }
        assertEquals(1, awaitLedger(tenant, 1).size());

        Integer firstToken = firstTokenMs(tenant);
        assertNotNull(firstToken, "a stream that produced a token records when");
        assertTrue(firstToken >= DELAY_MS, "first token " + firstToken + " ms is not before the stub's delay");

        assertEquals(firstBefore + 1, count(InvocationMetrics.STREAM_FIRST_TOKEN, "OK"), "exactly one first-token sample");
        assertEquals(durationBefore + 1, count(InvocationMetrics.STREAM_DURATION, "OK"), "exactly one duration sample");
        assertTrue(max(InvocationMetrics.STREAM_FIRST_TOKEN, "OK") >= DELAY_MS);
        assertTrue(max(InvocationMetrics.STREAM_DURATION, "OK") >= 2 * DELAY_MS, "two chunks, each after the delay");

        // The span event: named first_token, nothing on it but its time.
        SpanData invocation = spans.traceOfCorrelationId(correlationId).stream()
                .filter(s -> s.getName().equals("gateway.invocation")).findFirst().orElseThrow();
        List<EventData> firstTokenEvents = invocation.getEvents().stream()
                .filter(e -> e.getName().equals("first_token")).toList();
        assertEquals(1, firstTokenEvents.size());
        assertTrue(firstTokenEvents.get(0).getAttributes().isEmpty(), "the event carries no attributes");
        assertTrue(RecordedSpans.attributes(invocation).keySet().stream().noneMatch(k -> k.contains("first_token")));
    }

    @Test
    @DisplayName("a disconnect before the first token: no first-token sample, one duration sample, one ledger row")
    void disconnectBeforeFirstTokenRecordsDurationOnly() {
        long firstBefore = count(InvocationMetrics.STREAM_FIRST_TOKEN, "UNKNOWN_OUTCOME");
        long durationBefore = count(InvocationMetrics.STREAM_DURATION, "UNKNOWN_OUTCOME");
        String tenant = freshTenant();
        SseClient client = stream(tenant, key(), "[[stub:chunks=3]] [[stub:chunkdelay=1500]] go");
        assertEquals("routed", client.next().name());
        client.close(); // gone before the provider has produced anything

        List<Map<String, Object>> rows = awaitLedger(tenant, 1);
        assertEquals(1, rows.size());
        assertEquals("UNKNOWN_OUTCOME", rows.get(0).get("status"));
        assertNull(firstTokenMs(tenant), "no token, no first-token time");

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (count(InvocationMetrics.STREAM_DURATION, "UNKNOWN_OUTCOME") == durationBefore
                && System.nanoTime() < deadline) {
            sleep(20);
        }
        assertEquals(durationBefore + 1, count(InvocationMetrics.STREAM_DURATION, "UNKNOWN_OUTCOME"));
        assertEquals(firstBefore, count(InvocationMetrics.STREAM_FIRST_TOKEN, "UNKNOWN_OUTCOME"),
                "no first-token sample for a stream that produced none");
    }

    @Test
    @DisplayName("a non-streamed call has no first-token time and records no stream meter")
    void plainCallIsNotAStream() {
        long before = meters.find(InvocationMetrics.STREAM_DURATION).timers().stream().mapToLong(Timer::count).sum();
        String tenant = freshTenant();
        assertEquals(200, chat(com.explore.aigateway.api.support.TestTokens.consumer(tenant), key(),
                chatBody("hello")).status());
        awaitLedger(tenant, 1);
        assertNull(firstTokenMs(tenant));
        assertEquals(before,
                meters.find(InvocationMetrics.STREAM_DURATION).timers().stream().mapToLong(Timer::count).sum());
    }
}
