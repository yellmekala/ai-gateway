// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.eval;

import com.explore.aigateway.core.eval.AssertionSpec;
import com.explore.aigateway.core.eval.AssertionType;
import com.explore.aigateway.core.eval.EvalCase;
import com.explore.aigateway.core.eval.EvalDataset;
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
 * Loads the reference datasets that ship with this module and applies the same rules the API applies,
 * because it builds the same core records. A file is exactly the body the API accepts
 * ({@code PUT /api/v1/prompts/{id}/eval-datasets/{n}}), so one can be uploaded with {@code curl -d @file}.
 * <p>
 * Layout: {@code datasets/<promptId>/v<n>.json} (the cases) and {@code v<n>.fixtures.json}, a hand-written
 * passing and failing example answer per case. The fixtures are never sent to a model; they let CI prove
 * deterministically that each assertion accepts what it should and rejects what it should.
 */
public final class DatasetFiles {

    /** A passing and a failing example answer for one case. Test data, hand-written, synthetic. */
    public record Fixture(String passes, String fails) {
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private DatasetFiles() {
    }

    public static String path(String promptId, int version) {
        return "/datasets/" + promptId + "/v" + version + ".json";
    }

    public static EvalDataset load(String promptId, int version) {
        JsonNode root = read(path(promptId, version));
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
        return new EvalDataset(promptId, version, cases);
    }

    public static Map<String, Fixture> fixtures(String promptId, int version) {
        JsonNode root = read("/datasets/" + promptId + "/v" + version + ".fixtures.json");
        Map<String, Fixture> out = new LinkedHashMap<>();
        root.fields().forEachRemaining(e -> out.put(e.getKey(),
                new Fixture(e.getValue().get("passes").asText(), e.getValue().get("fails").asText())));
        return out;
    }

    private static JsonNode read(String resource) {
        try (InputStream in = DatasetFiles.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalArgumentException("No dataset resource " + resource);
            }
            return MAPPER.readTree(in);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + resource, e);
        }
    }
}
