// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.bedrock;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A local stand-in for {@code POST /model/{modelId}/converse}, on the JDK's HTTP server. Bodies come from the
 * fixtures in {@code src/test/resources/bedrock/} (written from the API reference, see the README there).
 * <p>
 * Each request is recorded with its path and headers after the body was fully read, so {@link #requestCount()}
 * counts requests that reached the provider side: the number the no-hidden-retry test is about.
 */
public final class FakeBedrockServer implements AutoCloseable {

    public record Behaviour(int status, String body, Map<String, String> headers, long delayMillis) {
    }

    public record Received(String path, String body, Map<String, List<String>> headers) {
    }

    public static Behaviour ok(String text, int in, int out, int cached) {
        String body = fixture("converse-ok.json").replace("%TEXT%", text).replace("%IN%", String.valueOf(in))
                .replace("%OUT%", String.valueOf(out)).replace("%CACHED%", String.valueOf(cached));
        return new Behaviour(200, body, Map.of("x-amzn-RequestId", "req-" + System.nanoTime()), 0);
    }

    public static Behaviour fixtureBody(String name, String text) {
        return new Behaviour(200, fixture(name).replace("%TEXT%", text), Map.of("x-amzn-RequestId", "req-fixture"), 0);
    }

    /** An AWS JSON-protocol error: the type in a header and the body, a message that may quote the request. */
    public static Behaviour error(int status, String type, String message) {
        return new Behaviour(status, "{\"__type\":\"" + type + "\",\"message\":\"" + message + "\"}",
                Map.of("x-amzn-ErrorType", type + ":http://internal.amazon.com/coral/com.amazon.bedrock/",
                        "x-amzn-RequestId", "req-error"), 0);
    }

    public static Behaviour slow(long delayMillis) {
        Behaviour ok = ok("late answer", 10, 2, 0);
        return new Behaviour(ok.status(), ok.body(), ok.headers(), delayMillis);
    }

    private static String fixture(String name) {
        try (InputStream in = FakeBedrockServer.class.getResourceAsStream("/bedrock/" + name)) {
            if (in == null) {
                throw new IllegalStateException("missing fixture " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final List<Received> requests = new CopyOnWriteArrayList<>();
    private final ConcurrentLinkedQueue<Behaviour> queue = new ConcurrentLinkedQueue<>();
    private final AtomicReference<Behaviour> fallback = new AtomicReference<>(ok("fine", 12, 3, 0));

    public FakeBedrockServer() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.setExecutor(executor);
        server.createContext("/model/", this::handle);
        server.start();
    }

    public URI endpoint() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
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

    public List<Received> requests() {
        return List.copyOf(requests);
    }

    public void reset() {
        requests.clear();
        queue.clear();
        fallback.set(ok("fine", 12, 3, 0));
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(new Received(exchange.getRequestURI().getPath(), body, Map.copyOf(exchange.getRequestHeaders())));
        Behaviour b = queue.poll();
        if (b == null) {
            b = fallback.get();
        }
        try {
            if (b.delayMillis() > 0) {
                Thread.sleep(b.delayMillis());
            }
            byte[] out = b.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            b.headers().forEach((k, v) -> exchange.getResponseHeaders().add(k, v));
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

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
