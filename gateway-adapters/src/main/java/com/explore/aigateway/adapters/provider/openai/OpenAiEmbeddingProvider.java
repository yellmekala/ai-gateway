// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider.openai;

import com.explore.aigateway.core.cache.EmbeddingProvider;
import org.springframework.ai.openai.api.OpenAiApi;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Real embeddings for the semantic cache and the HNSW sweep: {@code text-embedding-3-small}, 1536
 * dimensions, through the same low-level client as chat. Costs money; wired only under the
 * {@code real-provider} profile, and the sweep runs it only with explicit approval.
 * <p>
 * The cost of a lookup embedding is not on the chat call's ledger row. It is small next to a
 * completion and recorded as a known gap in ADR-15, not hidden.
 */
public final class OpenAiEmbeddingProvider implements EmbeddingProvider {

    public static final String MODEL = "text-embedding-3-small";

    /** Vectors in input order, and the prompt tokens the provider reported for the request. */
    public record Batch(List<float[]> vectors, int promptTokens) {
    }

    private final OpenAiApi api;

    public OpenAiEmbeddingProvider(OpenAiSettings settings) {
        this.api = OpenAiModelProvider.buildApi(settings);
    }

    @Override
    public String model() {
        return MODEL;
    }

    @Override
    public float[] embed(String text) {
        return embedBatch(List.of(text)).vectors().get(0);
    }

    /** One request for several texts (the sweep corpus is embedded this way). */
    public Batch embedBatch(List<String> texts) {
        var response = api.embeddings(new OpenAiApi.EmbeddingRequest<>(texts, MODEL, "float", DIMENSIONS, null));
        var body = Objects.requireNonNull(response.getBody(), "empty embeddings response");
        if (body.data() == null || body.data().size() != texts.size()) {
            throw new IllegalStateException("embeddings response does not match the request");
        }
        List<float[]> vectors = body.data().stream()
                .sorted(Comparator.comparing(OpenAiApi.Embedding::index))
                .map(OpenAiApi.Embedding::embedding)
                .toList();
        int tokens = body.usage() == null || body.usage().promptTokens() == null ? -1 : body.usage().promptTokens();
        return new Batch(vectors, tokens);
    }
}
