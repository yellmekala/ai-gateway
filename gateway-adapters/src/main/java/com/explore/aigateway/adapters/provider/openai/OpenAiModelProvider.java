// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.openai;

import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.ToolCall;
import com.explore.aigateway.core.invocation.UsageReport;
import com.explore.aigateway.core.invocation.UsageSource;
import com.explore.aigateway.core.provider.Capability;
import com.explore.aigateway.core.provider.FailureClassification;
import com.explore.aigateway.core.provider.FailureClassifier;
import com.explore.aigateway.core.provider.ModelProvider;
import com.explore.aigateway.core.provider.ProviderId;
import com.explore.aigateway.core.provider.StreamListener;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.openai.api.OpenAiApi.ChatCompletion;
import org.springframework.ai.openai.api.OpenAiApi.ChatCompletionMessage;
import org.springframework.ai.openai.api.OpenAiApi.ChatCompletionMessage.Role;
import org.springframework.ai.openai.api.OpenAiApi.ChatCompletionRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.math.BigDecimal;
import com.explore.aigateway.adapters.egress.EgressHttpClients;
import java.net.http.HttpClient;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * OpenAI chat completions, through Spring AI's low-level {@link OpenAiApi} client.
 * <p>
 * Why not {@code OpenAiChatModel}, the usual entry point (ADR-15, Phase 3):
 * <ul>
 *   <li>its default {@code RetryTemplate} makes up to 10 attempts on {@code ResourceAccessException},
 *       and a read timeout after the request was sent is a {@code ResourceAccessException}. Used as
 *       shipped, it would re-send exactly the calls ADR-12 says must never be re-sent;</li>
 *   <li>it logs the whole prompt at WARN when a response has no choices;</li>
 *   <li>it runs a tool-execution loop driven by the response. This gateway never runs a tool: since D1.3.1
 *       (ADR-24) it forwards the caller's tools and returns the model's tool calls, and calling the API directly
 *       keeps that loop absent rather than merely unused.</li>
 * </ul>
 * The adapter therefore owns three things: the HTTP client (JDK, explicit connect and read timeouts,
 * no retry anywhere beneath it), the error handler (status and error code only, never the body), and
 * the translation to and from the normalized contract. Retry is the executor's decision, made from
 * {@link #classify}.
 * <p>
 * Requests are sent with {@code store=false}: the provider is asked not to retain the completion for
 * its own dashboards. Streaming (Phase 7) reads the event stream directly, see {@link OpenAiStreamReader}.
 */
public class OpenAiModelProvider implements ModelProvider {

    private final OpenAiApi api;
    private final OpenAiSettings settings;
    private final java.net.http.HttpClient streamClient;

    public OpenAiModelProvider(OpenAiSettings settings) {
        this.api = buildApi(settings);
        this.settings = settings;
        // The same egress rules as the non-streaming client: HTTP/1.1, no redirects, hostname verification.
        this.streamClient = EgressHttpClients.create(settings.connectTimeout());
    }

    /** Shared with the embedding client: same timeouts, same error handler, never the app's mapper. */
    static OpenAiApi buildApi(OpenAiSettings settings) {
        // HTTP/1.1, no redirects, hostname verification stated: see EgressHttpClients.
        HttpClient httpClient = EgressHttpClients.create(settings.connectTimeout());
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(settings.readTimeout());
        // A fresh builder, not the application's: the app's ObjectMapper refuses unknown JSON fields,
        // and providers add response fields without notice.
        return OpenAiApi.builder()
                .baseUrl(settings.baseUrl())
                .apiKey(settings.apiKey())
                .restClientBuilder(RestClient.builder().requestFactory(requestFactory))
                .webClientBuilder(WebClient.builder())
                .responseErrorHandler(new OpenAiErrorHandler())
                .build();
    }

    @Override
    public ProviderId id() {
        return ProviderId.OPENAI;
    }

    @Override
    public Set<Capability> capabilities(String modelKey) {
        return EnumSet.of(Capability.CHAT, Capability.STREAMING, Capability.TOOL_CALLING);
    }

    @Override
    public CompletionResult complete(NormalizedCompletionRequest request) {
        ChatCompletionRequest body = toProvider(request);
        ResponseEntity<ChatCompletion> entity = api.chatCompletionEntity(body);
        return fromProvider(entity.getBody(), request.offersTools());
    }

    @Override
    public void stream(NormalizedCompletionRequest request, StreamListener listener) {
        try {
            String json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(toProvider(request, true));
            java.net.http.HttpRequest http = java.net.http.HttpRequest.newBuilder(
                            java.net.URI.create(settings.baseUrl() + "/v1/chat/completions"))
                    .timeout(settings.readTimeout())
                    .header("Authorization", "Bearer " + settings.apiKey())
                    .header("Content-Type", "application/json")
                    .header("Accept", "text/event-stream")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(json))
                    .build();
            java.net.http.HttpResponse<java.io.InputStream> response = streamClient.send(http,
                    java.net.http.HttpResponse.BodyHandlers.ofInputStream());
            OpenAiStreamReader.read(response, settings.readTimeout(), listener);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            if (!listener.cancelled()) {
                listener.onError(interrupted);
            }
        } catch (Exception failure) {
            // Nothing was read yet: connect, TLS, a response-header timeout, or a request that could not be built.
            if (!listener.cancelled()) {
                listener.onError(failure);
            }
        }
    }

    @Override
    public FailureClassification classify(Throwable failure, ExecutionCertainty certainty) {
        return FailureClassifier.classify(OpenAiFailureTranslator.translate(failure), certainty);
    }

    static ChatCompletionRequest toProvider(NormalizedCompletionRequest request) {
        return toProvider(request, false);
    }

    static ChatCompletionRequest toProvider(NormalizedCompletionRequest request, boolean stream) {
        List<ChatCompletionMessage> messages = request.messages().stream().map(OpenAiModelProvider::message).toList();
        GenerationSettings s = request.settings();
        List<String> stop = s.stopSequences().isEmpty() ? null : s.stopSequences();
        // The canonical constructor, named argument by argument. Spring AI offers no builder for the
        // wire record; if its shape changes, this stops compiling, which is the right failure.
        return new ChatCompletionRequest(
                messages,
                request.providerModelId(),
                Boolean.FALSE,              // store: do not retain on the provider side
                null,                       // metadata
                null,                       // frequency_penalty
                null,                       // logit_bias
                null,                       // logprobs
                null,                       // top_logprobs
                null,                       // max_tokens (legacy)
                s.maxOutputTokens(),        // max_completion_tokens
                null,                       // n: always one choice
                null,                       // modalities
                null,                       // audio
                null,                       // presence_penalty
                null,                       // response_format
                seed(s.seed()),
                null,                       // service_tier
                stop,
                stream,                     // stream
                stream ? ChatCompletionRequest.StreamOptions.INCLUDE_USAGE : null, // usage arrives in the last chunk
                decimal(s.temperature()),
                decimal(s.topP()),
                tools(request),             // tools: the caller's, forwarded (D1.3.1); never run here
                null,                       // tool_choice: the provider default, "auto" when tools are offered
                null,                       // parallel_tool_calls: the provider default
                null,                       // user
                null,                       // reasoning_effort
                null,                       // web_search_options
                null,                       // verbosity
                null,                       // prompt_cache_key
                null,                       // safety_identifier
                null);                      // extra_body
    }

    /** A call that offered no tools: tool calls in the answer are a contract failure. */
    static CompletionResult fromProvider(ChatCompletion completion) {
        return fromProvider(completion, false);
    }

    static CompletionResult fromProvider(ChatCompletion completion, boolean toolsOffered) {
        if (completion == null) {
            throw new ProviderResponseException("empty response body");
        }
        if (completion.choices() == null || completion.choices().isEmpty()) {
            throw new ProviderResponseException("no choices");
        }
        ChatCompletion.Choice choice = completion.choices().get(0);
        String text;
        try {
            text = choice.message() == null ? null : choice.message().content();
        } catch (IllegalStateException nonText) {
            throw new ProviderResponseException("non-text content");
        }
        List<ToolCall> calls = toolCalls(choice.message());
        if (!calls.isEmpty() && !toolsOffered) {
            throw new ProviderResponseException("tool calls without tools");
        }
        if (!calls.isEmpty()) {
            // A tool-call answer may have no text. The finish reason is TOOL_CALLS whatever the provider labelled it:
            // the caller branches on it, and calls without that label would be missed.
            return new CompletionResult(text == null ? "" : text, FinishReason.TOOL_CALLS, usage(completion.usage()),
                    completion.id(), ExecutionCertainty.EXECUTED, calls);
        }
        if (text == null) {
            throw new ProviderResponseException("no text in the first choice");
        }
        FinishReason reason = finishReason(choice.finishReason());
        if (reason == FinishReason.TOOL_CALLS) {
            throw new ProviderResponseException("tool_calls finish without tool calls");
        }
        return new CompletionResult(text, reason, usage(completion.usage()), completion.id(),
                ExecutionCertainty.EXECUTED);
    }

    /** The caller's tools as OpenAI function tools; null when none, so the field is left out of the request. */
    private static List<OpenAiApi.FunctionTool> tools(NormalizedCompletionRequest request) {
        if (!request.offersTools()) {
            return null;
        }
        return request.tools().stream()
                .map(t -> new OpenAiApi.FunctionTool(new OpenAiApi.FunctionTool.Function(
                        t.description().isEmpty() ? null : t.description(), t.name(), t.parametersJson())))
                .toList();
    }

    private static List<ToolCall> toolCalls(ChatCompletionMessage message) {
        if (message == null || message.toolCalls() == null || message.toolCalls().isEmpty()) {
            return List.of();
        }
        List<ToolCall> calls = new java.util.ArrayList<>();
        for (ChatCompletionMessage.ToolCall call : message.toolCalls()) {
            if (call.id() == null || call.function() == null || call.function().name() == null) {
                throw new ProviderResponseException("tool call without id or name");
            }
            calls.add(new ToolCall(call.id(), call.function().name(),
                    call.function().arguments() == null ? "{}" : call.function().arguments()));
        }
        return calls;
    }

    private static UsageReport usage(OpenAiApi.Usage usage) {
        if (usage == null || usage.promptTokens() == null || usage.completionTokens() == null) {
            return null;
        }
        int prompt = usage.promptTokens();
        Integer cached = usage.promptTokensDetails() == null ? null : usage.promptTokensDetails().cachedTokens();
        int cachedTokens = cached == null ? 0 : Math.min(cached, prompt);
        return new UsageReport(prompt, usage.completionTokens(), cachedTokens, UsageSource.PROVIDER_REPORTED);
    }

    private static FinishReason finishReason(OpenAiApi.ChatCompletionFinishReason reason) {
        if (reason == null) {
            return FinishReason.OTHER;
        }
        return switch (reason) {
            case STOP -> FinishReason.STOP;
            case LENGTH -> FinishReason.LENGTH;
            case CONTENT_FILTER -> FinishReason.CONTENT_FILTER;
            case TOOL_CALLS -> FinishReason.TOOL_CALLS;
            default -> FinishReason.OTHER;
        };
    }

    private static ChatCompletionMessage message(Message m) {
        return switch (m.role()) {
            case SYSTEM -> new ChatCompletionMessage(m.content(), Role.SYSTEM);
            case USER -> new ChatCompletionMessage(m.content(), Role.USER);
            case ASSISTANT -> m.toolCalls().isEmpty()
                    ? new ChatCompletionMessage(m.content(), Role.ASSISTANT)
                    // An assistant turn that asked for tools: content may be empty, which the API wants as null.
                    : new ChatCompletionMessage(m.content().isEmpty() ? null : m.content(), Role.ASSISTANT, null,
                    null, m.toolCalls().stream().map(c -> new ChatCompletionMessage.ToolCall(c.id(), "function",
                    new ChatCompletionMessage.ChatCompletionFunction(c.name(), c.arguments()))).toList(),
                    null, null, null, null);
            case TOOL -> new ChatCompletionMessage(m.content(), Role.TOOL, null, m.toolCallId(), null, null, null,
                    null, null);
        };
    }

    /** Settings are BigDecimal for stable fingerprints; the wire format wants a double, so convert here, at the edge. */
    private static Double decimal(BigDecimal value) {
        return value == null ? null : value.doubleValue();
    }

    private static Integer seed(Long seed) {
        if (seed == null) {
            return null;
        }
        if (seed < Integer.MIN_VALUE || seed > Integer.MAX_VALUE) {
            throw new RequestNotExpressibleException("seed outside the provider's 32-bit range");
        }
        return seed.intValue();
    }
}
