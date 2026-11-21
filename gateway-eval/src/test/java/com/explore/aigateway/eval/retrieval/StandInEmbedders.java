// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.eval.retrieval;

import com.explore.aigateway.core.cache.EmbeddingProvider;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;
import java.util.Map;

/**
 * Stand-ins for testing the harness itself (14.2). <b>Neither is a model.</b> {@link #lexical()} hashes words,
 * like the gateway's keyless embedder; {@link #folded()} first maps a few domain synonyms onto one word, which is
 * the kind of change a domain fine-tune is meant to make. They exist to prove the harness can tell two embedders
 * apart and picks thresholds correctly. No figure from them describes any real model.
 */
final class StandInEmbedders {

    private static final Map<String, String> SYNONYMS = Map.ofEntries(
            Map.entry("recon", "reconciliation"), Map.entry("broke", "break"), Map.entry("caused", "why"),
            Map.entry("reason", "why"), Map.entry("explain", "why"), Map.entry("list", "show"),
            Map.entry("which", "show"), Map.entry("count", "how"), Map.entry("number", "how"),
            Map.entry("aged", "older"), Map.entry("over", "older"), Map.entry("longer", "older"),
            Map.entry("missing", "failed"), Map.entry("land", "arrive"), Map.entry("parked", "sitting"),
            Map.entry("held", "sitting"), Map.entry("finished", "complete"), Map.entry("done", "complete"),
            Map.entry("approves", "approve"), Map.entry("approver", "approve"), Map.entry("signs", "approve"),
            Map.entry("exceeds", "above"), Map.entry("duplicates", "duplicate"), Map.entry("twice", "duplicate"),
            Map.entry("tolerate", "tolerance"), Map.entry("match", "agree"), Map.entry("line", "agree"));

    private StandInEmbedders() {
    }

    static EmbeddingProvider lexical() {
        return new Hashing("stand-in-lexical", false);
    }

    static EmbeddingProvider folded() {
        return new Hashing("stand-in-folded", true);
    }

    private record Hashing(String model, boolean fold) implements EmbeddingProvider {
        @Override
        public float[] embed(String text) {
            float[] v = new float[DIMENSIONS];
            for (String word : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
                if (word.isEmpty()) {
                    continue;
                }
                String w = fold ? SYNONYMS.getOrDefault(word, word) : word;
                byte[] h = sha256(w);
                int bucket = ((h[0] & 0xff) << 8 | (h[1] & 0xff)) % DIMENSIONS;
                v[bucket] += (h[2] & 1) == 0 ? 1f : -1f;
            }
            double norm = 0;
            for (float x : v) {
                norm += x * x;
            }
            norm = Math.sqrt(norm);
            if (norm > 0) {
                for (int i = 0; i < v.length; i++) {
                    v[i] /= (float) norm;
                }
            }
            return v;
        }

        private static byte[] sha256(String s) {
            try {
                return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
