// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.eval;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Shared helpers for the evaluation ITs. Against the deterministic stub provider the answer depends only on
 * the request's shape: one message for a prompt with no system prompt, two with one. That is enough to build a
 * candidate that passes and one that does not, without a model or a network.
 */
abstract class AbstractEvalIT extends AbstractApiIT {

    @Autowired
    protected JdbcTemplate jdbc;

    protected static String owner(String tenant) {
        return TestTokens.token(tenant, "owner-1", List.of("PROMPT_OWNER"));
    }

    protected static String admin(String tenant) {
        return TestTokens.token(tenant, "admin-1", List.of("PROMPT_ADMIN"));
    }

    protected static String tenant() {
        return "tenant-eval-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** Two cases. Against the stub, "one-message" holds only for a prompt that has no system prompt. */
    protected static Map<String, Object> dataset() {
        return Map.of("cases", List.of(
                Map.of("caseKey", "answers", "variables", Map.of("account", "ACC-1"),
                        "assertion", Map.of("type", "CONTAINS", "value", "Stub response")),
                Map.of("caseKey", "one-message", "variables", Map.of("account", "ACC-2"),
                        "assertion", Map.of("type", "MATCHES_REGEX", "value", "with 1 message"))));
    }

    protected Reply putDataset(String token, String promptId, int version, Object body) {
        return put("/api/v1/prompts/" + promptId + "/eval-datasets/" + version, token, body);
    }

    protected Reply evaluate(String token, String promptId, int version, Map<String, Object> body) {
        return post("/api/v1/prompts/" + promptId + "/versions/" + version + "/evaluate", token, Map.of(), body);
    }

    protected static Map<String, Object> evalBody(int datasetVersion) {
        return Map.of("datasetVersion", datasetVersion, "taskClass", "SUMMARY");
    }


    /**
     * A one-variable prompt pinned to temperature 0, the setting under which an evaluation runs each case once.
     * (Any other setting needs at least three repeats: see EvalPolicy.)
     */
    protected static Map<String, Object> pinnedPrompt(String promptId, String template) {
        Map<String, Object> body = new java.util.HashMap<>(promptBody(promptId, template));
        body.put("settings", Map.of("temperature", 0));
        return body;
    }
}
