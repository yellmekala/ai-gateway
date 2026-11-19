// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.stub;

import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.ToolCall;
import com.explore.aigateway.core.invocation.UsageReport;
import com.explore.aigateway.core.invocation.UsageSource;
import com.explore.aigateway.core.provider.Capability;
import com.explore.aigateway.core.provider.FailureClassification;
import com.explore.aigateway.core.provider.FailureClassifier;
import com.explore.aigateway.core.provider.ModelProvider;
import com.explore.aigateway.core.provider.ProviderFailure;
import com.explore.aigateway.core.provider.ProviderId;
import com.explore.aigateway.core.provider.StreamListener;

import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Deterministic provider for local runs and tests. No network, no spend.
 * <p>
 * The output is a fixed sentence about the request's shape, not an echo of its content, so a test
 * that asserts on output never accidentally asserts on prompt text. Usage is a whitespace word
 * count and is reported as {@code PROVIDER_REPORTED} because, for this provider, it is.
 * <p>
 * Failure injection exists because every failure branch must be exercisable end to end without a
 * real provider. A user message that starts with {@code [[stub:fail=MODE]]} makes the call fail in
 * that mode; {@code [[stub:fail=MODE:model-key]]} fails only when that model is called. It is
 * honoured only by this class, which is never wired when a real provider profile
 * is active.
 */
public class StubModelProvider implements ModelProvider {

    public static final String MODEL_KEY = "stub-echo";
    static final String FAIL_DIRECTIVE = "[[stub:fail=";
    /** {@code [[stub:delay=MS]]} anywhere in a user message holds the call for MS milliseconds (max 10s). */
    static final String DELAY_DIRECTIVE = "[[stub:delay=";

    public enum FailureMode {
        /** Connection refused before any bytes left: safe to retry. */
        NOT_SENT,
        /** Provider answered 429. */
        RETRYABLE,
        /** Provider answered with something that does not fit the contract. */
        CONTRACT,
        /** Read timeout after the request was sent. The provider may have run it. */
        UNKNOWN
    }

    /** Raised by the stub; carries the injected mode so {@link #classify} can map it. */
    public static final class StubProviderException extends RuntimeException {
        private final FailureMode mode;

        StubProviderException(FailureMode mode) {
            super("stub provider failure: " + mode);
            this.mode = mode;
        }

        public FailureMode mode() {
            return mode;
        }
    }

    @Override
    public ProviderId id() {
        return ProviderId.STUB;
    }

    @Override
    public Set<Capability> capabilities(String modelKey) {
        return EnumSet.of(Capability.CHAT, Capability.STREAMING, Capability.TOOL_CALLING);
    }

    @Override
    public CompletionResult complete(NormalizedCompletionRequest request) {
        injectedDelay(request);
        injectedFailure(request).ifPresent(mode -> {
            throw new StubProviderException(mode);
        });
        int inputTokens = request.messages().stream().mapToInt(m -> words(m.content())).sum();
        if (request.offersTools()) {
            Optional<CompletionResult> scripted = scriptedToolCall(request, inputTokens);
            if (scripted.isPresent()) {
                return scripted.get();
            }
        }
        // [[stub:reply=TEXT]] in a user message makes TEXT the whole answer (Phase 14.1: a scripted judge).
        String output = directive(request, "reply").orElse("Stub response for a "
                + request.taskClass().name().toLowerCase() + " request with " + request.messages().size()
                + " message(s).");
        return new CompletionResult(output, FinishReason.STOP,
                new UsageReport(inputTokens, words(output), 0, UsageSource.PROVIDER_REPORTED),
                "stub-" + UUID.randomUUID(), ExecutionCertainty.EXECUTED);
    }

