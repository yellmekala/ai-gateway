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

    public static String token(DetectorType type) {
        return "[MASKED:" + type.name() + "]";
    }

    public Masked mask(String text) {
        List<PatternDetector.Match> matches = detector.detect(text);
        if (matches.isEmpty()) {
            return new Masked(text, Map.of());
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
