// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A minimal chat-completions endpoint for end-to-end tests of the real-provider profile. Counts
 * requests only after reading their whole body, so the count is "requests that reached the provider".
 * The richer fake used for adapter contract tests lives in gateway-adapters; this one needs only
 * a delay, a status and a count.
 */
public final class FakeProviderServer implements AutoCloseable {

    public record Reply(int status, long delayMillis) {
    }

    private static final String COMPLETION = """
            {"id":"chatcmpl-e2e","object":"chat.completion","created":1,"model":"gpt-4o-mini",
             "choices":[{"index":0,"message":{"role":"assistant","content":"done"},"finish_reason":"stop"}],
             "usage":{"prompt_tokens":21,"completion_tokens":4,"total_tokens":25,
                      "prompt_tokens_details":{"cached_tokens":0}}}
            """;

    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final AtomicInteger requests = new AtomicInteger();
    private final ConcurrentLinkedQueue<Reply> script = new ConcurrentLinkedQueue<>();

    public FakeProviderServer() {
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

    /** Replies for the next requests, in order; after the script runs out, every request succeeds at once. */
    public void script(Reply... replies) {
        script.clear();
        script.addAll(java.util.List.of(replies));
    }

    public int requestCount() {
        return requests.get();
    }

    public void reset() {
        script.clear();
        requests.set(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        exchange.getRequestBody().readAllBytes();
        requests.incrementAndGet();
        Reply reply = script.poll();
        try {
            if (reply != null && reply.delayMillis() > 0) {
                Thread.sleep(reply.delayMillis());
            }
            int status = reply == null ? 200 : reply.status();
            byte[] body = (status == 200 ? COMPLETION : "{\"error\":{\"code\":\"overloaded\"}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException clientGaveUp) {
            // Expected in the timeout scenario: the gateway stopped waiting and closed the connection.
        } finally {
            exchange.close();
        }
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