    /**
     * A stream is the canned sentence one word at a time, or, with {@code [[stub:chunks=N]]}, N chunks of
     * {@code tokI}. Directives, all honoured only here and only in a user message:
     * <ul>
     *   <li>{@code [[stub:chunkdelay=MS]]} waits MS milliseconds (max 10s) before each chunk, so a test can
     *       disconnect mid-stream;</li>
     *   <li>{@code [[stub:usage=none]]} reports no usage at all; {@code [[stub:usage=early]]} reports it
     *       with the first chunk instead of the last;</li>
     *   <li>{@code [[stub:cutafter=K]]} fails like a read timeout after K chunks;</li>
     *   <li>{@code [[stub:chunktext=WORD]]} makes every chunk that word, so a test can plant a marker in the
     *       <em>output</em> and prove it appears nowhere but the client's stream;</li>
     *   <li>{@code [[stub:fail=MODE]]} fails before the first chunk, as for a non-streamed call.</li>
     * </ul>
     * The stub reads {@link StreamListener#cancelled()} between chunks, which is how it honours a cancel.
     */
    @Override
    public void stream(NormalizedCompletionRequest request, StreamListener listener) {
        try {
            injectedFailure(request).ifPresent(mode -> {
                throw new StubProviderException(mode);
            });
            int inputTokens = request.messages().stream().mapToInt(m -> words(m.content())).sum();
            java.util.List<String> chunks = new java.util.ArrayList<>();
            int count = intDirective(request, "chunks", -1);
            if (count < 0) {
                String canned = "Stub response for a " + request.taskClass().name().toLowerCase()
                        + " request with " + request.messages().size() + " message(s).";
                for (String word : canned.split(" ")) {
                    chunks.add(word + " ");
                }
            } else {
                String fixed = directive(request, "chunktext").orElse(null);
                for (int i = 0; i < Math.min(count, 100_000); i++) {
                    chunks.add(fixed != null ? fixed + " " : "tok" + i + " ");
                }
            }
            long delay = Math.min(10_000, intDirective(request, "chunkdelay", 0));
            int cutAfter = intDirective(request, "cutafter", -1);
            String usageMode = directive(request, "usage").orElse("end");
            UsageReport usage = usageMode.equals("none") ? null
                    : new UsageReport(inputTokens, chunks.size(), 0, UsageSource.PROVIDER_REPORTED);
            for (int i = 0; i < chunks.size(); i++) {
                if (listener.cancelled()) {
                    return;
                }
                if (i == cutAfter) {
                    throw new StubProviderException(FailureMode.UNKNOWN);
                }
                if (delay > 0) {
                    Thread.sleep(delay);
                }
                listener.onChunk(chunks.get(i));
                if (i == 0 && usage != null && usageMode.equals("early")) {
                    listener.onUsage(usage);
                }
            }
            if (listener.cancelled()) {
                return;
            }
            if (usage != null && !usageMode.equals("early")) {
                listener.onUsage(usage);
            }
            listener.onComplete(new CompletionResult("", FinishReason.STOP, usage, "stub-" + UUID.randomUUID(),
                    ExecutionCertainty.EXECUTED));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            if (!listener.cancelled()) {
                listener.onError(e);
            }
        }
    }

    /**
     * D1.3.1: scripted tool calls, so the whole tool round trip runs without a model. Directives, honoured only here
     * and only in a USER message (so a TOOL result can never steer the stub):
     * <ul>
     *   <li>{@code [[stub:toolcall=a,b]]} asks for tool {@code a} first, then, once the conversation holds one TOOL
     *       result, tool {@code b}, then answers in text. Without the directive the stub asks for the first offered
     *       tool once, then answers;</li>
     *   <li>{@code [[stub:toolargs=TEXT]]} makes each call's arguments {@code {"q":"TEXT"}}, so a test can plant a
     *       marker in tool arguments the model produced; otherwise they are {@code {"step":N}};</li>
     *   <li>{@code [[stub:toolparallel=N]]} asks for the next tool N times in one answer (ids {@code call_K_I}).</li>
     * </ul>
     * Call ids are {@code call_K} where K counts the TOOL results already in the conversation plus one.
     */
    private static Optional<CompletionResult> scriptedToolCall(NormalizedCompletionRequest request, int inputTokens) {
        long answered = request.messages().stream().filter(m -> m.role() == MessageRole.TOOL).count();
        java.util.List<String> script = directive(request, "toolcall")
                .map(v -> java.util.List.of(v.split(",")))
                .orElse(java.util.List.of(request.tools().get(0).name()));
        if (answered >= script.size()) {
            return Optional.empty();
        }
        String name = script.get((int) answered).strip();
        String arguments = directive(request, "toolargs")
                .map(v -> "{\"q\":\"" + v.replace("\\", "").replace("\"", "") + "\"}")
                .orElse("{\"step\":" + (answered + 1) + "}");
        int parallel = Math.max(1, Math.min(16, intDirective(request, "toolparallel", 1)));
        java.util.List<ToolCall> calls = new java.util.ArrayList<>();
        for (int i = 0; i < parallel; i++) {
            String id = "call_" + (answered + 1) + (parallel > 1 ? "_" + (i + 1) : "");
            calls.add(new ToolCall(id, name, arguments));
        }
        return Optional.of(new CompletionResult("", FinishReason.TOOL_CALLS,
                new UsageReport(inputTokens, 5 * parallel, 0, UsageSource.PROVIDER_REPORTED),
                "stub-" + UUID.randomUUID(), ExecutionCertainty.EXECUTED, calls));
    }

