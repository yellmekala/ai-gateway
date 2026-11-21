// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.openai;

import com.explore.aigateway.adapters.provider.FakeOpenAiServer;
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
import com.explore.aigateway.core.provider.FailureClassification;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 3.1: the OpenAI adapter against a local fake of the chat completions endpoint. No key, no
 * network, no spend; runs in CI (plan 3.7).
 * <p>
 * The fake server is real HTTP on a real socket, so timeouts, refused connections and error bodies go
 * through the same JDK client and RestClient code paths as production.
 */
@DisplayName("OpenAI adapter: provider contract (plan 3.1)")
class ProviderAContractIT extends ModelProviderContract {

    private static final FakeOpenAiServer SERVER = new FakeOpenAiServer();
    private static final Duration READ_TIMEOUT = Duration.ofMillis(400);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final OpenAiModelProvider provider = provider(SERVER.baseUrl());

    private static OpenAiModelProvider provider(String baseUrl) {
        return new OpenAiModelProvider(new OpenAiSettings(baseUrl, "sk-test-not-a-real-key",
                Duration.ofMillis(200), READ_TIMEOUT));
    }

    private static NormalizedCompletionRequest request(String content, GenerationSettings settings) {
        return new NormalizedCompletionRequest(TaskClass.SUMMARY, "openai-gpt-4o-mini", "gpt-4o-mini", null, null,
                null, List.of(new Message(MessageRole.SYSTEM, "Be brief."), new Message(MessageRole.USER, content)),
                settings);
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
        SERVER.always(FakeOpenAiServer.ok("a short summary", 21, 4, 0));
        return new Call(provider, request(content, null));
    }

    @Override
    protected Call failing(Scenario scenario, String content) {
        return switch (scenario) {
            case NOT_SENT -> new Call(provider("http://127.0.0.1:" + closedPort()), request(content, null));
            case RATE_LIMITED -> {
                SERVER.always(FakeOpenAiServer.status(429, "rate_limit_exceeded"));
                yield new Call(provider, request(content, null));
            }
            case MALFORMED -> {
                SERVER.always(new FakeOpenAiServer.Behaviour(200, "{\"id\":\"x\",\"choices\":[]}", 0));
                yield new Call(provider, request(content, null));
            }
            case TIMEOUT_AFTER_SEND -> {
                SERVER.always(FakeOpenAiServer.slow(READ_TIMEOUT.toMillis() * 4));
                yield new Call(provider, request(content, null));
            }
        };
    }

    @Test
    @DisplayName("the wire request: provider model id, store=false, no tools, settings mapped")
    void wireRequest() throws IOException {
        SERVER.always(FakeOpenAiServer.ok("ok", 5, 1, 0));
        provider.complete(request("hello", new GenerationSettings(new BigDecimal("0.2"), null, 64,
                List.of("END"), 7L)));

        JsonNode sent = JSON.readTree(SERVER.requests().get(0));
        assertEquals("gpt-4o-mini", sent.get("model").asText(), "the provider's name, not the gateway's key");
        assertFalse(sent.get("store").asBoolean());
        assertFalse(sent.has("tools"), "tools are never offered");
        assertEquals(64, sent.get("max_completion_tokens").asInt());
        assertEquals(0.2, sent.get("temperature").asDouble(), 1e-9);
        assertEquals(7, sent.get("seed").asInt());
        assertEquals("END", sent.get("stop").get(0).asText());
        assertEquals("system", sent.get("messages").get(0).get("role").asText());
    }

    @Test
    @DisplayName("cached prompt tokens are read, as a subset of prompt tokens; unknown response fields are ignored")
    void cachedTokens() {
        SERVER.always(FakeOpenAiServer.ok("ok", 1200, 30, 1024));
        CompletionResult r = provider.complete(request("hello", null));
        assertEquals(1200, r.usage().inputTokens());
        assertEquals(1024, r.usage().cachedInputTokens());
        assertEquals(30, r.usage().outputTokens());
    }

    @Test
    @DisplayName("a response without usage gives null usage, not invented numbers")
    void missingUsage() {
        SERVER.always(FakeOpenAiServer.okWithoutUsage("cut short"));
        CompletionResult r = provider.complete(request("hello", null));
        assertNull(r.usage());
        assertEquals(FinishReason.LENGTH, r.finishReason());
    }

    @Test
    @DisplayName("the adapter itself never retries: one request per call, even on a timeout")
    void noHiddenRetry() {
        SERVER.always(FakeOpenAiServer.slow(READ_TIMEOUT.toMillis() * 4));
        assertThrows(RuntimeException.class, () -> provider.complete(request("hello", null)));
        assertEquals(1, SERVER.requestCount(), "nothing beneath the adapter re-sent the request");

        SERVER.reset();
        SERVER.always(FakeOpenAiServer.status(503, "overloaded"));
        assertThrows(RuntimeException.class, () -> provider.complete(request("hello", null)));
        assertEquals(1, SERVER.requestCount(), "retry is the executor's decision, not the client's");
    }

    @Test
    @DisplayName("an error body that quotes the request does not leak into the exception or the reason")
    void errorBodyIsNotPropagated() {
        SERVER.always(new FakeOpenAiServer.Behaviour(400,
                "{\"error\":{\"message\":\"bad input: " + MARKER + "\",\"code\":\"context_length_exceeded\"}}", 0));
        RuntimeException e = assertThrows(RuntimeException.class, () -> provider.complete(request("hello", null)));
        FailureClassification c = provider.classify(e, ExecutionCertainty.UNKNOWN);

        assertFalse(e.getMessage().contains(MARKER));
        assertFalse(c.reason().contains(MARKER));
        assertTrue(c.reason().contains("context_length_exceeded"), "the code is kept: it explains the failure");
        assertEquals(InvocationStatus.PROVIDER_CONTRACT_FAILURE, c.status());
        assertEquals(ExecutionCertainty.NOT_EXECUTED, c.certainty());
    }

    @Test
    @DisplayName("gateway errors from an intermediary are unknown; an exhausted quota is not retryable")
    void statusEdges() {
        SERVER.always(FakeOpenAiServer.status(502, "bad_gateway"));
        RuntimeException badGateway = assertThrows(RuntimeException.class, () -> provider.complete(request("x", null)));
        assertEquals(InvocationStatus.UNKNOWN_OUTCOME, provider.classify(badGateway, ExecutionCertainty.UNKNOWN).status());

        SERVER.always(FakeOpenAiServer.status(429, "insufficient_quota"));
        RuntimeException quota = assertThrows(RuntimeException.class, () -> provider.complete(request("x", null)));
        assertFalse(provider.classify(quota, ExecutionCertainty.UNKNOWN).retryPermitted());
    }

    @Test
    @DisplayName("a request that cannot be expressed fails before anything is sent")
    void notExpressible() {
        RuntimeException e = assertThrows(RuntimeException.class, () -> provider.complete(request("x",
                new GenerationSettings(null, null, null, null, Long.MAX_VALUE))));
        assertEquals(0, SERVER.requestCount());
        assertEquals(ExecutionCertainty.NOT_EXECUTED, provider.classify(e, ExecutionCertainty.UNKNOWN).certainty());
    }

    @Test
    @DisplayName("the settings never print the key")
    void keyIsRedacted() {
        assertFalse(new OpenAiSettings("http://x", "sk-secret-value", Duration.ofMillis(1), Duration.ofMillis(2))
                .toString().contains("sk-secret"));
        assertThrows(IllegalArgumentException.class,
                () -> new OpenAiSettings("http://x", " ", Duration.ofMillis(1), Duration.ofMillis(2)));
    }

    private static int closedPort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
