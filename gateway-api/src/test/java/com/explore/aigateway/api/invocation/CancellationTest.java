// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.invocation;

import com.explore.aigateway.adapters.provider.stub.StubModelProvider;
import com.explore.aigateway.api.config.GatewayProperties;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.provider.StreamListener;
import com.explore.aigateway.core.stream.StreamEnd;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 7.5: cancellation is propagated where the provider supports it. "Supports" has three shapes here, all
 * covered: a provider that polls {@code cancelled()} (the stub), one that hands over a handle to close (the
 * OpenAI adapter's connection), and one that does neither (interrupted as a last resort).
 */
@DisplayName("Cancellation reaches the provider (plan 7.5)")
class CancellationTest {

    static final GatewayProperties.Streaming CONFIG = new GatewayProperties.Streaming(8, Duration.ofMillis(200),
            Duration.ofSeconds(20), Duration.ofMillis(50), 100_000);

    static NormalizedCompletionRequest request(String content) {
        return new NormalizedCompletionRequest(TaskClass.SUMMARY, "stub-echo", "stub-echo", null, null, null,
                List.of(new Message(MessageRole.USER, content)), GenerationSettings.DEFAULTS);
    }

    /** Counts what the provider produced, so "it stopped" is a measurement. */
    static final class CountingProvider extends StubModelProvider {
        final AtomicInteger produced = new AtomicInteger();

        @Override
        public void stream(NormalizedCompletionRequest request, StreamListener listener) {
            super.stream(request, new StreamListener() {
                @Override
                public void onChunk(String text) {
                    produced.incrementAndGet();
                    listener.onChunk(text);
                }

                @Override
                public void onUsage(com.explore.aigateway.core.invocation.UsageReport usage) {
                    listener.onUsage(usage);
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
    }

    @Test
    @DisplayName("a client that leaves stops a provider that polls cancelled(): production halts, it does not run on")
    void clientLeavingStopsAPollingProvider() throws Exception {
        CountingProvider provider = new CountingProvider();
        StreamRunner.Result result = new StreamRunner(provider,
                request("[[stub:chunks=100000]] [[stub:chunkdelay=1]] go"), CONFIG)
                .run(TestStreamSink.leavesAfter(5));

        assertEquals(StreamEnd.CLIENT_DISCONNECTED, result.terminal().end());
        int atReturn = provider.produced.get();
        assertTrue(atReturn < 200, "the provider produced " + atReturn + " of 100000 before it was stopped");
        Thread.sleep(300);
        assertEquals(atReturn, provider.produced.get(), "and it produced nothing after the runner returned");
    }

    @Test
    @DisplayName("the container saying the client is gone is enough: no write has to fail first")
    void containerReportedDisconnectIsNoticed() throws Exception {
        CountingProvider provider = new CountingProvider();
        TestStreamSink sink = new TestStreamSink();
        Thread.ofVirtual().start(() -> {
            // Disconnect on progress, not on wall-clock time: a slow CI runner must not turn this into
            // "disconnected before the first chunk" or "ran for thousands of chunks first".
            long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (provider.produced.get() < 5 && System.nanoTime() < deadline) {
                try {
                    Thread.sleep(1);
                } catch (InterruptedException ignored) {
                    return;
                }
            }
            sink.disconnect();
        });
        StreamRunner.Result result = new StreamRunner(provider,
                request("[[stub:chunks=100000]] [[stub:chunkdelay=2]] go"), CONFIG).run(sink);

        assertEquals(StreamEnd.CLIENT_DISCONNECTED, result.terminal().end());
        assertTrue(result.chunks() >= 1, "chunks: " + result.chunks());
        assertTrue(provider.produced.get() < 100_000, "the stream was stopped, not run to the end");
    }

    /** Blocks like a socket read: only the handle the adapter offered can end it. */
    static final class BlockedOnASocket extends StubModelProvider {
        final CountDownLatch connectionClosed = new CountDownLatch(1);
        final AtomicBoolean handleRun = new AtomicBoolean();

        @Override
        public void stream(NormalizedCompletionRequest request, StreamListener listener) {
            listener.onOpen(() -> {
                handleRun.set(true);
                connectionClosed.countDown();
            });
            listener.onChunk("first ");
            try {
                connectionClosed.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            // Closing the connection makes the read fail; the adapter sees cancelled() and returns silently.
        }
    }

    @Test
    @DisplayName("a provider blocked in a read is cancelled through the handle the adapter offered, as OpenAI is")
    void blockedProviderIsCancelledThroughItsHandle() {
        BlockedOnASocket provider = new BlockedOnASocket();
        long start = System.nanoTime();
        StreamRunner.Result result = new StreamRunner(provider, request("x"), CONFIG)
                .run(TestStreamSink.leavesAfter(1));

        assertEquals(StreamEnd.CLIENT_DISCONNECTED, result.terminal().end());
        assertTrue(provider.handleRun.get(), "the connection was closed");
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < 1500, "and nothing waited for it to time out");
    }

    @Test
    @DisplayName("a provider that ends before the adapter offered a handle still gets it closed")
    void handleOfferedAfterTheEndIsStillRun() throws Exception {
        AtomicBoolean handleRun = new AtomicBoolean();
        CountDownLatch release = new CountDownLatch(1);
        StubModelProvider slowToOpen = new StubModelProvider() {
            @Override
            public void stream(NormalizedCompletionRequest request, StreamListener listener) {
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
                listener.onOpen(() -> handleRun.set(true));
            }
        };
        TestStreamSink sink = new TestStreamSink();
        sink.disconnect();
        Thread.ofVirtual().start(() -> {
            try {
                Thread.sleep(200);
            } catch (InterruptedException ignored) {
                return;
            }
            release.countDown();
        });
        StreamRunner.Result result = new StreamRunner(slowToOpen, request("x"), CONFIG).run(sink);

        // The client was gone before the adapter had a connection. The runner waits for the provider thread, and
        // the listener runs a handle that arrives after the end straight away: the connection is not left open.
        assertEquals(StreamEnd.CLIENT_DISCONNECTED, result.terminal().end());
        assertTrue(handleRun.get(), "the late handle was closed, not forgotten");
    }

    @Test
    @DisplayName("a provider that ignores both signals is interrupted after a bounded wait, and the call returns")
    void stubbornProviderIsInterrupted() {
        AtomicBoolean interrupted = new AtomicBoolean();
        StubModelProvider stubborn = new StubModelProvider() {
            @Override
            public void stream(NormalizedCompletionRequest request, StreamListener listener) {
                listener.onChunk("first ");
                try {
                    Thread.sleep(60_000);
                } catch (InterruptedException e) {
                    interrupted.set(true);
                }
            }
        };
        long start = System.nanoTime();
        StreamRunner.Result result = new StreamRunner(stubborn, request("x"), CONFIG)
                .run(TestStreamSink.leavesAfter(1));

        assertEquals(StreamEnd.CLIENT_DISCONNECTED, result.terminal().end());
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 5);
        long deadline = System.nanoTime() + Duration.ofSeconds(3).toNanos();
        while (!interrupted.get() && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertTrue(interrupted.get(), "the thread was interrupted rather than left to run for a minute");
    }

    @Test
    @DisplayName("usage the provider reported before the cut is kept, so the settlement can use it")
    void reportedUsageSurvivesTheCut() {
        StreamRunner.Result result = new StreamRunner(new StubModelProvider(),
                request("[[stub:chunks=100000]] [[stub:chunkdelay=1]] [[stub:usage=early]] go"), CONFIG)
                .run(TestStreamSink.leavesAfter(3));

        assertEquals(StreamEnd.CLIENT_DISCONNECTED, result.terminal().end());
        assertNotNull(result.usage(), "reported with the first chunk, so a cut stream still has it");
        assertEquals(com.explore.aigateway.core.invocation.UsageSource.PROVIDER_REPORTED, result.usage().source());
    }

    @Test
    @DisplayName("a stream nobody cancels is not cancelled: completion does not run the handle")
    void completionDoesNotCancel() {
        AtomicBoolean handleRun = new AtomicBoolean();
        StubModelProvider provider = new StubModelProvider() {
            @Override
            public void stream(NormalizedCompletionRequest request, StreamListener listener) {
                listener.onOpen(() -> handleRun.set(true));
                super.stream(request, listener);
            }
        };
        StreamRunner.Result result = new StreamRunner(provider, request("[[stub:chunks=3]] go"), CONFIG)
                .run(new TestStreamSink());

        assertEquals(StreamEnd.COMPLETED, result.terminal().end());
        assertFalse(handleRun.get());
    }
}
