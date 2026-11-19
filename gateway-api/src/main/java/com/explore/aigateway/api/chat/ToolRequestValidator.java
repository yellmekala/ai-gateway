// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.chat;

import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.invocation.TaskClass;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The tool rules of {@code contracts/gateway/tool-calling.v1.md} (D1.3.1, ADR-24), answered as
 * {@code 400 INVALID_TOOLS}. Runs in the controller, before the idempotency key is claimed, so a refused request
 * writes no row, like any other validation error.
 * <p>
 * Messages name the rule and the position, never a submitted value: a tool description, a schema, an argument or a
 * tool result can all carry payload.
 */
public final class ToolRequestValidator {

    static final int MAX_TOOLS = 16;
    static final int MAX_TOOL_CALLS = 16;
    static final int MAX_DESCRIPTION = 1024;
    static final int MAX_SCHEMA_BYTES = 8 * 1024;
    static final int MAX_ARGUMENT_BYTES = 16 * 1024;
    static final int MAX_CALL_ID = 64;
    static final Pattern TOOL_NAME = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    /** A private reader: only well-formedness of argument text is checked, nothing is bound. */
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private ToolRequestValidator() {
    }

    /** Refuses the request with {@code INVALID_TOOLS} if a tool rule is broken; returns quietly otherwise. */
    public static void validate(ChatRequest request, String agentRunId) {
        boolean agentStep = request.taskClass() == TaskClass.AGENT_TOOL_STEP;
        boolean hasTools = request.tools() != null;
        if (hasTools && !agentStep) {
            throw invalid("tools are accepted only with taskClass AGENT_TOOL_STEP.");
        }
        if (agentStep && !hasTools) {
            throw invalid("taskClass AGENT_TOOL_STEP requires tools.");
        }
        if (agentStep && request.prompt() != null) {
            throw invalid("an agent tool step uses messages, not a registered prompt.");
        }
        if (agentStep && agentRunId == null) {
            throw invalid("an agent tool step requires the X-Agent-Run-Id header.");
        }
        if (hasTools) {
            tools(request.tools());
        }
        if (request.messages() != null) {
            messages(request.messages(), agentStep);
        }
    }

    private static void tools(List<ChatRequest.ToolSpec> tools) {
        if (tools.isEmpty() || tools.size() > MAX_TOOLS) {
            throw invalid("tools must hold 1 to " + MAX_TOOLS + " items.");
        }
        Set<String> names = new HashSet<>();
        for (int i = 0; i < tools.size(); i++) {
            ChatRequest.ToolSpec tool = tools.get(i);
            String at = "tools[" + i + "]";
            if (tool == null) {
                throw invalid(at + " is missing.");
            }
            if (tool.name() == null || !TOOL_NAME.matcher(tool.name()).matches()) {
                throw invalid(at + ".name must match [A-Za-z0-9_-]{1,64}.");
            }
            if (!names.add(tool.name())) {
                throw invalid(at + ".name repeats an earlier tool name.");
            }
            if (tool.description() != null && tool.description().length() > MAX_DESCRIPTION) {
                throw invalid(at + ".description is longer than " + MAX_DESCRIPTION + " characters.");
            }
            JsonNode schema = tool.parameters();
            if (schema == null || !schema.isObject() || !schema.path("type").isTextual()
                    || !"object".equals(schema.path("type").asText())) {
                throw invalid(at + ".parameters must be a JSON Schema object with \"type\": \"object\".");
            }
            if (schema.toString().getBytes(StandardCharsets.UTF_8).length > MAX_SCHEMA_BYTES) {
                throw invalid(at + ".parameters is larger than " + MAX_SCHEMA_BYTES + " bytes.");
            }
        }
    }

    private static void messages(List<ChatRequest.ChatMessage> messages, boolean agentStep) {
        Set<String> askedFor = new HashSet<>();
        for (int i = 0; i < messages.size(); i++) {
            ChatRequest.ChatMessage m = messages.get(i);
            if (m == null) {
                continue;
            }
            String at = "messages[" + i + "]";
            boolean hasCalls = m.toolCalls() != null;
            if (!agentStep && (m.role() == MessageRole.TOOL || hasCalls || m.toolCallId() != null)) {
                throw invalid(at + ": TOOL turns, toolCalls and toolCallId need taskClass AGENT_TOOL_STEP.");
            }
            if (hasCalls && m.role() != MessageRole.ASSISTANT) {
                throw invalid(at + ".toolCalls is allowed only on an ASSISTANT turn.");
            }
            if (m.toolCallId() != null && m.role() != MessageRole.TOOL) {
                throw invalid(at + ".toolCallId is allowed only on a TOOL turn.");
            }
            if (hasCalls) {
                calls(m.toolCalls(), at, askedFor);
            }
            if (m.role() == MessageRole.TOOL) {
                if (m.toolCallId() == null || m.toolCallId().isBlank() || m.toolCallId().length() > MAX_CALL_ID) {
                    throw invalid(at + ".toolCallId is required on a TOOL turn (at most " + MAX_CALL_ID
                            + " characters).");
                }
                if (m.content() == null) {
                    throw invalid(at + ".content is required on a TOOL turn.");
                }
                if (!askedFor.contains(m.toolCallId())) {
                    throw invalid(at + ".toolCallId does not answer a tool call in an earlier ASSISTANT turn.");
                }
            }
        }
    }

    private static void calls(List<ChatRequest.ToolCallInput> calls, String at, Set<String> askedFor) {
        if (calls.isEmpty() || calls.size() > MAX_TOOL_CALLS) {
            throw invalid(at + ".toolCalls must hold 1 to " + MAX_TOOL_CALLS + " items.");
        }
        for (int j = 0; j < calls.size(); j++) {
            ChatRequest.ToolCallInput call = calls.get(j);
            String where = at + ".toolCalls[" + j + "]";
            if (call == null) {
                throw invalid(where + " is missing.");
            }
            if (call.id() == null || call.id().isBlank() || call.id().length() > MAX_CALL_ID) {
                throw invalid(where + ".id is required (at most " + MAX_CALL_ID + " characters).");
            }
            if (call.name() == null || !TOOL_NAME.matcher(call.name()).matches()) {
                throw invalid(where + ".name must match [A-Za-z0-9_-]{1,64}.");
            }
            if (call.arguments() == null
                    || call.arguments().getBytes(StandardCharsets.UTF_8).length > MAX_ARGUMENT_BYTES) {
                throw invalid(where + ".arguments must be a JSON string of at most " + MAX_ARGUMENT_BYTES + " bytes.");
            }
            try {
                if (JSON.readTree(call.arguments()).isMissingNode()) {
                    throw invalid(where + ".arguments is not valid JSON.");
                }
            } catch (JsonProcessingException notJson) {
                throw invalid(where + ".arguments is not valid JSON.");
            }
            if (!askedFor.add(call.id())) {
                throw invalid(where + ".id repeats an earlier tool call id.");
            }
        }
    }

    private static GatewayException invalid(String message) {
        return new GatewayException(HttpStatus.BAD_REQUEST, "INVALID_TOOLS", message, null, null);
    }
}
