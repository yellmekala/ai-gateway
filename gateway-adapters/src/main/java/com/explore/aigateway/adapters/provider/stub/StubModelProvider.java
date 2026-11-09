package com.explore.aigateway.adapters.provider.stub;

import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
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
        return EnumSet.of(Capability.CHAT, Capability.STREAMING);
    }

    @Override
    public CompletionResult complete(NormalizedCompletionRequest request) {
        injectedDelay(request);
        injectedFailure(request).ifPresent(mode -> {
            throw new StubProviderException(mode);
        });
        int inputTokens = request.messages().stream().mapToInt(m -> words(m.content())).sum();
        String output = "Stub response for a " + request.taskClass().name().toLowerCase()
                + " request with " + request.messages().size() + " message(s).";
        return new CompletionResult(output, FinishReason.STOP,
                new UsageReport(inputTokens, words(output), 0, UsageSource.PROVIDER_REPORTED),
                "stub-" + UUID.randomUUID(), ExecutionCertainty.EXECUTED);
    }

    @Override
    public void stream(NormalizedCompletionRequest request, StreamListener listener) {
        try {
            CompletionResult result = complete(request);
            for (String word : result.output().split(" ")) {
                listener.onChunk(word + " ");
            }
            listener.onComplete(result);
        } catch (RuntimeException e) {
            listener.onError(e);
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
