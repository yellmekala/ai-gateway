// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.chat;

import com.explore.aigateway.api.config.GatewayProperties;
import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.api.invocation.InvocationService;
import com.explore.aigateway.api.invocation.InvocationService.OpenStream;
import com.explore.aigateway.api.invocation.InvocationService.StreamOpening;
import com.explore.aigateway.api.invocation.InvocationService.StreamOutcome;
import com.explore.aigateway.api.invocation.StreamSink;
import com.explore.aigateway.api.security.TenantContextFactory;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.sensitivity.DataSensitivity;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A governed completion delivered as a server-sent event stream (FLOWS.md flow 7).
 * <p>
 * Same body, same {@code Idempotency-Key}, same order of controls as {@code POST /api/v1/chat}. Everything up
 * to the first byte happens before the response starts, so a refusal is an ordinary JSON error with its own
 * status. Once the stream has started the status is 200 and the end is an event:
 * <pre>
 *   routed     {correlationId, model}
 *   token      {text}                          (zero or more; the only event that carries output)
 *   completed  {invocationId, status, usage, dataSensitivity, firstTokenMs}   (the ledger row is already written;
 *              firstTokenMs is absent when no token was produced)
 *   error      {code, message, invocationId, status, usage, dataSensitivity, firstTokenMs}
 * </pre>
 * A line starting with a colon is a keep-alive comment. A client that has disconnected receives neither
 * {@code completed} nor {@code error}; the ledger row is written all the same.
 * <p>
 * Tools are refused here with 400 {@code INVALID_TOOLS}: tool calling is offered on {@code /chat} only (D1.3.1, v1).
 * <p>
 * An {@code Idempotency-Key} that already completed is answered with the plain JSON replay, not a stream:
 * the output of the first call is not stored, so there is nothing to stream again.
 */
@RestController
@Validated
@RequestMapping("/api/v1")
public class StreamController {

    private static final Logger log = LoggerFactory.getLogger(StreamController.class);

    private final InvocationService invocationService;
    private final TenantContextFactory tenants;
    private final ExecutorService streamExecutor;
    private final Duration emitterTimeout;

    public StreamController(InvocationService invocationService, TenantContextFactory tenants,
                            ExecutorService streamExecutor, GatewayProperties properties) {
        this.invocationService = invocationService;
        this.tenants = tenants;
        this.streamExecutor = streamExecutor;
        // The runner enforces max-duration itself; the container's timeout is only a backstop above it.
        this.emitterTimeout = properties.streaming().maxDuration().plus(Duration.ofSeconds(30));
    }

