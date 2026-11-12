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

    @Override
    public Set<Capability> capabilities(String modelKey) {
        return EnumSet.of(Capability.CHAT);
    }

    @Override
    public CompletionResult complete(NormalizedCompletionRequest request) {
        return fromProvider(client.converse(toProvider(request)));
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
        for (com.explore.aigateway.core.invocation.Message m : request.messages()) {
            if (m.role() == MessageRole.SYSTEM) {
                if (!turns.isEmpty()) {
                    throw new BedrockRequestNotExpressibleException("system text after the first turn");
                }
                system.add(SystemContentBlock.fromText(m.content()));
                continue;
            }
            ConversationRole role = m.role() == MessageRole.USER ? ConversationRole.USER : ConversationRole.ASSISTANT;
            if (role != expected) {
                throw new BedrockRequestNotExpressibleException("turns must alternate, starting with the user");
            }
            turns.add(Message.builder().role(role).content(ContentBlock.fromText(m.content())).build());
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
        return ConverseRequest.builder()
                .modelId(request.providerModelId())
                .system(system)
                .messages(turns)
                .inferenceConfig(inference.build())
                .build();
    }

    static CompletionResult fromProvider(ConverseResponse response) {
        if (response == null || response.output() == null || response.output().message() == null) {
            throw new BedrockResponseException("no output message");
        }
        StopReason stop = response.stopReason();
        if (stop == StopReason.TOOL_USE || stop == StopReason.MALFORMED_TOOL_USE) {
            // No tools are ever offered; a tool request is not a completion this gateway can return.
            throw new BedrockResponseException("tool use without tools");
        }
        StringBuilder text = new StringBuilder();
        boolean any = false;
        for (ContentBlock block : response.output().message().content()) {
            if (block.text() != null) {
                text.append(block.text());
                any = true;
            }
        }
        if (!any) {
            throw new BedrockResponseException("no text in the output message");
        }
        String ref = response.responseMetadata() == null ? null : response.responseMetadata().requestId();
        if (ref == null || ref.isBlank()) {
            ref = "bedrock-unreferenced";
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
