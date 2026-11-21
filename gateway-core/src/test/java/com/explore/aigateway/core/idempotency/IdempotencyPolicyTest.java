// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.idempotency;

import com.explore.aigateway.core.idempotency.IdempotencyPolicy.KeyAction;
import com.explore.aigateway.core.invocation.InvocationStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

@DisplayName("Idempotency policy")
class IdempotencyPolicyTest {

    private final IdempotencyPolicy policy = new IdempotencyPolicy(Duration.ofHours(24));

    private IdempotencyRecord existing(IdempotencyState state) {
        return new IdempotencyRecord("t1", "k1", "f".repeat(64), state, null, Instant.EPOCH, Instant.EPOCH);
    }

    @Test
    @DisplayName("a different body under the same key is a mismatch whatever the state")
    void mismatchWinsOverState() {
        for (IdempotencyState state : IdempotencyState.values()) {
            assertInstanceOf(ClaimOutcome.FingerprintMismatch.class,
                    policy.onConflict(existing(state), "a".repeat(64)));
        }
    }

    @Test
    @DisplayName("same body maps each state to its own outcome")
    void sameBodyByState() {
        String fp = "f".repeat(64);
        assertInstanceOf(ClaimOutcome.InProgress.class, policy.onConflict(existing(IdempotencyState.IN_PROGRESS), fp));
        assertInstanceOf(ClaimOutcome.Completed.class, policy.onConflict(existing(IdempotencyState.COMPLETED), fp));
        assertInstanceOf(ClaimOutcome.PreviouslyUnknown.class,
                policy.onConflict(existing(IdempotencyState.UNKNOWN_OUTCOME), fp));
    }

    @Test
    @DisplayName("unknown outcomes hold the key; never-sent calls release it")
    void keyActions() {
        assertEquals(KeyAction.MARK_UNKNOWN, policy.actionFor(InvocationStatus.UNKNOWN_OUTCOME));
        assertEquals(KeyAction.MARK_UNKNOWN, policy.actionFor(InvocationStatus.PARTIAL_STREAM));
        assertEquals(KeyAction.RELEASE, policy.actionFor(InvocationStatus.NOT_SENT));
        assertEquals(KeyAction.COMPLETE, policy.actionFor(InvocationStatus.OK));
        assertEquals(KeyAction.COMPLETE, policy.actionFor(InvocationStatus.PROVIDER_CONTRACT_FAILURE));
    }
}