    @PostMapping("/chat/stream")
    public ResponseEntity<?> stream(
            @RequestHeader("Idempotency-Key") @Size(min = 8, max = 128) @Pattern(regexp = "[A-Za-z0-9._:-]+")
            String idempotencyKey,
            @Valid @RequestBody ChatRequest request) {

        // D1.3.1: tool calling is not streamed in v1 (ADR-24). Refused before the key is claimed, writing nothing.
        if (request.tools() != null || request.taskClass() == com.explore.aigateway.core.invocation.TaskClass.AGENT_TOOL_STEP) {
            throw new GatewayException(HttpStatus.BAD_REQUEST, "INVALID_TOOLS",
                    "Tool calling is not available on /chat/stream; send agent tool steps to /chat.", null, null);
        }
        ToolRequestValidator.validate(request, null);
        StreamOpening opening = invocationService.openStream(tenants.current(), idempotencyKey, request.toCommand());
        if (opening instanceof StreamOpening.Replayed replayed) {
            return ResponseEntity.ok()
                    .header("X-Correlation-Id", replayed.result().correlationId().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(ChatResponse.from(replayed.result()));
        }
        OpenStream open = ((StreamOpening.Open) opening).stream();
        SseEmitter emitter = new SseEmitter(emitterTimeout.toMillis());
        SseSink sink = new SseSink(emitter);
        try {
            streamExecutor.execute(() -> pump(open, sink, emitter));
        } catch (RejectedExecutionException rejected) {
            open.abandon();
            throw new GatewayException(HttpStatus.SERVICE_UNAVAILABLE, "STREAM_CAPACITY",
                    "The gateway cannot start another stream right now. Nothing was sent; retry with the same "
                            + "Idempotency-Key.", open.correlationId(), null).retryAfter(1);
        }
        return ResponseEntity.ok()
                .header("X-Correlation-Id", open.correlationId().toString())
                .header("Cache-Control", "no-cache")
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(emitter);
    }

    private void pump(OpenStream open, SseSink sink, SseEmitter emitter) {
        try {
            StreamOutcome outcome = open.run(sink);
            sink.last(outcome);
            emitter.complete();
        } catch (RuntimeException failure) {
            // The type only, never the message. If this was the ledger write, there is no row and no event
            // can honestly name one: the operator sees the log line.
            log.error("Stream {} failed after admission ({})", open.correlationId(),
                    failure.getClass().getSimpleName());
            emitter.completeWithError(failure);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Completed(UUID invocationId, UUID correlationId, InvocationStatus status, ChatResponse.Usage usage,
                     DataSensitivity dataSensitivity, Integer firstTokenMs) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Failed(String code, String message, UUID invocationId, UUID correlationId, InvocationStatus status,
                  ChatResponse.Usage usage, DataSensitivity dataSensitivity, Integer firstTokenMs) {
    }

    /** Writes events to the emitter. A failed write is the signal that the client is gone. */
    private static final class SseSink implements StreamSink {

        private final SseEmitter emitter;
        private final AtomicBoolean gone = new AtomicBoolean();

        SseSink(SseEmitter emitter) {
            this.emitter = emitter;
            // Fired by the container when the connection ends before we complete it ourselves.
            emitter.onCompletion(() -> gone.set(true));
            emitter.onTimeout(() -> gone.set(true));
            emitter.onError(e -> gone.set(true));
        }

        @Override
        public void routed(String modelKey, UUID correlationId) throws IOException {
            emitter.send(SseEmitter.event().name("routed")
                    .data(Map.of("correlationId", correlationId, "model", modelKey), MediaType.APPLICATION_JSON));
        }

        @Override
        public void token(String text) throws IOException {
            emitter.send(SseEmitter.event().name("token").data(Map.of("text", text), MediaType.APPLICATION_JSON));
        }

        @Override
        public void heartbeat() throws IOException {
            emitter.send(SseEmitter.event().comment("keep-alive"));
        }

        @Override
        public boolean clientGone() {
            return gone.get();
        }

        /** The last event, after the ledger row is written. Nothing is sent to a client that has left. */
        void last(StreamOutcome outcome) {
            if (gone.get() || outcome.end() == com.explore.aigateway.core.stream.StreamEnd.CLIENT_DISCONNECTED) {
                return;
            }
            ChatResponse.Usage usage = outcome.usage() == null ? null
                    : new ChatResponse.Usage(outcome.usage().inputTokens(), outcome.usage().outputTokens(),
                    outcome.usage().source().name());
            try {
                if (outcome.error() == null) {
                    emitter.send(SseEmitter.event().name("completed").data(
                            new Completed(outcome.ledgerId(), outcome.correlationId(), outcome.status(), usage,
                                    outcome.dataSensitivity(), outcome.firstTokenMs()),
                            MediaType.APPLICATION_JSON));
                } else {
                    emitter.send(SseEmitter.event().name("error").data(
                            new Failed(outcome.error().code(), outcome.error().message(), outcome.ledgerId(),
                                    outcome.correlationId(), outcome.status(), usage,
                                    outcome.dataSensitivity(), outcome.firstTokenMs()), MediaType.APPLICATION_JSON));
                }
            } catch (IOException clientLeftAtTheEnd) {
                // The row is written and the settlement is done; only the courtesy of the last event is lost.
            }
        }
    }
}
