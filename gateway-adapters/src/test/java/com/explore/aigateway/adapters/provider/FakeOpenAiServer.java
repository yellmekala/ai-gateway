// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A local stand-in for the chat completions endpoint, on the JDK's built-in HTTP server.
 * <p>
 * Every request body is recorded <em>after it has been fully read</em>, so {@link #requestCount()}
 * counts requests that genuinely reached the provider side. That is the number the unknown-outcome
 * test is about: one send means at most one charge.
 * <p>
 * Behaviours can be queued per request ({@link #enqueue}) or set as the default ({@link #always}).
 */
public final class FakeOpenAiServer implements AutoCloseable {

    /**
     * What a streamed answer looks like on the wire: the text pieces, a pause before each, whether the final usage
     * chunk and the [DONE] terminator are sent, and whether the connection is cut (no terminator) after the pieces.
     */
    public record StreamScript(List<String> pieces, long pieceDelayMillis, boolean usageChunk, boolean terminator,
                               int promptTokens, int completionTokens) {
    }

    public record Behaviour(int status, String body, long delayMillis, StreamScript stream) {

        public Behaviour(int status, String body, long delayMillis) {
            this(status, body, delayMillis, null);
        }
    }

    /** A well-formed event stream: pieces, a finish chunk, a usage chunk, then [DONE]. */
    public static Behaviour streaming(List<String> pieces, long pieceDelayMillis, int promptTokens,
                                      int completionTokens) {
        return new Behaviour(200, "", 0,
                new StreamScript(pieces, pieceDelayMillis, true, true, promptTokens, completionTokens));
    }

    /** As {@link #streaming} but the provider reports no usage, which is what a stream cut early looks like too. */
    public static Behaviour streamingWithoutUsage(List<String> pieces, long pieceDelayMillis) {
        return new Behaviour(200, "", 0, new StreamScript(pieces, pieceDelayMillis, false, true, 0, 0));
    }

    /** The connection ends after the pieces with no terminator: a provider that died mid-answer. */
    public static Behaviour streamingTruncated(List<String> pieces) {
        return new Behaviour(200, "", 0, new StreamScript(pieces, 0, false, false, 0, 0));
    }

    private final java.util.concurrent.atomic.AtomicInteger streamPiecesWritten = new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicBoolean streamClientWentAway = new java.util.concurrent.atomic.AtomicBoolean();

    /** Pieces the server managed to write to the most recent stream before it ended or the client left. */
    public int streamPiecesWritten() {
        return streamPiecesWritten.get();
    }

    /** True if a write to the client failed: the client closed its connection mid-stream. */
    public boolean streamClientWentAway() {
        return streamClientWentAway.get();
    }

    public static Behaviour ok(String content, int promptTokens, int completionTokens, int cachedTokens) {
        return new Behaviour(200, """
                {"id":"chatcmpl-fake-%d","object":"chat.completion","created":1,"model":"fake",
                 "choices":[{"index":0,"message":{"role":"assistant","content":"%s"},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":%d,"completion_tokens":%d,"total_tokens":%d,
                          "prompt_tokens_details":{"cached_tokens":%d}},
                 "some_field_added_next_year":{"x":1}}
                """.formatted(System.nanoTime(), content, promptTokens, completionTokens,
                promptTokens + completionTokens, cachedTokens), 0);
    }

    public static Behaviour okWithoutUsage(String content) {
        return new Behaviour(200, """
                {"id":"chatcmpl-nousage","object":"chat.completion","created":1,"model":"fake",
                 "choices":[{"index":0,"message":{"role":"assistant","content":"%s"},"finish_reason":"length"}]}
                """.formatted(content), 0);
    }

    public static Behaviour status(int status, String code) {
        return new Behaviour(status, "{\"error\":{\"message\":\"rejected\",\"type\":\"error\",\"code\":\""
                + code + "\"}}", 0);
    }

    public static Behaviour slow(long delayMillis) {
        Behaviour ok = ok("late answer", 10, 2, 0);
        return new Behaviour(ok.status(), ok.body(), delayMillis);
    }

    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final java.util.concurrent.ConcurrentLinkedQueue<Behaviour> queue = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final AtomicReference<Behaviour> fallback = new AtomicReference<>(ok("fine", 12, 3, 0));

    public FakeOpenAiServer() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(executor);
        server.createContext("/v1/chat/completions", this::handle);
        server.start();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public void always(Behaviour behaviour) {
        queue.clear();
        fallback.set(behaviour);
    }

    public void enqueue(Behaviour... behaviours) {
        queue.addAll(List.of(behaviours));
    }

    public int requestCount() {
        return requests.size();
    }

    public List<String> requests() {
        return List.copyOf(requests);
    }

    public void reset() {
        requests.clear();
        queue.clear();
        fallback.set(ok("fine", 12, 3, 0));
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(body);
        Behaviour b = queue.poll();
        if (b == null) {
            b = fallback.get();
        }
        try {
            if (b.delayMillis() > 0) {
                Thread.sleep(b.delayMillis());
            }
            if (b.stream() != null) {
                writeStream(exchange, b.stream());
                return;
            }
            byte[] out = b.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(b.status(), out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException clientWentAway) {
            // The client timed out and closed the connection; that is the scenario under test.
        } finally {
            exchange.close();
        }
    }

    private void writeStream(HttpExchange exchange, StreamScript script) throws InterruptedException {
        streamPiecesWritten.set(0);
        streamClientWentAway.set(false);
        try {
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0); // chunked
            OutputStream os = exchange.getResponseBody();
            for (String piece : script.pieces()) {
                if (script.pieceDelayMillis() > 0) {
                    Thread.sleep(script.pieceDelayMillis());
                }
                line(os, "{\"id\":\"chatcmpl-stream\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,"
                        + "\"delta\":{\"content\":\"" + piece + "\"},\"finish_reason\":null}]}");
                streamPiecesWritten.incrementAndGet();
            }
            line(os, "{\"id\":\"chatcmpl-stream\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,"
                    + "\"delta\":{},\"finish_reason\":\"stop\"}]}");
            if (script.usageChunk()) {
                line(os, "{\"id\":\"chatcmpl-stream\",\"object\":\"chat.completion.chunk\",\"choices\":[],\"usage\":"
                        + "{\"prompt_tokens\":" + script.promptTokens() + ",\"completion_tokens\":"
                        + script.completionTokens() + ",\"total_tokens\":" + (script.promptTokens()
                        + script.completionTokens()) + "}}");
            }
            if (script.terminator()) {
                line(os, "[DONE]");
            }
            os.close();
        } catch (IOException clientWentAway) {
            streamClientWentAway.set(true);
        }
    }

    private static void line(OutputStream os, String data) throws IOException {
        os.write(("data: " + data + "\n\n").getBytes(StandardCharsets.UTF_8));
        os.flush();
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
