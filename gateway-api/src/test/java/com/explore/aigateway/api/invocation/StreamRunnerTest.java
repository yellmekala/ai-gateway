// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.invocation;

import com.explore.aigateway.adapters.provider.stub.StubModelProvider;
import com.explore.aigateway.api.config.GatewayProperties;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.provider.StreamListener;
import com.explore.aigateway.core.stream.StreamEnd;
import com.explore.aigateway.core.stream.StreamSettlement;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static com.explore.aigateway.api.invocation.CancellationTest.request;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The runner end to end without a database: backpressure (plan 7.5), the maximum duration, the heartbeat, and
 * every way a provider can fail, each ending in exactly one terminal.
 */
@DisplayName("Stream runner: bounds, heartbeat and provider failure (plan 7.5)")
class StreamRunnerTest {

    private static GatewayProperties.Streaming config(int buffer, long overrunWaitMs, long maxDurationMs,
                                                      long heartbeatMs, int maxChars) {
        return new GatewayProperties.Streaming(buffer, Duration.ofMillis(overrunWaitMs),
                Duration.ofMillis(maxDurationMs), Duration.ofMillis(heartbeatMs), maxChars);
    }

    @Test
    @DisplayName("a stream that completes delivers every chunk in order and ends COMPLETED with the reported usage")
    void completes() {
        TestStreamSink sink = new TestStreamSink();
        StreamRunner.Result result = new StreamRunner(new StubModelProvider(), request("[[stub:chunks=20]] go"),
                config(8, 200, 20_000, 50, 100_000)).run(sink);

        assertEquals(StreamEnd.COMPLETED, result.terminal().end());
        assertEquals(20, sink.tokens.size());
        assertEquals("tok0 ", sink.tokens.get(0));
        assertEquals("tok19 ", sink.tokens.get(19));
        assertEquals(20, result.chunks());
        assertNotNull(result.usage());
        assertEquals(20, result.usage().outputTokens());
    }

    @Test
    @DisplayName("a client that cannot keep up ends the stream as an overrun; the provider is not left producing into the heap")
    void slowClientEndsTheStreamAsAnOverrun() throws Exception {
        AtomicInteger produced = new AtomicInteger();
        StubModelProvider counting = new StubModelProvider() {
            @Override
            public void stream(com.explore.aigateway.core.invocation.NormalizedCompletionRequest request,
                               StreamListener listener) {
                super.stream(request, new StreamListener() {
                    @Override
                    public void onChunk(String text) {
                        produced.incrementAndGet();
                        listener.onChunk(text);
                    }

                    @Override
                    public void onComplete(com.explore.aigateway.core.invocation.CompletionResult result) {
                        listener.onComplete(result);
                    }

                    @Override
                    public void onError(Throwable error) {
                        listener.onError(error);
                    }

                    @Override
                    public boolean cancelled() {
                        return listener.cancelled();
                    }
                });
            }
        };
        // The client takes 400 ms per token; the provider offers 100,000 with no delay; the buffer holds 4.
        StreamRunner.Result result = new StreamRunner(counting, request("[[stub:chunks=100000]] go"),
                config(4, 60, 20_000, 50, 10_000_000)).run(TestStreamSink.slow(400));

        assertEquals(StreamEnd.OVERRUN, result.terminal().end());
        int atReturn = produced.get();
        assertTrue(atReturn <= 4 + 4, "at most the buffer plus what was in flight was produced, got " + atReturn);
        Thread.sleep(200);
        assertEquals(atReturn, produced.get(), "and production stopped");
        StreamSettlement.Decision decision = StreamSettlement.decide(result.terminal(), result.chunks());
        assertEquals(InvocationStatus.PARTIAL_STREAM, decision.status());
    }

    @Test
    @DisplayName("output past the size cap ends the stream instead of growing the held text")
    void outputCapEndsTheStream() {
        StreamRunner.Result result = new StreamRunner(new StubModelProvider(), request("[[stub:chunks=100000]] go"),
                config(64, 200, 20_000, 50, 1_000)).run(new TestStreamSink());

        assertEquals(StreamEnd.OVERRUN, result.terminal().end());
        assertTrue(result.text().length() <= 1_000, "held " + result.text().length() + " chars");
    }

