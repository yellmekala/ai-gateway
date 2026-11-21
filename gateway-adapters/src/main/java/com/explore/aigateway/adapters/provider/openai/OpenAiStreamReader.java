// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.openai;

import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.UsageReport;
import com.explore.aigateway.core.invocation.UsageSource;
import com.explore.aigateway.core.provider.StreamListener;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Reads an OpenAI chat-completions event stream and turns it into {@link StreamListener} calls.
 * <p>
 * Written against the JDK HTTP client and plain Jackson on purpose. Spring AI's streaming call returns a
 * reactive {@code Flux} through {@code WebClient}, which would put Reactor and a second HTTP stack on the path
 * of a call the egress controls, the timeouts and the cancellation rule all have to govern. Here the stream is
 * an {@link InputStream} read by one thread, and cancelling it means closing that stream, which closes the
 * connection.
 * <ul>
 *   <li><b>Bounded:</b> one line is at most {@link #MAX_LINE} bytes. A longer one is a contract failure, not a
 *       reason to grow.</li>
 *   <li><b>Idle watchdog:</b> if no line arrives for {@code idle}, the stream is closed and the failure is a
 *       post-send timeout. The JDK client's own timeout covers only the wait for the response headers.</li>
 *   <li><b>No body in a failure:</b> a non-200 status is turned into a status and a short error code. The body
 *       is read for the code and dropped.</li>
 *   <li><b>Usage:</b> requested with {@code stream_options.include_usage}; the provider sends it in the last
 *       chunk only, so a stream that is cut earlier has none, and the caller says so honestly.</li>
 * </ul>
 */
final class OpenAiStreamReader {

    static final int MAX_LINE = 64 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "openai-stream-watchdog");
        t.setDaemon(true);
        return t;
    });

    /** The stream ended without the provider's terminator: the connection broke mid-answer. */
    static final class StreamTruncatedException extends IOException {
        StreamTruncatedException() {
            super("stream ended without a terminator");
        }
    }

    private OpenAiStreamReader() {
    }

    static void read(HttpResponse<InputStream> response, Duration idle, StreamListener listener) {
        InputStream raw = response.body();
        AtomicBoolean stalled = new AtomicBoolean();
        Runnable close = () -> {
            try {
                raw.close();
            } catch (IOException ignored) {
                // Closing is the cancellation; there is nothing to do if it was already closed.
            }
        };
        listener.onOpen(close);
        ScheduledFuture<?>[] timer = new ScheduledFuture<?>[1];
        // Armed before the first read: a provider that sends headers and then nothing must not hold the call open.
        Runnable arm = () -> {
            if (timer[0] != null) {
                timer[0].cancel(false);
            }
            timer[0] = WATCHDOG.schedule(() -> {
                stalled.set(true);
                close.run();
            }, idle.toMillis(), TimeUnit.MILLISECONDS);
        };
        try {
            if (response.statusCode() != 200) {
                throw new ProviderHttpException(response.statusCode(), OpenAiErrorHandler.errorCode(raw));
            }
            arm.run();
            BufferedInputStream in = new BufferedInputStream(raw);
            FinishReason finish = FinishReason.OTHER;
            UsageReport usage = null;
            String id = null;
            boolean done = false;
            String line;
            while (!done && (line = readLine(in)) != null) {
                if (listener.cancelled()) {
                    return;
                }
                arm.run();
                if (!line.startsWith("data:")) {
                    continue; // blank separators and ": keep-alive" comments
                }
                String data = line.substring(5).strip();
                if (data.equals("[DONE]")) {
                    done = true;
                    continue;
                }
                JsonNode event = JSON.readTree(data);
                if (event.hasNonNull("id")) {
                    id = event.get("id").asText();
                }
                JsonNode choice = event.path("choices").path(0);
                String text = choice.path("delta").path("content").asText("");
                if (!text.isEmpty()) {
                    listener.onChunk(text);
                }
                if (choice.hasNonNull("finish_reason")) {
                    finish = finishReason(choice.get("finish_reason").asText());
                }
                UsageReport reported = usage(event.path("usage"));
                if (reported != null) {
                    usage = reported;
                    listener.onUsage(reported);
                }
            }
            if (listener.cancelled()) {
                return;
            }
            if (!done) {
                throw new StreamTruncatedException();
            }
            listener.onComplete(new CompletionResult("", finish, usage, id, ExecutionCertainty.EXECUTED));
        } catch (Exception failure) {
            if (listener.cancelled()) {
                return; // closing the stream is how a cancel surfaces here; it is not a provider failure
            }
            listener.onError(stalled.get() ? new HttpTimeoutException("stream idle") : failure);
        } finally {
            if (timer[0] != null) {
                timer[0].cancel(false);
            }
            close.run();
        }
    }

    private static UsageReport usage(JsonNode usage) {
        if (!usage.hasNonNull("prompt_tokens") || !usage.hasNonNull("completion_tokens")) {
            return null;
        }
        int prompt = usage.get("prompt_tokens").asInt();
        int cached = Math.min(prompt, usage.path("prompt_tokens_details").path("cached_tokens").asInt(0));
        return new UsageReport(prompt, usage.get("completion_tokens").asInt(), cached, UsageSource.PROVIDER_REPORTED);
    }

    private static FinishReason finishReason(String reason) {
        return switch (reason) {
            case "stop" -> FinishReason.STOP;
            case "length" -> FinishReason.LENGTH;
            case "content_filter" -> FinishReason.CONTENT_FILTER;
            default -> FinishReason.OTHER;
        };
    }

    /** One line, at most {@link #MAX_LINE} bytes, so a hostile or broken provider cannot make this grow. */
    static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(256);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                return buffer.toString(StandardCharsets.UTF_8);
            }
            if (buffer.size() >= MAX_LINE) {
                throw new ProviderResponseException("stream line too long");
            }
            if (b != '\r') {
                buffer.write(b);
            }
        }
        return buffer.size() == 0 ? null : buffer.toString(StandardCharsets.UTF_8);
    }
}
