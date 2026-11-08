package com.explore.aigateway.core.prompt;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

@DisplayName("Promotion policy (plan 2.5)")
class PromotionPolicyTest {

    private final PromptVersion v1 = version(1, PromptStatus.ACTIVE, "Hello {{name}}");
    private final PromptVersion v2 = version(2, PromptStatus.DRAFT, "Hi {{name}}");

    @Test
    void firstPromotionNeedsNoActiveVersion() {
        PromptVersion draft = version(1, PromptStatus.DRAFT, "Hello {{name}}");
        var decision = assertInstanceOf(PromotionDecision.Allowed.class,
                PromotionPolicy.decide(draft, Optional.empty(), draft.checksum(), null));
        assertNull(decision.fromVersion());
        assertEquals(PromotionDecision.Kind.PROMOTED, decision.kind());
    }

    @Test
    void promotionReplacesTheExpectedActiveVersion() {
        var decision = assertInstanceOf(PromotionDecision.Allowed.class,
                PromotionPolicy.decide(v2, Optional.of(v1), v2.checksum(), 1));
        assertEquals(1, decision.fromVersion());
    }

    @Test
    @DisplayName("checksum mismatch wins over every other check: you cannot promote what you did not review")
    void checksumIsCheckedFirst() {
        var refused = assertInstanceOf(PromotionDecision.Refused.class,
                PromotionPolicy.decide(v2, Optional.of(v1), v1.checksum(), 99));
        assertEquals(PromotionDecision.Refusal.CHECKSUM_MISMATCH, refused.reason());
    }

    @Test
    void staleExpectationIsRefused() {
        var refused = assertInstanceOf(PromotionDecision.Refused.class,
                PromotionPolicy.decide(v2, Optional.of(v1), v2.checksum(), null));
        assertEquals(PromotionDecision.Refusal.ACTIVE_VERSION_CHANGED, refused.reason());
        assertEquals(1, refused.activeVersion());
    }

    @Test
    void alreadyActiveIsRefused() {
        var refused = assertInstanceOf(PromotionDecision.Refused.class,
                PromotionPolicy.decide(v1, Optional.of(v1), v1.checksum(), 1));
        assertEquals(PromotionDecision.Refusal.ALREADY_ACTIVE, refused.reason());
    }

    @Test
    void reactivatingAFormerVersionIsARollback() {
        PromptVersion former = version(1, PromptStatus.ROLLED_BACK, "Hello {{name}}");
        PromptVersion current = version(2, PromptStatus.ACTIVE, "Hi {{name}}");
        var decision = assertInstanceOf(PromotionDecision.Allowed.class,
                PromotionPolicy.decide(former, Optional.of(current), former.checksum(), 2));
        assertEquals(PromotionDecision.Kind.ROLLED_BACK, decision.kind());
    }

    @Test
    @DisplayName("diff shows changed template lines and variable changes")
    void diffBetweenVersions() {
        PromptDefinition a = new PromptDefinition("p", "", "Line one\nHello {{name}}\nBye",
                new VariableSchema(List.of(VariableSpec.string("name", true, 10))), null);
        PromptDefinition b = new PromptDefinition("p", "", "Line one\nHi {{name}} from {{team}}\nBye",
                new VariableSchema(List.of(VariableSpec.string("name", true, 20), VariableSpec.string("team", false, 10))), null);
        PromptDiff diff = PromptDiff.between(stored(a, 1), stored(b, 2));

        assertEquals(List.of(
                new PromptDiff.Line(PromptDiff.Op.SAME, "Line one"),
                new PromptDiff.Line(PromptDiff.Op.REMOVED, "Hello {{name}}"),
                new PromptDiff.Line(PromptDiff.Op.ADDED, "Hi {{name}} from {{team}}"),
                new PromptDiff.Line(PromptDiff.Op.SAME, "Bye")), diff.userTemplate());
        assertEquals(java.util.Set.of("team"), diff.variablesAdded());
        assertEquals(java.util.Set.of("name"), diff.variablesChanged());
        assertEquals(List.of(), diff.systemPrompt());
    }

    private static PromptVersion version(int number, PromptStatus status, String template) {
        PromptDefinition d = new PromptDefinition("recon.summary", "", template,
                new VariableSchema(List.of(VariableSpec.string("name", true, 50))), null);
        return new PromptVersion(UUID.randomUUID(), "tenant", number, d.checksum(), d, status, "author",
                Instant.EPOCH, null);
    }

    private static PromptVersion stored(PromptDefinition d, int number) {
        return new PromptVersion(UUID.randomUUID(), "tenant", number, d.checksum(), d, PromptStatus.DRAFT, "author",
                Instant.EPOCH, null);
    }
}
