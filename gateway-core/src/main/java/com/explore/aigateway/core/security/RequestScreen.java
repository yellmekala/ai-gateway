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
        List<Message> masked = new ArrayList<>(messages.size());
        for (Message m : messages) {
            Masker.Masked result = masker.mask(m.content());
            masked.add(new Message(m.role(), result.text()));
            result.counts().forEach((type, n) -> counts.merge(type, n, Integer::sum));
        }
        counts.forEach((type, n) -> audit.add(new SecurityAuditEntry(UUID.randomUUID(), tenantId, subject,
                correlationId, type.name(), n, null, SecurityAuditEntry.MASK, now)));
        return new Result(List.copyOf(masked), action, risk.score(), counts, audit);
    }
}
