// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.invocation;

import java.util.List;
import java.util.Objects;

/**
 * One turn of a conversation.
 * <p>
 * {@code toString()} is overridden to leave the content out. A record's generated
 * {@code toString()} prints every component, and the first time someone logs a request object at
 * debug level the prompt text would land in the log pipeline. The privacy rule is "no payload in
 * logs, ever"; this makes the easy mistake impossible rather than merely discouraged.
 * <p>
 * Tool calling (D1.3.1, ADR-24): an {@link MessageRole#ASSISTANT} turn may carry the {@code toolCalls} the model
 * asked for, and then its content may be empty; a {@link MessageRole#TOOL} turn carries the caller's result for one
 * of them, named by {@code toolCallId}. Both are payload and are redacted here like the content.
 */
public record Message(MessageRole role, String content, List<ToolCall> toolCalls, String toolCallId) {

    public Message {
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(content, "content");
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        if (!toolCalls.isEmpty() && role != MessageRole.ASSISTANT) {
            throw new IllegalArgumentException("only an assistant turn carries tool calls");
        }
        if (role == MessageRole.TOOL && (toolCallId == null || toolCallId.isBlank())) {
            throw new IllegalArgumentException("a tool turn names the tool call it answers");
        }
        if (role != MessageRole.TOOL && toolCallId != null) {
            throw new IllegalArgumentException("only a tool turn names a tool call id");
        }
    }

    public Message(MessageRole role, String content) {
        this(role, content, List.of(), null);
    }

    /** The same turn with different text: what masking produces. Tool call ids and calls are kept. */
    public Message withContent(String text) {
        return new Message(role, text, toolCalls, toolCallId);
    }

    @Override
    public String toString() {
        return "Message[role=" + role + ", content=<" + content.length() + " chars redacted>"
                + (toolCalls.isEmpty() ? "" : ", toolCalls=" + toolCalls.size() + " redacted")
                + (toolCallId == null ? "" : ", toolCallId=" + toolCallId) + "]";
    }
}