    @Test
    @DisplayName("a stream past its maximum duration is ended with DEADLINE and what was produced is kept")
    void deadlineEndsTheStream() {
        long start = System.nanoTime();
        StreamRunner.Result result = new StreamRunner(new StubModelProvider(),
                request("[[stub:chunks=1000]] [[stub:chunkdelay=40]] go"),
                config(8, 200, 400, 50, 100_000)).run(new TestStreamSink());

        assertEquals(StreamEnd.DEADLINE, result.terminal().end());
        assertTrue(result.chunks() > 0 && result.chunks() < 1000);
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 5);
    }

    @Test
    @DisplayName("a quiet provider gets keep-alive writes, which is how a vanished client is noticed")
    void heartbeatWritesWhileQuiet() {
        TestStreamSink sink = new TestStreamSink();
        StreamRunner.Result result = new StreamRunner(new StubModelProvider(),
                request("[[stub:chunks=2]] [[stub:chunkdelay=400]] go"),
                config(8, 200, 20_000, 60, 100_000)).run(sink);

        assertEquals(StreamEnd.COMPLETED, result.terminal().end());
        assertTrue(sink.heartbeats.get() >= 3, "heartbeats: " + sink.heartbeats.get());
    }

    @Test
    @DisplayName("a client that vanished during a quiet stretch is noticed by the heartbeat write, with no token sent")
    void heartbeatNoticesAVanishedClient() {
        StreamRunner.Result result = new StreamRunner(new StubModelProvider(),
                request("[[stub:chunks=3]] [[stub:chunkdelay=1500]] go"),
                config(8, 200, 20_000, 60, 100_000)).run(TestStreamSink.leavesAfter(0));

        assertEquals(StreamEnd.CLIENT_DISCONNECTED, result.terminal().end());
        assertEquals(0, result.chunks(), "the provider had not produced anything yet");
        assertEquals(InvocationStatus.UNKNOWN_OUTCOME,
                StreamSettlement.decide(result.terminal(), result.chunks()).status());
    }

    @Test
    @DisplayName("a provider that fails after some chunks ends PROVIDER_FAILED; the chunks it produced are kept")
    void failureMidStream() {
        TestStreamSink sink = new TestStreamSink();
        StreamRunner.Result result = new StreamRunner(new StubModelProvider(),
                request("[[stub:chunks=10]] [[stub:cutafter=3]] go"), config(8, 200, 20_000, 50, 100_000)).run(sink);

        assertEquals(StreamEnd.PROVIDER_FAILED, result.terminal().end());
        assertEquals(InvocationStatus.UNKNOWN_OUTCOME, result.terminal().failure().status());
        assertEquals(3, result.chunks());
        assertEquals(3, sink.tokens.size(), "what was produced was delivered before the end");
        assertEquals(InvocationStatus.PARTIAL_STREAM,
                StreamSettlement.decide(result.terminal(), result.chunks()).status());
    }

    @Test
    @DisplayName("a provider that fails before any chunk keeps the adapter's classification (here: nothing sent)")
    void failureBeforeFirstChunk() {
        StreamRunner.Result result = new StreamRunner(new StubModelProvider(),
                request("[[stub:fail=NOT_SENT]] go"), config(8, 200, 20_000, 50, 100_000))
                .run(new TestStreamSink());

        assertEquals(StreamEnd.PROVIDER_FAILED, result.terminal().end());
        assertEquals(InvocationStatus.NOT_SENT, result.terminal().failure().status());
        assertEquals(0, result.chunks());
        assertNull(result.usage());
    }

    @Test
    @DisplayName("a provider that returns without finishing or failing is an unknown outcome, never a success")
    void silentProviderIsUnknown() {
        StubModelProvider silent = new StubModelProvider() {
            @Override
            public void stream(com.explore.aigateway.core.invocation.NormalizedCompletionRequest request,
                               StreamListener listener) {
                // returns having said nothing
            }
        };
        StreamRunner.Result result = new StreamRunner(silent, request("x"), config(8, 200, 20_000, 50, 100_000))
                .run(new TestStreamSink());

        assertEquals(StreamEnd.PROVIDER_FAILED, result.terminal().end());
        assertEquals(InvocationStatus.UNKNOWN_OUTCOME, result.terminal().failure().status());
    }

    @Test
    @DisplayName("the result and the lifecycle print no text")
    void nothingPrintsText() {
        StreamRunner.Result result = new StreamRunner(new StubModelProvider(), request("[[stub:chunks=2]] go"),
                config(8, 200, 20_000, 50, 100_000)).run(new TestStreamSink());
        assertTrue(!result.toString().contains("tok0"));
    }
}
