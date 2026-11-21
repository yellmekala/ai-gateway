// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.security;

import com.explore.aigateway.core.invocation.Message;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The pre-provider screening step: classify injection risk on the text as sent, then mask structured
 * identifiers, and return the audit entries that describe what happened (type and count only).
 * <p>
 * The order is fixed by design (TDD section 5): screening sees what the caller sent, because masking
 * would hide the very text being judged; masking happens before anything is cached or sent, so
 * unmasked identifiers never reach a cache tier or a provider.
 */
public final class RequestScreen {

    private final Masker masker;
    private final InjectionClassifier classifier;
    private final RiskPolicy policy;

    public RequestScreen(Masker masker, InjectionClassifier classifier, RiskPolicy policy) {
        this.masker = masker;
        this.classifier = classifier;
        this.policy = policy;
    }

    /** {@code messages} are the masked messages, empty when the request is blocked: nothing downstream may use the raw ones. */
    public record Result(List<Message> messages, RiskAction action, BigDecimal riskScore,
                         Map<DetectorType, Integer> maskCounts, List<SecurityAuditEntry> audit) {

        @Override
        public String toString() {
            return "Result[action=" + action + ", score=" + riskScore + ", masked=" + maskCounts + "]";
        }
    }

    public Result screen(String tenantId, String subject, UUID correlationId, List<Message> messages, Instant now) {
        InjectionClassifier.Assessment risk = classifier.assess(messages.stream().map(Message::content).toList());
        RiskAction action = policy.decide(tenantId, risk.score());

        List<SecurityAuditEntry> audit = new ArrayList<>();
        if (risk.signalCount() > 0) {
            audit.add(new SecurityAuditEntry(UUID.randomUUID(), tenantId, subject, correlationId,
                    SecurityAuditEntry.INJECTION, risk.signalCount(), risk.score(), action.name(), now));
        }
        if (action == RiskAction.BLOCK) {
            // Nothing is masked or forwarded for a blocked request; the identifiers it carried were never used.
            return new Result(List.of(), action, risk.score(), Map.of(), audit);
        }

        Map<DetectorType, Integer> counts = new EnumMap<>(DetectorType.class);
        List<String> contents = maskAcrossMessages(messages, counts);
        List<Message> masked = new ArrayList<>(messages.size());
        for (int i = 0; i < messages.size(); i++) {
            Message m = messages.get(i);
            Masker.Masked result = masker.mask(contents.get(i));
            masked.add(m.withContent(result.text()));
            result.counts().forEach((type, n) -> counts.merge(type, n, Integer::sum));
        }
        counts.forEach((type, n) -> audit.add(new SecurityAuditEntry(UUID.randomUUID(), tenantId, subject,
                correlationId, type.name(), n, null, SecurityAuditEntry.MASK, now)));
        return new Result(List.copyOf(masked), action, risk.score(), counts, audit);
    }

    /**
     * Security review: an identifier split across two messages ("4111 1111" then "1111 1111") passed the
     * per-message detectors. The messages are joined with one space and detected again; a match that spans a
     * message boundary is counted once and each fragment is replaced by the type token in its own message.
     * Matches inside a single message are left to the per-message pass, so nothing is counted twice.
     */
    private List<String> maskAcrossMessages(List<Message> messages, Map<DetectorType, Integer> counts) {
        List<String> contents = new ArrayList<>(messages.stream().map(Message::content).toList());
        if (messages.size() < 2) {
            return contents;
        }
        int[] starts = new int[contents.size()];
        StringBuilder joined = new StringBuilder();
        for (int i = 0; i < contents.size(); i++) {
            if (i > 0) {
                joined.append(' ');
            }
            starts[i] = joined.length();
            joined.append(contents.get(i));
        }
        // Per message, the ranges to replace, applied from the end so earlier offsets stay valid.
        List<List<int[]>> cuts = new ArrayList<>();
        contents.forEach(c -> cuts.add(new ArrayList<>()));
        for (PatternDetector.Match m : masker.detect(joined.toString())) {
            int first = messageAt(starts, m.start());
            int last = messageAt(starts, m.end() - 1);
            if (first == last) {
                continue;
            }
            counts.merge(m.type(), 1, Integer::sum);
            for (int i = first; i <= last; i++) {
                int from = Math.max(m.start(), starts[i]) - starts[i];
                int to = Math.min(m.end(), starts[i] + contents.get(i).length()) - starts[i];
                if (from < to) {
                    cuts.get(i).add(new int[]{from, to, m.type().ordinal()});
                }
            }
        }
        DetectorType[] types = DetectorType.values();
        for (int i = 0; i < contents.size(); i++) {
            List<int[]> ranges = cuts.get(i);
            ranges.sort((a, b) -> Integer.compare(b[0], a[0]));
            StringBuilder text = new StringBuilder(contents.get(i));
            for (int[] r : ranges) {
                text.replace(r[0], r[1], Masker.token(types[r[2]]));
            }
            contents.set(i, text.toString());
        }
        return contents;
    }

    private static int messageAt(int[] starts, int offset) {
        int index = 0;
        for (int i = 0; i < starts.length; i++) {
            if (starts[i] <= offset) {
                index = i;
            }
        }
        return index;
    }
}
