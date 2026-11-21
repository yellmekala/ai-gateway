// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.prompt;

import com.explore.aigateway.core.eval.EvalRun;
import com.explore.aigateway.core.eval.EvalScoring;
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
                PromotionPolicy.decide(draft, Optional.empty(), draft.checksum(), null, cleared(draft).id(), Optional.of(cleared(draft))));
        assertNull(decision.fromVersion());
        assertEquals(PromotionDecision.Kind.PROMOTED, decision.kind());
    }

    @Test
    void promotionReplacesTheExpectedActiveVersion() {
        var decision = assertInstanceOf(PromotionDecision.Allowed.class,
                PromotionPolicy.decide(v2, Optional.of(v1), v2.checksum(), 1, cleared(v2).id(), Optional.of(cleared(v2))));
        assertEquals(1, decision.fromVersion());
    }

    @Test
    @DisplayName("checksum mismatch wins over every other check: you cannot promote what you did not review")
    void checksumIsCheckedFirst() {
        var refused = assertInstanceOf(PromotionDecision.Refused.class,
                PromotionPolicy.decide(v2, Optional.of(v1), v1.checksum(), 99, null, Optional.empty()));
        assertEquals(PromotionDecision.Refusal.CHECKSUM_MISMATCH, refused.reason());
    }

    @Test
    void staleExpectationIsRefused() {
        var refused = assertInstanceOf(PromotionDecision.Refused.class,
                PromotionPolicy.decide(v2, Optional.of(v1), v2.checksum(), null, cleared(v2).id(), Optional.of(cleared(v2))));
        assertEquals(PromotionDecision.Refusal.ACTIVE_VERSION_CHANGED, refused.reason());
        assertEquals(1, refused.activeVersion());
    }

    @Test
    void alreadyActiveIsRefused() {
        var refused = assertInstanceOf(PromotionDecision.Refused.class,
                PromotionPolicy.decide(v1, Optional.of(v1), v1.checksum(), 1, null, Optional.empty()));
        assertEquals(PromotionDecision.Refusal.ALREADY_ACTIVE, refused.reason());
    }

    @Test
    void reactivatingAFormerVersionIsARollback() {
        PromptVersion former = version(1, PromptStatus.ROLLED_BACK, "Hello {{name}}");
        PromptVersion current = version(2, PromptStatus.ACTIVE, "Hi {{name}}");
        var decision = assertInstanceOf(PromotionDecision.Allowed.class,
                PromotionPolicy.decide(former, Optional.of(current), former.checksum(), 2, null, Optional.empty()));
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


    // ---- the evaluation gate (plan 6.4) ---------------------------------------------------------

    @Test
    @DisplayName("a never-active version with no evaluation run named is refused")
    void evaluationIsRequired() {
        var refused = assertInstanceOf(PromotionDecision.Refused.class,
                PromotionPolicy.decide(v2, Optional.of(v1), v2.checksum(), 1, null, Optional.empty()));
        assertEquals(PromotionDecision.Refusal.EVAL_REQUIRED, refused.reason());
    }

    @Test
    @DisplayName("naming a run that does not exist for this tenant is refused")
    void unknownRunIsRefused() {
        var refused = assertInstanceOf(PromotionDecision.Refused.class,
                PromotionPolicy.decide(v2, Optional.of(v1), v2.checksum(), 1, UUID.randomUUID(), Optional.empty()));
        assertEquals(PromotionDecision.Refusal.EVAL_RUN_NOT_FOUND, refused.reason());
    }

    @Test
    @DisplayName("a run that measured other content is refused: you cannot evaluate one artifact and promote another")
    void runForDifferentContentIsRefused() {
        EvalRun run = run(v2, "0".repeat(64), true, 2);
        var refused = assertInstanceOf(PromotionDecision.Refused.class,
                PromotionPolicy.decide(v2, Optional.of(v1), v2.checksum(), 1, run.id(), Optional.of(run)));
        assertEquals(PromotionDecision.Refusal.EVAL_CHECKSUM_MISMATCH, refused.reason());
    }

    @Test
    @DisplayName("a run for another version of the prompt is refused even when the checksum matches")
    void runForOtherVersionIsRefused() {
        EvalRun run = run(v2, v2.checksum(), true, 7);
        var refused = assertInstanceOf(PromotionDecision.Refused.class,
                PromotionPolicy.decide(v2, Optional.of(v1), v2.checksum(), 1, run.id(), Optional.of(run)));
        assertEquals(PromotionDecision.Refusal.EVAL_RUN_FOR_OTHER_VERSION, refused.reason());
    }

    @Test
    @DisplayName("a failing run refuses promotion and carries its failing cases")
    void failingRunIsRefusedWithItsCases() {
        EvalRun run = new EvalRun(UUID.randomUUID(), "tenant", v2.promptId(), 2, v2.checksum(), 1, java.util.Map.of(),
                1, 1, new java.math.BigDecimal("50.00"), new java.math.BigDecimal("90.00"), false,
                List.of(new EvalScoring.FailingCase("c2", "EQUALS", "NOT_EQUAL")), "owner", Instant.EPOCH);
        var refused = assertInstanceOf(PromotionDecision.Refused.class,
                PromotionPolicy.decide(v2, Optional.of(v1), v2.checksum(), 1, run.id(), Optional.of(run)));
        assertEquals(PromotionDecision.Refusal.EVAL_NOT_PERMITTED, refused.reason());
        assertEquals(List.of(new EvalScoring.FailingCase("c2", "EQUALS", "NOT_EQUAL")), refused.failingCases());
    }

    @Test
    @DisplayName("a passing run clears the promotion and its id is returned so it can be recorded on the version")
    void passingRunClearsPromotion() {
        EvalRun run = cleared(v2);
        var allowed = assertInstanceOf(PromotionDecision.Allowed.class,
                PromotionPolicy.decide(v2, Optional.of(v1), v2.checksum(), 1, run.id(), Optional.of(run)));
        assertEquals(run.id(), allowed.evalRunId());
    }

    @Test
    @DisplayName("rolling back to a version that was active before needs no evaluation run")
    void rollbackSkipsTheGate() {
        PromptVersion former = version(1, PromptStatus.ROLLED_BACK, "Hello {{name}}");
        PromptVersion current = version(2, PromptStatus.ACTIVE, "Hi {{name}}");
        var allowed = assertInstanceOf(PromotionDecision.Allowed.class,
                PromotionPolicy.decide(former, Optional.of(current), former.checksum(), 2, null, Optional.empty()));
        assertNull(allowed.evalRunId());
    }

    @Test
    @DisplayName("the checksum check still comes before the gate")
    void checksumBeforeGate() {
        var refused = assertInstanceOf(PromotionDecision.Refused.class,
                PromotionPolicy.decide(v2, Optional.of(v1), "f".repeat(64), 1, null, Optional.empty()));
        assertEquals(PromotionDecision.Refusal.CHECKSUM_MISMATCH, refused.reason());
    }

    private static EvalRun cleared(PromptVersion v) {
        return run(v, v.checksum(), true, v.version());
    }

    private static EvalRun run(PromptVersion v, String checksum, boolean allowed, int version) {
        return new EvalRun(UUID.randomUUID(), "tenant", v.promptId(), version, checksum, 1, java.util.Map.of(),
                allowed ? 2 : 0, allowed ? 0 : 2, new java.math.BigDecimal(allowed ? "100.00" : "0.00"),
                new java.math.BigDecimal("90.00"), allowed, List.of(), "owner", Instant.EPOCH);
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
