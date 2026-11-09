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

    public record Behaviour(int status, String body, long delayMillis) {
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

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
