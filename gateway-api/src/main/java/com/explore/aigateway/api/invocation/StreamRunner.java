// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.invocation;

import com.explore.aigateway.api.config.GatewayProperties;
import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.UsageReport;
import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.provider.FailureClassification;
import com.explore.aigateway.core.provider.ModelProvider;
import com.explore.aigateway.core.provider.StreamListener;
import com.explore.aigateway.core.stream.StreamBuffer;
import com.explore.aigateway.core.stream.StreamEnd;
import com.explore.aigateway.core.stream.StreamLifecycle;

import java.io.IOException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Runs one provider stream into a sink, with the controls the plan asks for and no database in sight.
 * <p>
 * Two threads, joined by a bounded {@link StreamBuffer}: a virtual thread reads the provider, this thread
 * writes to the client. They are separate so that a slow client cannot stall the provider read silently (the
 * buffer fills and the stream ends as an overrun) and so that a quiet provider cannot stop a vanished client
 * being noticed (the writer wakes on a heartbeat interval and writes).
 * <p>
 * <b>Who decides the end.</b> The writer, after it has drained what the provider produced, except for an
 * overrun, which the provider thread decides when the buffer stays full. Every end goes through
 * {@link StreamLifecycle#terminate}, so the first one wins and the ledger row is written from exactly one
 * cause. A client that leaves while the writer is still draining a finished stream is therefore recorded as a
 * disconnect, with whatever usage the provider already reported, not as a clean completion that was never
 * fully delivered.
 * <p>
 * <b>Cancellation.</b> On any end other than a clean one the provider is told to stop: the adapter's handle is
 * run (closing the connection, which is how OpenAI is cancelled) and the listener reports cancelled, which
 * the stub and the adapter both poll. A provider that ignores both is interrupted after a short wait.
 * <p>
 * Detecting a disconnect is a write failing or the container saying so. It is not instantaneous: the first
 * write after the client has gone may still succeed into a socket buffer.
 */
final class StreamRunner {

    private static final Duration JOIN_WAIT = Duration.ofSeconds(2);
    private static final Duration INTERRUPT_WAIT = Duration.ofMillis(500);

    /**
     * What the settlement needs. The text is held once, here, bounded by the configured cap.
     * <p>
     * Timing (plan 13.1), monotonic: {@code providerMillis} is from provider send to the terminal (the stream's
     * duration); {@code firstTokenMillis} is from provider send to the first content chunk received, and null when
     * the stream ended before one arrived.
     */
    record Result(StreamLifecycle.Terminal terminal, String text, int chunks, UsageReport usage,
                  FinishReason finishReason, int providerMillis, Integer firstTokenMillis) {

        @Override
        public String toString() {
            return "StreamRunner.Result[terminal=" + terminal + ", chunks=" + chunks + ", text=<redacted>]";
        }
    }

    private final ModelProvider provider;
    private final NormalizedCompletionRequest request;
    private final GatewayProperties.Streaming config;
    private final UUID correlationId;

    StreamRunner(ModelProvider provider, NormalizedCompletionRequest request, GatewayProperties.Streaming config) {
        this(provider, request, config, null);
    }

    /** With a correlation id the runner opens the stream with a {@code routed} event; without one it does not. */
    StreamRunner(ModelProvider provider, NormalizedCompletionRequest request, GatewayProperties.Streaming config,
                 UUID correlationId) {
        this.provider = provider;
        this.request = request;
        this.config = config;
        this.correlationId = correlationId;
    }

    Result run(StreamSink sink) {
        long start = System.nanoTime();
        StreamLifecycle life = new StreamLifecycle(config.maxOutputChars());
        if (correlationId != null) {
            try {
                sink.routed(request.modelKey(), correlationId);
            } catch (IOException clientGone) {
                // Gone before the provider was asked: nothing was sent, so the reservation is released.
                life.terminate(FailureClassification.notSent("client left before the stream started"));
                return new Result(life.terminal(), "", 0, null, null, 0, null);
            }
        }
        StreamBuffer buffer = new StreamBuffer(config.bufferChunks());
        AtomicReference<Runnable> cancel = new AtomicReference<>();
        AtomicReference<Throwable> providerError = new AtomicReference<>();
        AtomicBoolean providerCompleted = new AtomicBoolean();
        // Zero until the first content chunk; System.nanoTime() can be any value, so "set" is a separate flag.
        AtomicLong firstChunkAt = new AtomicLong();
        AtomicBoolean firstChunkSeen = new AtomicBoolean();

        StreamListener listener = new StreamListener() {
            @Override
            public void onOpen(Runnable handle) {
                cancel.set(handle);
                if (!life.open()) {
                    handle.run(); // the stream ended before the adapter had a connection to close
                }
            }

            @Override
            public void onChunk(String text) {
                long received = System.nanoTime();
                if (life.accept(text) != StreamLifecycle.Accepted.YES) {
                    // Arrived after the stream ended (a client gone, a deadline): not this stream's first token.
                    return;
                }
                if (text != null && !text.isEmpty() && firstChunkSeen.compareAndSet(false, true)) {
                    firstChunkAt.set(received);
                }
                try {
                    if (!buffer.offer(text, config.overrunWait())) {
                        life.terminate(StreamEnd.OVERRUN);
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    life.terminate(StreamEnd.CLIENT_DISCONNECTED);
                }
            }

            @Override
            public void onUsage(UsageReport usage) {
                life.usage(usage);
            }

            @Override
            public void onComplete(CompletionResult result) {
                life.finishReason(result.finishReason());
                if (result.usage() != null) {
                    life.usage(result.usage());
                }
                providerCompleted.set(true);
            }

            @Override
            public void onError(Throwable error) {
                providerError.set(error);
            }

            @Override
            public boolean cancelled() {
                return !life.open();
            }
        };

        long sent = System.nanoTime();
        Thread producer = Thread.ofVirtual().name("stream-provider").start(() -> {
            try {
                provider.stream(request, listener);
            } catch (RuntimeException failure) {
                listener.onError(failure);
            } finally {
                buffer.producerDone();
            }
        });

        write(sink, life, buffer, providerError, providerCompleted, start);

        StreamLifecycle.Terminal end = life.terminal();
        if (end.end() != StreamEnd.COMPLETED) {
            Runnable handle = cancel.get();
            if (handle != null) {
                handle.run();
            }
        }
        try {
            producer.join(JOIN_WAIT);
            if (producer.isAlive()) {
                producer.interrupt();
                // Give the interrupted thread a bounded moment to unwind, so the call returns after it has stopped
                // rather than while it is still running; a thread that still ignores this is abandoned (virtual).
                producer.join(INTERRUPT_WAIT);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        int millis = (int) Math.min(Integer.MAX_VALUE, (System.nanoTime() - sent) / 1_000_000);
        Integer firstToken = firstChunkSeen.get()
                ? (int) Math.min(Integer.MAX_VALUE, Math.max(0, firstChunkAt.get() - sent) / 1_000_000) : null;
        return new Result(end, life.text(), life.chunks(), life.usage(), life.finishReason(), millis, firstToken);
    }

    private void write(StreamSink sink, StreamLifecycle life, StreamBuffer buffer,
                       AtomicReference<Throwable> providerError, AtomicBoolean providerCompleted, long start) {
        long deadline = start + config.maxDuration().toNanos();
        while (life.open()) {
            if (sink.clientGone()) {
                life.terminate(StreamEnd.CLIENT_DISCONNECTED);
                return;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                life.terminate(StreamEnd.DEADLINE);
                return;
            }
            String chunk;
            try {
                chunk = buffer.poll(Duration.ofNanos(Math.min(config.heartbeat().toNanos(), remaining)));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                life.terminate(StreamEnd.CLIENT_DISCONNECTED);
                return;
            }
            try {
                if (chunk != null) {
                    sink.token(chunk);
                } else if (buffer.drained()) {
                    endOfProvider(life, providerError, providerCompleted);
                    return;
                } else {
                    sink.heartbeat();
                }
            } catch (IOException clientGone) {
                life.terminate(StreamEnd.CLIENT_DISCONNECTED);
                return;
            }
        }
    }

    private void endOfProvider(StreamLifecycle life, AtomicReference<Throwable> providerError,
                               AtomicBoolean providerCompleted) {
        Throwable error = providerError.get();
        if (error != null) {
            life.terminate(provider.classify(error, ExecutionCertainty.UNKNOWN));
        } else if (providerCompleted.get()) {
            life.terminate(StreamEnd.COMPLETED);
        } else {
            // The adapter returned without finishing or failing. Nothing says the provider did not run it.
            life.terminate(FailureClassification.unknownOutcome("stream ended without a result"));
        }
    }
}
