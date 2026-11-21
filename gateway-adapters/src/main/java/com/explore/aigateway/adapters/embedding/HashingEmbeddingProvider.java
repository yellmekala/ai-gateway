// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.embedding;

import com.explore.aigateway.core.cache.EmbeddingProvider;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/**
 * A deterministic, free, offline embedder for tests and keyless local runs: lowercased words hashed
 * into 1536 signed buckets, then normalised. Texts sharing words land close together, which is enough
 * to exercise the cache paths and the tenant filter.
 * <p>
 * It is not a semantic model. It knows nothing about synonyms or meaning, and no recall or quality
 * figure is ever produced with it. Entries it writes carry {@code hash-embed-v1} as their embedding
 * model, so they can never be compared with real embeddings.
 */
public final class HashingEmbeddingProvider implements EmbeddingProvider {

    public static final String MODEL = "hash-embed-v1";

    @Override
    public String model() {
        return MODEL;
    }

    @Override
    public float[] embed(String text) {
        float[] v = new float[DIMENSIONS];
        for (String word : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (word.isEmpty()) {
                continue;
            }
            byte[] h = sha256(word);
            int bucket = ((h[0] & 0xff) << 8 | (h[1] & 0xff)) % DIMENSIONS;
            v[bucket] += (h[2] & 1) == 0 ? 1f : -1f;
        }
        double norm = 0;
        for (float x : v) {
            norm += x * x;
        }
        if (norm == 0) {
            v[0] = 1f;
            return v;
        }
        float scale = (float) (1.0 / Math.sqrt(norm));
        for (int i = 0; i < v.length; i++) {
            v[i] *= scale;
        }
        return v;
    }

    private static byte[] sha256(String word) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(word.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
