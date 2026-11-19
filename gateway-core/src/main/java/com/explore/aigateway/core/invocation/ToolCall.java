// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.invocation;

import java.util.Objects;

/**
 * A tool call the model asked for (D1.3.1, ADR-24), or one replayed back to it in an ASSISTANT turn.
 * <p>
 * {@code arguments} is the model's JSON text. It is model output derived from the conversation, so it is a payload:
 * it goes back to the caller and to the provider and nowhere else (not the ledger, a log line, a metric or a span).
 * {@code toString()} leaves it out.
 */
public record ToolCall(String id, String name, String arguments) {

    public ToolCall {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        arguments = arguments == null ? "{}" : arguments;
    }

    @Override
    public String toString() {
        return "ToolCall[id=" + id + ", name=" + name + ", arguments=<" + arguments.length() + " chars redacted>]";
    }
}