    private static Optional<String> directive(NormalizedCompletionRequest request, String name) {
        String marker = "[[stub:" + name + "=";
        for (Message message : request.messages()) {
            int at = message.role() == MessageRole.USER ? message.content().indexOf(marker) : -1;
            if (at >= 0) {
                int end = message.content().indexOf("]]", at);
                if (end > at) {
                    return Optional.of(message.content().substring(at + marker.length(), end));
                }
            }
        }
        return Optional.empty();
    }

    private static int intDirective(NormalizedCompletionRequest request, String name, int fallback) {
        try {
            return directive(request, name).map(Integer::parseInt).orElse(fallback);
        } catch (NumberFormatException malformed) {
            return fallback;
        }
    }

    /**
     * Each injected mode is translated to the transport-neutral failure a real adapter would see, then
     * classified by the same policy every adapter uses. The stub has no classification rules of its own.
     */
    @Override
    public FailureClassification classify(Throwable failure, ExecutionCertainty certainty) {
        ProviderFailure translated = failure instanceof StubProviderException stub
                ? switch (stub.mode()) {
                    case NOT_SENT -> new ProviderFailure.ConnectionFailed("stub: connection refused");
                    case RETRYABLE -> new ProviderFailure.HttpStatus(429, "stub_rate_limit");
                    case CONTRACT -> new ProviderFailure.MalformedResponse("stub: malformed response");
                    case UNKNOWN -> new ProviderFailure.TimedOutAfterSend("stub: read timeout after send");
                }
                : new ProviderFailure.Unrecognised(failure.getClass().getSimpleName());
        return FailureClassifier.classify(translated, certainty);
    }

    private static Optional<FailureMode> injectedFailure(NormalizedCompletionRequest request) {
        for (Message message : request.messages()) {
            if (message.role() == MessageRole.USER && message.content().startsWith(FAIL_DIRECTIVE)) {
                int end = message.content().indexOf("]]");
                if (end > FAIL_DIRECTIVE.length()) {
                    String spec = message.content().substring(FAIL_DIRECTIVE.length(), end);
                    int colon = spec.indexOf(':');
                    String mode = colon < 0 ? spec : spec.substring(0, colon);
                    if (colon >= 0 && !spec.substring(colon + 1).equals(request.modelKey())) {
                        return Optional.empty();
                    }
                    try {
                        return Optional.of(FailureMode.valueOf(mode));
                    } catch (IllegalArgumentException ignored) {
                        return Optional.empty();
                    }
                }
            }
        }
        return Optional.empty();
    }

    private static void injectedDelay(NormalizedCompletionRequest request) {
        for (Message message : request.messages()) {
            int at = message.role() == MessageRole.USER ? message.content().indexOf(DELAY_DIRECTIVE) : -1;
            if (at < 0) {
                continue;
            }
            int end = message.content().indexOf("]]", at);
            try {
                long ms = Math.min(10_000, Long.parseLong(message.content().substring(at + DELAY_DIRECTIVE.length(), end)));
                Thread.sleep(ms);
            } catch (NumberFormatException | IndexOutOfBoundsException ignored) {
                // A malformed directive is ignored, like an unknown failure mode.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return;
        }
    }

    private static int words(String text) {
        String trimmed = text.strip();
        return trimmed.isEmpty() ? 0 : trimmed.split("\\s+").length;
    }
}
