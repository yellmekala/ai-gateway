// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.invocation;

import com.explore.aigateway.core.hash.CanonicalDigest;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * SHA-256 over a canonical form of a request.
 * <p>
 * Used to tell "the same request retried" from "a different request reusing the key". The second
 * case is a client bug and gets a 422 rather than a silent replay of somebody else's answer.
 * <p>
 * A prompt-backed request is fingerprinted on what the client sent (prompt id and variables), not on
 * the rendered text. If the active version changes between a call and its retry, the retry is still
 * the same request from the client's point of view.
 */
public final class RequestFingerprint {

    private RequestFingerprint() {
    }

    public static String of(TaskClass taskClass, List<Message> messages, GenerationSettings settings) {
        CanonicalDigest digest = new CanonicalDigest()
                .field(taskClass.name())
                .field(messages.size());
        for (Message message : messages) {
            digest.field(message.role().name()).field(message.content());
            writeToolFields(digest, message);
        }
        writeSettings(digest, settings);
        return digest.hex();
    }

    /**
     * D1.3.1: an agent step is the messages form plus the tools offered. The tool part is appended only when tools
     * are present, behind a marker, so every fingerprint taken before tool calling existed is unchanged.
     */
    public static String of(TaskClass taskClass, List<Message> messages, GenerationSettings settings,
                            List<ToolDefinition> tools) {
        String base = of(taskClass, messages, settings);
        if (tools == null || tools.isEmpty()) {
            return base;
        }
        CanonicalDigest digest = new CanonicalDigest().field("tool-step").field(base).field(tools.size());
        for (ToolDefinition tool : tools) {
            digest.field(tool.name()).field(tool.description()).field(tool.parametersJson());
        }
        return digest.hex();
    }

    /** Tool call ids, names and arguments, only on the turns that have them (so plain turns hash as before). */
    private static void writeToolFields(CanonicalDigest digest, Message message) {
        if (!message.toolCalls().isEmpty()) {
            digest.field("tool-calls").field(message.toolCalls().size());
            for (ToolCall call : message.toolCalls()) {
                digest.field(call.id()).field(call.name()).field(call.arguments());
            }
        }
        if (message.toolCallId() != null) {
            digest.field("tool-call-id").field(message.toolCallId());
        }
    }

    public static String ofPrompt(TaskClass taskClass, String promptId, Map<String, String> variables) {
        // The leading marker keeps this form from ever colliding with the messages form above.
        CanonicalDigest digest = new CanonicalDigest()
                .field("prompt-call")
                .field(taskClass.name())
                .field(promptId);
        Map<String, String> sorted = new TreeMap<>(variables);
        digest.field(sorted.size());
        sorted.forEach((name, value) -> digest.field(name).field(value));
        return digest.hex();
    }

    /**
     * Binds a request fingerprint to the token subject that sent it. Keys stay unique per tenant, but only the
     * subject that claimed a key can replay it; anyone else gets a fingerprint mismatch.
     */
    public static String forCaller(String subject, String requestFingerprint) {
        return new CanonicalDigest().field("caller").field(subject).field(requestFingerprint).hex();
    }

    /** Shared with the prompt checksum so both treat 0.70 and 0.7 as the same temperature. */
    public static void writeSettings(CanonicalDigest digest, GenerationSettings settings) {
        GenerationSettings s = settings == null ? GenerationSettings.DEFAULTS : settings;
        digest.field(decimal(s.temperature()))
                .field(decimal(s.topP()))
                .field(s.maxOutputTokens() == null ? "-" : s.maxOutputTokens().toString())
                .field(s.stopSequences().size());
        s.stopSequences().forEach(digest::field);
        digest.field(s.seed() == null ? "-" : s.seed().toString());
    }

    public static String sha256(String value) {
        return CanonicalDigest.sha256(value);
    }

    private static String decimal(BigDecimal value) {
        return value == null ? "-" : value.stripTrailingZeros().toPlainString();
    }
}
