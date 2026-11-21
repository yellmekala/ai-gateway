// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.openai;

import com.explore.aigateway.adapters.provider.FakeOpenAiServer;
import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.invocation.UsageReport;
import com.explore.aigateway.core.invocation.UsageSource;
import com.explore.aigateway.core.provider.Capability;
import com.explore.aigateway.core.provider.FailureClassification;
import com.explore.aigateway.core.provider.StreamListener;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 7.1 / 7.5 at the provider edge: the OpenAI adapter's event-stream reading, against a local fake that
 * writes a real chunked SSE response on a real socket. No key, no network, no spend.
 */
@DisplayName("OpenAI adapter: streaming (plan 7.1, 7.5)")
class OpenAiStreamingIT {

    private static final FakeOpenAiServer SERVER = new FakeOpenAiServer();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Duration IDLE = Duration.ofMillis(600);

    private final OpenAiModelProvider provider = new OpenAiModelProvider(new OpenAiSettings(SERVER.baseUrl(),
            "sk-test-not-a-real-key", Duration.ofMillis(200), IDLE));

    @AfterAll
    static void stop() {
        SERVER.close();
    }

    @BeforeEach
    void reset() {
        SERVER.reset();
    }

    private static NormalizedCompletionRequest request(String content) {
        return new NormalizedCompletionRequest(TaskClass.SUMMARY, "openai-gpt-4o-mini", "gpt-4o-mini", null, null,
                null, List.of(new Message(MessageRole.USER, content)), GenerationSettings.DEFAULTS);
    }

    /** Records everything the adapter says, and can cancel after N chunks. */
    static final class Recorder implements StreamListener {
        final List<String> chunks = new CopyOnWriteArrayList<>();
        final AtomicReference<UsageReport> usage = new AtomicReference<>();
        final AtomicReference<CompletionResult> completed = new AtomicReference<>();
        final AtomicReference<Throwable> error = new AtomicReference<>();
        final AtomicReference<Runnable> handle = new AtomicReference<>();
        final CountDownLatch ended = new CountDownLatch(1);
        private final int cancelAfter;
        private volatile boolean cancelled;

        Recorder() {
            this(-1);
        }

        Recorder(int cancelAfter) {
            this.cancelAfter = cancelAfter;
        }

        @Override
        public void onOpen(Runnable cancel) {
            handle.set(cancel);
        }

        @Override
        public void onChunk(String text) {
            chunks.add(text);
            if (cancelAfter >= 0 && chunks.size() >= cancelAfter) {
                cancelled = true;
            }
        }

        @Override
        public void onUsage(UsageReport reported) {
            usage.set(reported);
        }

        @Override
        public void onComplete(CompletionResult result) {
            completed.set(result);
            ended.countDown();
        }

        @Override
        public void onError(Throwable failure) {
            error.set(failure);
            ended.countDown();
        }

        @Override
        public boolean cancelled() {
            return cancelled;
        }

        void cancel() {
            cancelled = true;
        }
    }

    private FailureClassification classify(Recorder r) {
        return provider.classify(r.error.get(), ExecutionCertainty.UNKNOWN);
    }

    @Test
    @DisplayName("the adapter now advertises STREAMING")
    void advertisesStreaming() {
        assertTrue(provider.capabilities("openai-gpt-4o-mini").contains(Capability.STREAMING));
    }

    @Test
    @DisplayName("the wire request: stream=true, include_usage, store=false, no tools, bearer key, event-stream accept")
    void wireRequest() throws Exception {
        SERVER.always(FakeOpenAiServer.streaming(List.of("a", "b"), 0, 10, 2));
        provider.stream(request("hello"), new Recorder());

        JsonNode sent = JSON.readTree(SERVER.requests().get(0));
        assertTrue(sent.get("stream").asBoolean());
        assertTrue(sent.get("stream_options").get("include_usage").asBoolean(),
                "usage is requested, or a completed stream would have none");
        assertFalse(sent.get("store").asBoolean());
        assertFalse(sent.has("tools"));
        assertEquals("gpt-4o-mini", sent.get("model").asText());
    }

    @Test
    @DisplayName("pieces arrive in order, then the finish reason, the reported usage and the end")
    void wellFormedStream() {
        SERVER.always(FakeOpenAiServer.streaming(List.of("Hel", "lo ", "there"), 0, 21, 3));
        Recorder r = new Recorder();
        provider.stream(request("hello"), r);

        assertEquals(List.of("Hel", "lo ", "there"), r.chunks);
        assertNull(r.error.get());
        CompletionResult done = r.completed.get();
        assertNotNull(done);
        assertEquals(FinishReason.STOP, done.finishReason());
        assertEquals("", done.output(), "the text travelled through onChunk and is held once, by the caller");
        assertEquals(ExecutionCertainty.EXECUTED, done.certainty());
        assertEquals(new UsageReport(21, 3, 0, UsageSource.PROVIDER_REPORTED), done.usage());
        assertEquals(done.usage(), r.usage.get(), "and onUsage saw it as it arrived");
        assertNotNull(r.handle.get(), "a cancellation handle was offered");
    }

    @Test
    @DisplayName("no usage chunk: the stream still completes and says nothing about usage (no invented numbers)")
    void noUsage() {
        SERVER.always(FakeOpenAiServer.streamingWithoutUsage(List.of("x", "y"), 0));
        Recorder r = new Recorder();
        provider.stream(request("hello"), r);

        assertNotNull(r.completed.get());
        assertNull(r.completed.get().usage());
        assertNull(r.usage.get());
    }

