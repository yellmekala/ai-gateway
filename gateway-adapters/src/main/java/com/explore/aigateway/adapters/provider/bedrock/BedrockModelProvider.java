// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.bedrock;

import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.UsageReport;
import com.explore.aigateway.core.invocation.UsageSource;
import com.explore.aigateway.core.provider.Capability;
import com.explore.aigateway.core.provider.FailureClassification;
import com.explore.aigateway.core.provider.FailureClassifier;
import com.explore.aigateway.core.provider.ModelProvider;
import com.explore.aigateway.core.provider.ProviderId;
import com.explore.aigateway.core.provider.StreamListener;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClientBuilder;
import software.amazon.awssdk.services.bedrockruntime.model.ContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ConversationRole;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseRequest;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseResponse;
import software.amazon.awssdk.services.bedrockruntime.model.InferenceConfiguration;
import software.amazon.awssdk.services.bedrockruntime.model.Message;
import software.amazon.awssdk.services.bedrockruntime.model.StopReason;
import software.amazon.awssdk.services.bedrockruntime.model.SystemContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.TokenUsage;
import software.amazon.awssdk.services.bedrockruntime.model.Tool;
import software.amazon.awssdk.services.bedrockruntime.model.ToolConfiguration;
import software.amazon.awssdk.services.bedrockruntime.model.ToolInputSchema;
import software.amazon.awssdk.services.bedrockruntime.model.ToolResultBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ToolResultContentBlock;
import software.amazon.awssdk.services.bedrockruntime.model.ToolSpecification;
import software.amazon.awssdk.services.bedrockruntime.model.ToolUseBlock;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Amazon Bedrock through the Converse API, on the AWS SDK for Java v2 (Phase 11.1, the compatibility spike).
 * <p>
 * The success criterion was set before the second provider existed (ADR-10): an adapter, catalogue and pricing
 * rows, and a pass of the shared {@code ModelProviderContract}. No change to the port or to a caller. What did not
 * fit is recorded under ADR-15 rather than refactored away; the list is in {@code ARCHITECTURE.md}. In short:
 * <ul>
 *   <li><b>The SDK retries by default</b> (standard mode, three attempts, including on I/O errors after the request
 *       was written). The same hazard as Spring AI's {@code RetryTemplate} in Phase 3. The client is built with
 *       {@link AwsRetryStrategy#doNotRetry()}; the executor decides retries from {@link #classify}, and
 *       {@code BedrockNoSdkRetryIT} proves one call is one request.</li>
 *   <li><b>408 means the model ran.</b> See {@link BedrockFailureTranslator}.</li>
 *   <li><b>No seed.</b> Converse has no seed parameter. A request with one is refused before sending, not sent
 *       without it: silently dropping a parameter would change what a fingerprinted request means.</li>
 *   <li><b>Strict turn order.</b> Converse wants user and assistant turns alternating, starting with the user;
 *       system text travels separately. A request that breaks that order is refused before sending.</li>
 *   <li><b>No streaming here.</b> {@code ConverseStream} uses AWS event-stream framing; this spike offers
 *       {@link Capability#CHAT} only, so routing never sends a stream to Bedrock.</li>
 *   <li><b>Token estimate.</b> The catalogue row's encoding is an OpenAI one; Bedrock models' tokenisers are not
 *       published for jtokkit. The estimate gates the reservation only; settlement uses Bedrock's reported usage.</li>
 * </ul>
 * <b>Tool calling (D1.3.1, ADR-24).</b> The caller's tools go in Converse's {@code toolConfig}; an assistant turn's
 * tool calls become {@code toolUse} blocks and each TOOL turn a {@code toolResult} block in a user turn (consecutive
 * results share one user turn, as Converse requires). A {@code tool_use} stop comes back as tool calls. JSON travels
 * as the SDK's {@code Document}; the conversion is here, at the edge. Tests run against a local fake of Converse only
 * ({@code BedrockToolCallingIT}); {@code docs/runbooks/bedrock-tool-calling-live.md} is the pending real-AWS run. A tool is
 * never run here.
 * <p>
 * There is no key in this class. Credentials come from the AWS default chain (task role in the reference deployment).
 */
public class BedrockModelProvider implements ModelProvider {

    private final BedrockRuntimeClient client;

    public BedrockModelProvider(BedrockSettings settings) {
        this(settings, DefaultCredentialsProvider.builder().build());
    }

    public BedrockModelProvider(BedrockSettings settings, AwsCredentialsProvider credentials) {
        this.client = buildClient(settings, credentials, AwsRetryStrategy.doNotRetry());
    }

    /** Package-private so a test can build the client with the SDK's default retry and show what it would do. */
    static BedrockRuntimeClient buildClient(BedrockSettings settings, AwsCredentialsProvider credentials,
                                            software.amazon.awssdk.retries.api.RetryStrategy retry) {
        BedrockRuntimeClientBuilder builder = BedrockRuntimeClient.builder()
                .region(Region.of(settings.region()))
                .credentialsProvider(credentials)
                .httpClient(UrlConnectionHttpClient.builder()
                        .connectionTimeout(settings.connectTimeout())
                        .socketTimeout(settings.readTimeout())
                        .build())
                .overrideConfiguration(ClientOverrideConfiguration.builder().retryStrategy(retry).build());
        if (settings.endpoint() != null) {
            builder.endpointOverride(settings.endpoint());
        }
        return builder.build();
    }

    @Override
    public ProviderId id() {
        return ProviderId.BEDROCK;
    }

    /**
     * Catalogue keys of the Bedrock models that document Converse tool use. Routing decides from the catalogue row
     * (V14 declares {@code TOOL_CALLING} per model); this set keeps the adapter's own answer in step with it, so a
     * Bedrock model added to the catalogue without tool support is never advertised, and never sent, a tool step.
     * Add a key here and in a migration together, after checking the model's Converse tool-use support.
     */
    static final Set<String> TOOL_CAPABLE_MODEL_KEYS = Set.of("bedrock-nova-micro");

    @Override
    public Set<Capability> capabilities(String modelKey) {
        return TOOL_CAPABLE_MODEL_KEYS.contains(modelKey) ? EnumSet.of(Capability.CHAT, Capability.TOOL_CALLING)
                : EnumSet.of(Capability.CHAT);
    }

    @Override
    public CompletionResult complete(NormalizedCompletionRequest request) {
        if (request.offersTools() && !capabilities(request.modelKey()).contains(Capability.TOOL_CALLING)) {
            // Defence in depth behind routing: nothing is sent to a model that is not known to take tools.
            throw new BedrockRequestNotExpressibleException("model " + request.modelKey() + " does not take tools");
        }
        return fromProvider(client.converse(toProvider(request)), request.offersTools());
    }

    @Override
    public void stream(NormalizedCompletionRequest request, StreamListener listener) {
        // Routing does not send a stream here (CHAT only). If something does, it fails before sending.
        listener.onError(new BedrockRequestNotExpressibleException("streaming is not offered by this adapter"));
    }

    @Override
    public FailureClassification classify(Throwable failure, ExecutionCertainty certainty) {
        return FailureClassifier.classify(BedrockFailureTranslator.translate(failure), certainty);
    }

    static ConverseRequest toProvider(NormalizedCompletionRequest request) {
        GenerationSettings s = request.settings();
        if (s.seed() != null) {
            throw new BedrockRequestNotExpressibleException("seed is not supported by Converse");
        }
        List<SystemContentBlock> system = new ArrayList<>();
        List<Message> turns = new ArrayList<>();
        ConversationRole expected = ConversationRole.USER;
        List<com.explore.aigateway.core.invocation.Message> messages = request.messages();
        for (int i = 0; i < messages.size(); i++) {
            com.explore.aigateway.core.invocation.Message m = messages.get(i);
            if (m.role() == MessageRole.SYSTEM) {
                if (!turns.isEmpty()) {
                    throw new BedrockRequestNotExpressibleException("system text after the first turn");
                }
                system.add(SystemContentBlock.fromText(m.content()));
                continue;
            }
            ConversationRole role = m.role() == MessageRole.ASSISTANT ? ConversationRole.ASSISTANT
                    : ConversationRole.USER;
            if (role != expected) {
                throw new BedrockRequestNotExpressibleException("turns must alternate, starting with the user");
            }
            List<ContentBlock> content = new ArrayList<>();
            if (m.role() == MessageRole.TOOL) {
                // Every consecutive TOOL turn answers the same assistant turn: one user turn of tool results.
                while (i < messages.size() && messages.get(i).role() == MessageRole.TOOL) {
                    com.explore.aigateway.core.invocation.Message result = messages.get(i);
                    content.add(ContentBlock.fromToolResult(ToolResultBlock.builder()
                            .toolUseId(result.toolCallId())
                            .content(ToolResultContentBlock.fromText(result.content()))
                            .build()));
                    i++;
                }
                i--;
            } else {
                if (!m.content().isEmpty()) {
                    content.add(ContentBlock.fromText(m.content()));
                }
                for (com.explore.aigateway.core.invocation.ToolCall call : m.toolCalls()) {
                    content.add(ContentBlock.fromToolUse(ToolUseBlock.builder()
                            .toolUseId(call.id())
                            .name(call.name())
                            .input(BedrockDocuments.fromJson(call.arguments()))
                            .build()));
                }
                if (content.isEmpty()) {
                    throw new BedrockRequestNotExpressibleException("a turn with no content");
                }
            }
            turns.add(Message.builder().role(role).content(content).build());
            expected = role == ConversationRole.USER ? ConversationRole.ASSISTANT : ConversationRole.USER;
        }
        if (turns.isEmpty() || expected != ConversationRole.ASSISTANT) {
            throw new BedrockRequestNotExpressibleException("the last turn must be the user's");
        }
        InferenceConfiguration.Builder inference = InferenceConfiguration.builder();
        if (s.maxOutputTokens() != null) {
            inference.maxTokens(s.maxOutputTokens());
        }
        if (s.temperature() != null) {
            inference.temperature(decimal(s.temperature()));
        }
        if (s.topP() != null) {
            inference.topP(decimal(s.topP()));
        }
        if (!s.stopSequences().isEmpty()) {
            inference.stopSequences(s.stopSequences());
        }
        ConverseRequest.Builder converse = ConverseRequest.builder()
                .modelId(request.providerModelId())
                .system(system)
                .messages(turns)
                .inferenceConfig(inference.build());
        if (request.offersTools()) {
            converse.toolConfig(ToolConfiguration.builder()
                    .tools(request.tools().stream().map(BedrockModelProvider::tool).toList())
                    .build());
        }
        return converse.build();
    }

    private static Tool tool(com.explore.aigateway.core.invocation.ToolDefinition definition) {
        ToolSpecification.Builder spec = ToolSpecification.builder()
                .name(definition.name())
                .inputSchema(ToolInputSchema.fromJson(BedrockDocuments.fromJson(definition.parametersJson())));
        if (!definition.description().isEmpty()) {
            spec.description(definition.description());
        }
        return Tool.fromToolSpec(spec.build());
    }

    /** A call that offered no tools: a tool-use answer is a contract failure, as before D1.3.1. */
    static CompletionResult fromProvider(ConverseResponse response) {
        return fromProvider(response, false);
    }

    static CompletionResult fromProvider(ConverseResponse response, boolean toolsOffered) {
        if (response == null || response.output() == null || response.output().message() == null) {
            throw new BedrockResponseException("no output message");
        }
        StopReason stop = response.stopReason();
        if (stop == StopReason.MALFORMED_TOOL_USE) {
            throw new BedrockResponseException("malformed tool use");
        }
        StringBuilder text = new StringBuilder();
        boolean any = false;
        List<com.explore.aigateway.core.invocation.ToolCall> calls = new ArrayList<>();
        for (ContentBlock block : response.output().message().content()) {
            if (block.text() != null) {
                text.append(block.text());
                any = true;
            }
            if (block.toolUse() != null) {
                ToolUseBlock use = block.toolUse();
                if (use.toolUseId() == null || use.name() == null) {
                    throw new BedrockResponseException("tool use without id or name");
                }
                calls.add(new com.explore.aigateway.core.invocation.ToolCall(use.toolUseId(), use.name(),
                        BedrockDocuments.toJson(use.input())));
            }
        }
        if (!toolsOffered && (stop == StopReason.TOOL_USE || !calls.isEmpty())) {
            // No tools were offered; a tool request is not a completion this call can return.
            throw new BedrockResponseException("tool use without tools");
        }
        if (stop == StopReason.TOOL_USE && calls.isEmpty()) {
            throw new BedrockResponseException("tool use stop without a tool use block");
        }
        if (calls.isEmpty() && !any) {
            throw new BedrockResponseException("no text in the output message");
        }
        String ref = response.responseMetadata() == null ? null : response.responseMetadata().requestId();
        if (ref == null || ref.isBlank()) {
            ref = "bedrock-unreferenced";
        }
        if (!calls.isEmpty()) {
            return new CompletionResult(text.toString(), FinishReason.TOOL_CALLS, usage(response.usage()), ref,
                    ExecutionCertainty.EXECUTED, calls);
        }
        return new CompletionResult(text.toString(), finishReason(stop), usage(response.usage()), ref,
                ExecutionCertainty.EXECUTED);
    }

    private static UsageReport usage(TokenUsage usage) {
        if (usage == null || usage.inputTokens() == null || usage.outputTokens() == null) {
            return null;
        }
        int input = usage.inputTokens();
        Integer cached = usage.cacheReadInputTokens();
        int cachedTokens = cached == null ? 0 : Math.min(cached, input);
        return new UsageReport(input, usage.outputTokens(), cachedTokens, UsageSource.PROVIDER_REPORTED);
    }

    private static FinishReason finishReason(StopReason reason) {
        if (reason == null) {
            return FinishReason.OTHER;
        }
        return switch (reason) {
            case END_TURN, STOP_SEQUENCE -> FinishReason.STOP;
            case MAX_TOKENS, MODEL_CONTEXT_WINDOW_EXCEEDED -> FinishReason.LENGTH;
            case GUARDRAIL_INTERVENED, CONTENT_FILTERED -> FinishReason.CONTENT_FILTER;
            default -> FinishReason.OTHER;
        };
    }

    /** Settings are BigDecimal for stable fingerprints; Converse wants a float, so convert here, at the edge. */
    private static Float decimal(BigDecimal value) {
        return value.floatValue();
    }
}
