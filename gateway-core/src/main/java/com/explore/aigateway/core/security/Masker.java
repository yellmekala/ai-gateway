// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.security;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Replaces each detected identifier with a fixed token naming only its type. The original value is
 * not recoverable from the output and is not kept anywhere: the result carries counts, not samples.
 */
public final class Masker {

    private final PatternDetector detector;

    public Masker(PatternDetector detector) {
        this.detector = detector;
    }

    public record Masked(String text, Map<DetectorType, Integer> counts) {

        public Masked {
            counts = Map.copyOf(counts);
        }

        @Override
        public String toString() {
            return "Masked[" + text.length() + " chars redacted, counts=" + counts + "]";
        }
    }

    /** The detector's matches on the text as given (offsets and types only). */
    public List<PatternDetector.Match> detect(String text) {
        return detector.detect(text);
    }

    public static String token(DetectorType type) {
        return "[MASKED:" + type.name() + "]";
    }

    /**
     * Compatibility form (NFKC folds fullwidth digits and letters to ASCII) with invisible format characters
     * (zero-width space, joiners, soft hyphen) removed. Security review: both hid a card number from the detectors.
     */
    public static String normalize(String text) {
        String folded = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC);
        return folded.replaceAll("\\p{Cf}", "");
    }

    /**
     * Detection runs on the text as sent and, if that finds nothing, on its normalized form. When only the
     * normalized form matches, the normalized text is the one masked and forwarded; clean text is never rewritten.
     */
    public Masked mask(String text) {
        List<PatternDetector.Match> matches = detector.detect(text);
        if (matches.isEmpty()) {
            String normalized = normalize(text);
            if (normalized.equals(text)) {
                return new Masked(text, Map.of());
            }
            matches = detector.detect(normalized);
            if (matches.isEmpty()) {
                return new Masked(text, Map.of());
            }
            text = normalized;
        }
        Map<DetectorType, Integer> counts = new EnumMap<>(DetectorType.class);
        StringBuilder out = new StringBuilder(text.length());
        int cursor = 0;
        for (PatternDetector.Match m : matches) {
            out.append(text, cursor, m.start()).append(token(m.type()));
            counts.merge(m.type(), 1, Integer::sum);
            cursor = m.end();
        }
        out.append(text, cursor, text.length());
        return new Masked(out.toString(), counts);
    }
}
