// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.bedrock;

import com.explore.aigateway.adapters.provider.ModelProviderContract;
import com.explore.aigateway.core.invocation.CompletionResult;
import com.explore.aigateway.core.invocation.ExecutionCertainty;
import com.explore.aigateway.core.invocation.FinishReason;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.InvocationStatus;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.provider.Capability;
import com.explore.aigateway.core.provider.FailureClassification;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.model.ConverseRequest;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.ServerSocket;
import java.net.URI;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 11.1: the Bedrock adapter against a local fake of the Converse endpoint, through the real AWS SDK client
 * (signing, JSON protocol, error unmarshalling). No AWS account, no network, no spend; runs in CI.
 * <p>
 * The shared {@link ModelProviderContract} is the success criterion fixed in Phase 3 (ADR-10). The tests below it
 * pin the places where Bedrock differs, each of which is an ADR-15 entry.
 */
@DisplayName("Bedrock adapter: provider contract (plan 11.1)")
class BedrockContractIT extends ModelProviderContract {

    private static final FakeBedrockServer SERVER = new FakeBedrockServer();
    private static final Duration READ_TIMEOUT = Duration.ofMillis(500);
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Test credentials, shaped like AWS's documented example pair. Not a real key. */
    private static final StaticCredentialsProvider FAKE_CREDENTIALS = StaticCredentialsProvider.create(
            AwsBasicCredentials.create("AKIAIOSFODNN7EXAMPLE", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY"));

    private final BedrockModelProvider provider = provider(SERVER.endpoint());

    private static BedrockModelProvider provider(URI endpoint) {
        return new BedrockModelProvider(settings(endpoint), FAKE_CREDENTIALS);
    }

    private static BedrockSettings settings(URI endpoint) {
        return new BedrockSettings("us-east-1", endpoint, Duration.ofMillis(200), READ_TIMEOUT);
    }

    private static NormalizedCompletionRequest request(String content, GenerationSettings settings) {
        return request(List.of(new Message(MessageRole.SYSTEM, "Be brief."), new Message(MessageRole.USER, content)),
                settings);
    }

    private static NormalizedCompletionRequest request(List<Message> messages, GenerationSettings settings) {
        return new NormalizedCompletionRequest(TaskClass.SUMMARY, "bedrock-nova-micro", "amazon.nova-micro-v1:0",
                null, null, null, messages, settings);
    }

    @AfterAll
    static void stop() {
        SERVER.close();
    }

    @BeforeEach
    void reset() {
        SERVER.reset();
    }

    @Override
    protected Call success(String content) {
        SERVER.always(FakeBedrockServer.ok("a short summary", 21, 4, 0));
        return new Call(provider, request(content, null));
    }

    @Override
    protected Call failing(Scenario scenario, String content) {
        return switch (scenario) {
            case NOT_SENT -> new Call(provider(URI.create("http://127.0.0.1:" + closedPort())), request(content, null));
            case RATE_LIMITED -> {
                SERVER.always(FakeBedrockServer.error(429, "ThrottlingException", "Too many requests"));
                yield new Call(provider, request(content, null));
            }
            case MALFORMED -> {
                SERVER.always(FakeBedrockServer.fixtureBody("converse-empty-content.json", ""));
                yield new Call(provider, request(content, null));
            }
            case TIMEOUT_AFTER_SEND -> {
                SERVER.always(FakeBedrockServer.slow(READ_TIMEOUT.toMillis() * 4));
                yield new Call(provider, request(content, null));
            }
        };
    }

    @Test
    @DisplayName("the wire request: model id in the path, system separate, inference settings mapped, SigV4 signed")
    void wireRequest() throws IOException {
        SERVER.always(FakeBedrockServer.ok("ok", 5, 1, 0));
        provider.complete(request("hello", new GenerationSettings(new BigDecimal("0.2"), new BigDecimal("0.9"), 64,
                List.of("END"), null)));

        FakeBedrockServer.Received sent = SERVER.requests().get(0);
        assertTrue(sent.path().startsWith("/model/amazon.nova-micro-v1"), "the provider's id, not the gateway's key: "
                + sent.path());
        assertTrue(sent.path().endsWith("/converse"));
        JsonNode body = JSON.readTree(sent.body());
        assertEquals("Be brief.", body.at("/system/0/text").asText(), "system text travels separately");
        assertEquals(1, body.get("messages").size());
        assertEquals("user", body.at("/messages/0/role").asText());
        assertEquals(64, body.at("/inferenceConfig/maxTokens").asInt());
        assertEquals(0.2, body.at("/inferenceConfig/temperature").asDouble(), 1e-6);
        assertEquals(0.9, body.at("/inferenceConfig/topP").asDouble(), 1e-6);
        assertEquals("END", body.at("/inferenceConfig/stopSequences/0").asText());
        assertFalse(body.has("toolConfig"), "a call that offers no tools sends no toolConfig (D1.3.1)");
        String auth = String.join(",", sent.headers().getOrDefault("Authorization", List.of("")));
        assertTrue(auth.startsWith("AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/"), "signed by the SDK");
        assertTrue(auth.contains("/us-east-1/bedrock/aws4_request"));
        assertFalse(auth.contains("wJalrXUtnFEMI"), "the secret signs; it is never sent");
    }

    @Test
    @DisplayName("usage, cached input as a subset, the request id as the reference; unknown fields ignored")
    void usageAndReference() {
        SERVER.always(FakeBedrockServer.ok("ok", 1200, 30, 1024));
        CompletionResult r = provider.complete(request("hello", null));
        assertEquals(1200, r.usage().inputTokens());
        assertEquals(1024, r.usage().cachedInputTokens());
        assertEquals(30, r.usage().outputTokens());
        assertTrue(r.providerRequestRef().startsWith("req-"));
        assertEquals(FinishReason.STOP, r.finishReason());
    }

    @Test
    @DisplayName("max_tokens without usage: LENGTH and null usage, not invented numbers")
    void missingUsage() {
        SERVER.always(FakeBedrockServer.fixtureBody("converse-max-tokens-no-usage.json", "cut short"));
        CompletionResult r = provider.complete(request("hello", null));
        assertNull(r.usage());
        assertEquals(FinishReason.LENGTH, r.finishReason());
    }

    @Test
    @DisplayName("a tool-use answer to a call that offered no tools is a contract failure (D1.3.1 keeps this)")
    void toolUseIsMalformed() {
        SERVER.always(FakeBedrockServer.fixtureBody("converse-tool-use.json", ""));
        RuntimeException e = assertThrows(RuntimeException.class, () -> provider.complete(request("x", null)));
        assertEquals(InvocationStatus.PROVIDER_CONTRACT_FAILURE,
                provider.classify(e, ExecutionCertainty.UNKNOWN).status());
    }

    @Test
    @DisplayName("ADR-15: the SDK's default retry re-sends; the adapter's client sends once")
    void noHiddenRetry() {
        SERVER.always(FakeBedrockServer.error(503, "ServiceUnavailableException", "busy"));
        assertThrows(RuntimeException.class, () -> provider.complete(request("hello", null)));
        assertEquals(1, SERVER.requestCount(), "retry is the executor's decision, not the client's");

        SERVER.reset();
        SERVER.always(FakeBedrockServer.slow(READ_TIMEOUT.toMillis() * 4));
        assertThrows(RuntimeException.class, () -> provider.complete(request("hello", null)));
        assertEquals(1, SERVER.requestCount(), "a timeout after send is not re-sent beneath the adapter");

        // The hazard the adapter turns off: the same client with the SDK's default strategy.
        SERVER.reset();
        SERVER.always(FakeBedrockServer.error(503, "ServiceUnavailableException", "busy"));
        try (BedrockRuntimeClient defaults = BedrockModelProvider.buildClient(settings(SERVER.endpoint()),
                FAKE_CREDENTIALS, AwsRetryStrategy.defaultRetryStrategy())) {
            ConverseRequest req = BedrockModelProvider.toProvider(request("hello", null));
            assertThrows(RuntimeException.class, () -> defaults.converse(req));
        }
        assertTrue(SERVER.requestCount() > 1, "the SDK as shipped sends again: " + SERVER.requestCount());
    }

    @Test
    @DisplayName("ADR-15: Bedrock's 408 ModelTimeoutException means the model ran, so it is unknown, never retried")
    void modelTimeoutIsAfterSend() {
        SERVER.always(FakeBedrockServer.error(408, "ModelTimeoutException", "took too long"));
        RuntimeException e = assertThrows(RuntimeException.class, () -> provider.complete(request("x", null)));
        FailureClassification c = provider.classify(e, ExecutionCertainty.UNKNOWN);
        assertEquals(InvocationStatus.UNKNOWN_OUTCOME, c.status());
        assertFalse(c.retryPermitted());
    }

    @Test
    @DisplayName("an error message that quotes the request does not reach the exception or the reason; the code does")
    void errorBodyIsNotPropagated() {
        SERVER.always(FakeBedrockServer.error(400, "ValidationException", "bad input: " + MARKER));
        RuntimeException e = assertThrows(RuntimeException.class, () -> provider.complete(request("hello", null)));
        FailureClassification c = provider.classify(e, ExecutionCertainty.UNKNOWN);

        assertFalse(c.reason().contains(MARKER));
        assertTrue(c.reason().contains("ValidationException"), "the code is kept: it explains the failure");
        assertEquals(InvocationStatus.PROVIDER_CONTRACT_FAILURE, c.status());
        assertEquals(ExecutionCertainty.NOT_EXECUTED, c.certainty());
    }

    @Test
    @DisplayName("an access-denied model is a rejection, not a retry")
    void accessDenied() {
        SERVER.always(FakeBedrockServer.error(403, "AccessDeniedException", "no model access"));
        RuntimeException e = assertThrows(RuntimeException.class, () -> provider.complete(request("x", null)));
        FailureClassification c = provider.classify(e, ExecutionCertainty.UNKNOWN);
        assertEquals(InvocationStatus.PROVIDER_CONTRACT_FAILURE, c.status());
        assertFalse(c.retryPermitted());
    }

    @Test
    @DisplayName("a seed, or turns out of order, cannot be expressed: refused before anything is sent")
    void notExpressible() {
        RuntimeException seed = assertThrows(RuntimeException.class, () -> provider.complete(request("x",
                new GenerationSettings(null, null, null, null, 7L))));
        RuntimeException order = assertThrows(RuntimeException.class, () -> provider.complete(request(List.of(
                new Message(MessageRole.USER, "a"), new Message(MessageRole.USER, "b")), null)));
        RuntimeException assistantLast = assertThrows(RuntimeException.class, () -> provider.complete(request(List.of(
                new Message(MessageRole.USER, "a"), new Message(MessageRole.ASSISTANT, "b")), null)));

        assertEquals(0, SERVER.requestCount());
        for (RuntimeException e : List.of(seed, order, assistantLast)) {
            FailureClassification c = provider.classify(e, ExecutionCertainty.UNKNOWN);
            assertEquals(ExecutionCertainty.NOT_EXECUTED, c.certainty());
            assertEquals(InvocationStatus.PROVIDER_CONTRACT_FAILURE, c.status());
        }
    }

    @Test
    @DisplayName("chat only: no streaming capability, and a stream that arrives anyway fails before sending")
    void noStreaming() {
        assertFalse(provider.capabilities("bedrock-nova-micro").contains(Capability.STREAMING));
        RuntimeException[] seen = new RuntimeException[1];
        provider.stream(request("x", null), new com.explore.aigateway.core.provider.StreamListener() {
            @Override
            public void onChunk(String text) {
            }

            @Override
            public void onComplete(CompletionResult result) {
            }

            @Override
            public void onError(Throwable error) {
                seen[0] = (RuntimeException) error;
            }
        });
        assertEquals(0, SERVER.requestCount());
        assertEquals(ExecutionCertainty.NOT_EXECUTED, provider.classify(seen[0], ExecutionCertainty.UNKNOWN).certainty());
    }

    @Test
    @DisplayName("settings hold no key; the deployment endpoint is derived from the region")
    void settings() {
        BedrockSettings s = new BedrockSettings("eu-west-1", null, Duration.ofSeconds(1), Duration.ofSeconds(30));
        assertEquals("https://bedrock-runtime.eu-west-1.amazonaws.com", s.baseUrl());
        assertThrows(IllegalArgumentException.class,
                () -> new BedrockSettings("us-east-1", null, Duration.ofSeconds(30), Duration.ofSeconds(1)));
    }

    private static int closedPort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
