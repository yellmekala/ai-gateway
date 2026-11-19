// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.siblingconsumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * A Spring AI {@link ChatModel} whose "model" is the gateway (plan 11.8).
 * <p>
 * This is the whole integration a consumer needs: the consumer keeps its own advisors, prompts and logic, and swaps
 * its provider's ChatModel for this one. What moves to the gateway is what the platform owns: model choice, budget,
 * cost attribution, the ledger, failure policy. What stays with the consumer is its domain. The consumer never names
 * a model (ADR-6) and never sends a tenant: the tenant is in the token.
 * <p>
 * A replay (same key, same body) returns the original invocation id in {@code gateway.replayOf} and no text: the
 * gateway keeps no response text (ledger rule), so an answer the consumer needs twice is the consumer's to keep.
 * <p>
 * Each call has an idempotency key. {@link #call(Prompt, String)} takes the consumer's own, which it must reuse when
 * it retries the same logical step; {@link #call(Prompt)} makes a fresh one, so a retry through it is a new call. The
 * consumer must not retry an {@code UNKNOWN_OUTCOME} (504) under a new key: that is the double charge the gateway
 * exists to prevent. {@link GatewayCallException#retryable()} says when a retry is safe.
 */
public class GatewayChatModel implements ChatModel {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final URI chatUri;
    private final Supplier<String> token;
    private final String taskClass;
    private final HttpClient http;
    private final Duration timeout;

    /**
     * @param gatewayUrl the gateway's base URL
     * @param token      supplies a bearer token per call (the consumer's service identity; it carries the tenant)
     * @param taskClass  the gateway task class this model is used for, for example SUMMARY or EXTRACTION
     */
    public GatewayChatModel(String gatewayUrl, Supplier<String> token, String taskClass, Duration timeout) {
        this.chatUri = URI.create(gatewayUrl.replaceAll("/+$", "") + "/api/v1/chat");
        this.token = token;
        this.taskClass = taskClass;
        this.timeout = timeout;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** The same gateway and identity, for another task class. */
    public GatewayChatModel forTask(String otherTaskClass) {
        return new GatewayChatModel(chatUri.toString().replace("/api/v1/chat", ""), token, otherTaskClass, timeout);
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        return call(prompt, "sibling-" + UUID.randomUUID());
    }

    public ChatResponse call(Prompt prompt, String idempotencyKey) {
        List<Map<String, String>> messages = new ArrayList<>();
        for (Message m : prompt.getInstructions()) {
            String role = switch (m.getMessageType()) {
                case SYSTEM -> "SYSTEM";
                case USER -> "USER";
                case ASSISTANT -> "ASSISTANT";
                default -> throw new IllegalArgumentException("the gateway takes system, user and assistant messages");
            };
            messages.add(Map.of("role", role, "content", m.getText()));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("taskClass", taskClass);
        body.put("messages", messages);
        HttpResponse<String> response;
        try {
            HttpRequest request = HttpRequest.newBuilder(chatUri)
                    .timeout(timeout)
                    .header("Authorization", "Bearer " + token.get())
                    .header("Idempotency-Key", idempotencyKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                    .build();
            response = http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GatewayCallException(0, "INTERRUPTED", false);
        } catch (IOException e) {
            // Whether the gateway received the request is not known here; the same key makes a retry safe.
            throw new GatewayCallException(0, "TRANSPORT_" + e.getClass().getSimpleName(), true);
        }
        JsonNode json;
        try {
            json = JSON.readTree(response.body());
        } catch (IOException e) {
            throw new GatewayCallException(response.statusCode(), "UNREADABLE_RESPONSE", false);
        }
        if (response.statusCode() != 200) {
            String code = json.path("code").asText("HTTP_" + response.statusCode());
            throw new GatewayCallException(response.statusCode(), code, GatewayCallException.retryableCode(code));
        }
        JsonNode usage = json.path("usage");
        ChatResponseMetadata metadata = ChatResponseMetadata.builder()
                .id(json.path("invocationId").asText())
                .usage(usage.isMissingNode() || usage.isNull() ? new DefaultUsage(0, 0)
                        : new DefaultUsage(usage.path("inputTokens").asInt(), usage.path("outputTokens").asInt()))
                .keyValue("gateway.status", json.path("status").asText())
                .keyValue("gateway.correlationId", json.path("correlationId").asText())
                // A replay: the gateway ran nothing and stores no response text, so the output is empty and this names
                // the invocation that did run. The consumer keeps its own copy of an answer if it needs it again.
                .keyValue("gateway.replayOf", json.path("replayOf").isTextual() ? json.path("replayOf").asText() : "")
                .build();
        return new ChatResponse(List.of(new Generation(new AssistantMessage(json.path("output").asText()))), metadata);
    }
}
