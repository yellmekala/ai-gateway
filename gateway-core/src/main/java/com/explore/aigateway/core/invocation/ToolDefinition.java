// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.invocation;

import java.util.Objects;

/**
 * A tool the caller offers the model for one step (D1.3.1, ADR-24). The gateway forwards it and never runs it.
 * <p>
 * {@code parametersJson} is the JSON Schema of the arguments, already validated and serialized by the API layer
 * (an object schema, bounded in size). Core keeps it as text: it is passed to the provider unchanged, and core has
 * no JSON library. {@code toString()} leaves the description and schema out; only the name is an identifier.
 */
public record ToolDefinition(String name, String description, String parametersJson) {

    public ToolDefinition {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(parametersJson, "parametersJson");
        description = description == null ? "" : description;
    }

    @Override
    public String toString() {
        return "ToolDefinition[name=" + name + ", description=<redacted>, parameters=<redacted>]";
    }
}
