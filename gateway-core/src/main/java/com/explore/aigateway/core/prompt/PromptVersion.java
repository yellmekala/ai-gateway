// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.prompt;

import com.explore.aigateway.core.hash.CanonicalDigest;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * One stored, immutable prompt version.
 * <p>
 * {@code checksum} is what was computed when the version was registered. The store hands it back as
 * stored rather than recomputing it, and {@link #contentIntact()} lets a caller check the two still
 * agree: a mismatch means the row was changed outside the application, which the database is
 * supposed to make impossible.
 */
public record PromptVersion(UUID id,
                            String tenantId,
                            int version,
                            String checksum,
                            PromptDefinition definition,
                            PromptStatus status,
                            String createdBy,
                            Instant createdAt,
                            Instant activatedAt) {

    public PromptVersion {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(definition, "definition");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(checksum, "checksum");
        if (version < 1) {
            throw new IllegalArgumentException("version starts at 1");
        }
    }

    public String promptId() {
        return definition.promptId();
    }

    public boolean contentIntact() {
        return checksum.equals(definition.checksum());
    }

    /**
     * Validates the bindings, renders the template and returns the messages plus a checksum over
     * the fully resolved identity: which prompt, which version, which content, and the exact text
     * produced. Two calls with the same bindings produce the same checksum, byte for byte.
     */
    public ResolvedPrompt resolve(Map<String, String> bindings) {
        Map<String, String> values = definition.variables().bind(bindings);
        String user = definition.template().render(values);
        String system = definition.systemPrompt();

        List<Message> messages = new ArrayList<>(2);
        if (!system.isEmpty()) {
            messages.add(new Message(MessageRole.SYSTEM, system));
        }
        messages.add(new Message(MessageRole.USER, user));

        String resolvedChecksum = new CanonicalDigest()
                .field("prompt-resolved-v1")
                .field(promptId())
                .field(version)
                .field(checksum)
                .field(system)
                .field(user)
                .hex();
        return new ResolvedPrompt(promptId(), version, checksum, messages, definition.settings(), resolvedChecksum);
    }

    @Override
    public String toString() {
        return "PromptVersion[promptId=" + promptId() + ", version=" + version + ", status=" + status
                + ", checksum=" + checksum + "]";
    }
}
