// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.eval;

import com.explore.aigateway.core.eval.AssertionSpec;
import com.explore.aigateway.core.eval.AssertionType;
import com.explore.aigateway.core.eval.DriftCheck;
import com.explore.aigateway.core.eval.EvalCase;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.prompt.PromptDefinition;
import com.explore.aigateway.core.prompt.VariableSchema;
import com.explore.aigateway.core.prompt.VariableSpec;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A frozen drift baseline (D1.2.4): the prompt, the cases, the model the result was recorded on, the recorded
 * result, and the thresholds. The file is versioned in the repo; the refresh procedure is in
 * {@code docs/testing/FEATURE_TESTING_GUIDE.md}. {@code promptChecksum} pins the prompt: a changed template with an
 * unchanged baseline is refused instead of being measured against the wrong reference.
 */
public record DriftBaselineFile(String baselineId, String promptId, String promptChecksum, String model,
                                TaskClass taskClass, PromptDefinition prompt, List<EvalCase> cases,
                                DriftCheck.Baseline baseline) {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static DriftBaselineFile read(InputStream in) throws IOException {
        JsonNode root = MAPPER.readTree(in);
        String id = root.get("baselineId").asText();
        JsonNode p = root.get("prompt");
        List<VariableSpec> vars = new ArrayList<>();
        p.path("variables").forEach(v -> vars.add(VariableSpec.string(v.asText(), true, 2_000)));
        JsonNode s = p.path("settings");
        GenerationSettings settings = new GenerationSettings(
                s.hasNonNull("temperature") ? new BigDecimal(s.get("temperature").asText()) : null, null,
                s.hasNonNull("maxOutputTokens") ? s.get("maxOutputTokens").asInt() : null, List.of(), null);
        PromptDefinition definition = new PromptDefinition(p.get("promptId").asText(),
                p.path("systemPrompt").asText(""), p.get("userTemplate").asText(), new VariableSchema(vars),
                settings);

        List<EvalCase> cases = new ArrayList<>();
        for (JsonNode c : root.get("cases")) {
            Map<String, String> variables = new LinkedHashMap<>();
            c.path("variables").fields().forEachRemaining(e -> variables.put(e.getKey(), e.getValue().asText()));
            JsonNode a = c.get("assertion");
            List<String> values = new ArrayList<>();
            a.path("values").forEach(v -> values.add(v.asText()));
            AssertionSpec spec = new AssertionSpec(AssertionType.valueOf(a.get("type").asText()),
                    a.hasNonNull("value") ? a.get("value").asText() : null,
                    a.hasNonNull("number") ? a.get("number").asInt() : null,
                    a.path("ignoreCase").asBoolean(false), values);
            cases.add(new EvalCase(c.get("caseKey").asText(), variables, spec,
                    c.hasNonNull("weight") ? new BigDecimal(c.get("weight").asText()) : null));
        }

        JsonNode result = root.get("result");
        Map<String, Boolean> passed = new LinkedHashMap<>();
        result.get("cases").fields().forEachRemaining(e -> passed.put(e.getKey(), e.getValue().asBoolean()));
        JsonNode t = root.get("thresholds");
        DriftCheck.Baseline baseline = new DriftCheck.Baseline(id, new BigDecimal(result.get("scorePct").asText()),
                passed, new BigDecimal(t.get("maxScoreDropPct").asText()), t.get("maxNewlyFailingCases").asInt());
        if (!passed.keySet().equals(new java.util.HashSet<>(cases.stream().map(EvalCase::caseKey).toList()))) {
            throw new IllegalStateException("Baseline " + id + ": recorded cases do not match the case list");
        }
        return new DriftBaselineFile(id, definition.promptId(), root.get("promptChecksum").asText(),
                root.get("model").asText(), TaskClass.valueOf(root.get("taskClass").asText()), definition,
                List.copyOf(cases), baseline);
    }
}
