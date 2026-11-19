// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.cache;

import com.explore.aigateway.core.hash.CanonicalDigest;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.NormalizedCompletionRequest;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.sensitivity.DataSensitivity;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/**
 * Everything that can change a response, and therefore everything an exact-cache key must cover
 * (TDD.md, "Exact-cache identity must include"). Any field left out is a correctness bug: two
 * requests that differ in it would share an answer.
 * <p>
 * {@code CacheKeyCompletenessTest} enforces this mechanically: every component must change the key,
 * and every {@link GenerationSettings} component must have a component here. Adding a generation
 * setting without adding it to the key fails the build.
 * <p>
 * Response schema, tool definitions, safety settings and locale are not accepted by the API yet.
 * They are here, always null for now, so the day one of them is accepted it is already in the key.
 * Tool definitions will stay null: tool calling is out of scope.
 * <p>
 * {@code sensitivity} (ADR-20) is the level the request was classified at. It is in the key so an entry stored for
 * {@code PUBLIC} data is never found by a {@code RESTRICTED} request, and the other way round; it also enters the
 * semantic cache context digest, which that query already filters on inside the SQL.
 */
public record CacheIdentity(String tenantId,
                            String modelKey,
                            TaskClass taskClass,
                            String promptId,
                            Integer promptVersion,
                            String resolvedPromptChecksum,
                            String messagesDigest,
                            BigDecimal temperature,
                            BigDecimal topP,
                            Integer maxOutputTokens,
                            List<String> stopSequences,
                            Long seed,
                            String responseSchemaDigest,
                            String toolDefinitionsDigest,
                            String safetySettings,
                            String locale,
                            String policyVersion,
                            DataSensitivity sensitivity) {

    public CacheIdentity {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(modelKey, "modelKey");
        Objects.requireNonNull(taskClass, "taskClass");
        Objects.requireNonNull(messagesDigest, "messagesDigest");
        Objects.requireNonNull(policyVersion, "policyVersion");
        Objects.requireNonNull(sensitivity, "sensitivity");
        stopSequences = stopSequences == null ? List.of() : List.copyOf(stopSequences);
    }

    public static CacheIdentity of(String tenantId, NormalizedCompletionRequest request, String policyVersion,
                                   DataSensitivity sensitivity) {
        return of(tenantId, request, request.messages(), policyVersion, sensitivity);
    }

    /**
     * The identity with the final user message left out: the context a semantic match must share
     * exactly. Two calls may differ only in how the last question is phrased, never in system prompt,
     * earlier turns, model, settings or prompt version.
     */
    public static CacheIdentity semanticContext(String tenantId, NormalizedCompletionRequest request,
                                                String policyVersion, DataSensitivity sensitivity) {
        List<Message> messages = request.messages();
        return of(tenantId, request, messages.subList(0, messages.size() - 1), policyVersion, sensitivity);
    }

    private static CacheIdentity of(String tenantId, NormalizedCompletionRequest request, List<Message> messages,
                                    String policyVersion, DataSensitivity sensitivity) {
        GenerationSettings s = request.settings();
        return new CacheIdentity(tenantId, request.modelKey(), request.taskClass(), request.promptId(),
                request.promptVersion(), request.resolvedPromptChecksum(), digest(messages), s.temperature(), s.topP(),
                s.maxOutputTokens(), s.stopSequences(), s.seed(), null, null, null, null, policyVersion, sensitivity);
    }

    static String digest(List<Message> messages) {
        CanonicalDigest d = new CanonicalDigest().field(messages.size());
        for (Message m : messages) {
            d.field(m.role().name()).field(m.content());
        }
        return d.hex();
    }

    @Override
    public String toString() {
        return "CacheIdentity[tenantId=" + tenantId + ", modelKey=" + modelKey + ", messagesDigest=" + messagesDigest
                + "]";
    }
}