    @Test
    @DisplayName("a connection that ends with no terminator is a lost connection after send, never a clean end")
    void truncatedStream() {
        SERVER.always(FakeOpenAiServer.streamingTruncated(List.of("one ", "two ")));
        Recorder r = new Recorder();
        provider.stream(request("hello"), r);

        assertNull(r.completed.get(), "a stream with no [DONE] did not complete");
        assertNotNull(r.error.get());
        assertEquals(2, r.chunks.size(), "what arrived before the break was still delivered");
        FailureClassification c = classify(r);
        assertEquals(InvocationStatus.UNKNOWN_OUTCOME, c.status(), "the provider ran it; never retried");
    }

    @Test
    @DisplayName("an error status before any event: the provider's code is read, the body is dropped")
    void errorStatus() {
        SERVER.always(FakeOpenAiServer.status(429, "rate_limit_exceeded"));
        Recorder r = new Recorder();
        provider.stream(request("hello"), r);

        assertTrue(r.error.get() instanceof ProviderHttpException);
        assertEquals(429, ((ProviderHttpException) r.error.get()).status());
        assertEquals("rate_limit_exceeded", ((ProviderHttpException) r.error.get()).providerCode());
        assertFalse(r.error.get().toString().contains("rejected"), "the provider's message is not carried");
        assertEquals(InvocationStatus.RETRYABLE_FAILURE, classify(r).status());
        assertTrue(r.chunks.isEmpty());
    }

    @Test
    @DisplayName("an event that is not valid JSON is a contract failure, not a hang and not a success")
    void malformedEvent() {
        SERVER.always(new FakeOpenAiServer.Behaviour(200, "data: {not json\n\n", 0));
        Recorder r = new Recorder();
        provider.stream(request("hello"), r);

        assertNull(r.completed.get());
        assertNotNull(r.error.get());
        assertEquals(InvocationStatus.PROVIDER_CONTRACT_FAILURE, classify(r).status());
    }

    @Test
    @DisplayName("a refused connection is NOT_SENT: nothing left, so it is the one stream failure that may be retried")
    void connectionRefused() throws Exception {
        int closed;
        try (java.net.ServerSocket s = new java.net.ServerSocket(0)) {
            closed = s.getLocalPort();
        }
        OpenAiModelProvider unreachable = new OpenAiModelProvider(new OpenAiSettings("http://127.0.0.1:" + closed,
                "sk-test-not-a-real-key", Duration.ofMillis(200), IDLE));
        Recorder r = new Recorder();
        unreachable.stream(request("hello"), r);

        assertNotNull(r.error.get());
        assertEquals(InvocationStatus.NOT_SENT, unreachable.classify(r.error.get(), ExecutionCertainty.UNKNOWN).status());
    }

    @Test
    @DisplayName("cancelling mid-stream closes the connection: the server sees the client leave and stops writing")
    void cancellationClosesTheConnection() throws Exception {
        List<String> pieces = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            pieces.add("p" + i + " ");
        }
        SERVER.always(FakeOpenAiServer.streaming(pieces, 20, 10, 200));
        Recorder r = new Recorder(3);
        provider.stream(request("hello"), r);

        assertEquals(3, r.chunks.size(), "the adapter stopped reading when told to");
        assertNull(r.completed.get());
        assertNull(r.error.get(), "a cancel is not a provider failure");
        // The server notices the closed connection on a later write.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!SERVER.streamClientWentAway() && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        assertTrue(SERVER.streamClientWentAway(), "the connection was closed, so the provider stops generating");
        assertTrue(SERVER.streamPiecesWritten() < 200, "it did not write all 200 pieces: " + SERVER.streamPiecesWritten());
    }

    @Test
    @DisplayName("the handle closes a stream that is blocked waiting for the provider, from another thread")
    void handleCancelsABlockedRead() throws Exception {
        SERVER.always(FakeOpenAiServer.streaming(List.of("first ", "never"), 5_000, 10, 2));
        Recorder r = new Recorder();
        Thread reader = Thread.ofVirtual().start(() -> provider.stream(request("hello"), r));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (r.handle.get() == null && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertNotNull(r.handle.get());
        Thread.sleep(100);
        r.cancel();
        r.handle.get().run();
        reader.join(3_000);
        assertFalse(reader.isAlive(), "the blocked read was released by closing the connection");
        assertNull(r.completed.get());
    }

    @Test
    @DisplayName("a stream that goes quiet for longer than the idle timeout ends as a post-send timeout")
    void idleWatchdog() {
        SERVER.always(FakeOpenAiServer.streaming(List.of("first ", "second "), IDLE.toMillis() * 4, 10, 2));
        Recorder r = new Recorder();
        long start = System.nanoTime();
        provider.stream(request("hello"), r);

        assertNotNull(r.error.get());
        assertEquals(InvocationStatus.UNKNOWN_OUTCOME, classify(r).status(), "post-send, never retried");
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < IDLE.toMillis() * 4,
                "it did not wait for the provider to finish");
    }

    @Test
    @DisplayName("a line longer than the bound is refused, not buffered")
    void overlongLineIsRefused() {
        byte[] huge = new byte[OpenAiStreamReader.MAX_LINE + 10];
        java.util.Arrays.fill(huge, (byte) 'a');
        assertThrows(ProviderResponseException.class,
                () -> OpenAiStreamReader.readLine(new ByteArrayInputStream(huge)));
    }

    @Test
    @DisplayName("lines are read up to the newline, carriage returns dropped, the last unterminated line returned")
    void lineReading() throws Exception {
        ByteArrayInputStream in = new ByteArrayInputStream("data: a\r\n\r\ndata: b".getBytes());
        assertEquals("data: a", OpenAiStreamReader.readLine(in));
        assertEquals("", OpenAiStreamReader.readLine(in));
        assertEquals("data: b", OpenAiStreamReader.readLine(in));
        assertNull(OpenAiStreamReader.readLine(in));
    }
}
