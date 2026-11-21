// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.siblingconsumer;

import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.ArrayList;
import java.util.List;

/**
 * The stand-in for the sibling project's golden path: one reconciliation break investigated in three model steps,
 * each a different task class, each through the gateway. The domain logic is the consumer's; the gateway only sees
 * three governed calls. Inputs are synthetic.
 */
public class ReconInvestigation {

    /** One step's result: what the consumer keeps (the gateway's invocation id and status), not the model's text. */
    public record Step(String taskClass, String invocationId, String status, String output, String replayOf) {
    }

    private final GatewayChatModel model;

    public ReconInvestigation(GatewayChatModel model) {
        this.model = model;
    }

    /** {@code runId} makes the idempotency keys: re-running the same investigation replays, it does not re-charge. */
    public List<Step> investigate(String runId, String breakDescription) {
        List<Step> steps = new ArrayList<>();
        steps.add(step("CLASSIFICATION", runId + "-classify", "Classify the reconciliation break as one of: TIMING, "
                + "AMOUNT_MISMATCH, MISSING_ENTRY, DUPLICATE. Reply with the label only.", breakDescription));
        steps.add(step("EXTRACTION", runId + "-extract", "Extract the amount, the currency and the counterparty as "
                + "amount|currency|counterparty.", breakDescription));
        steps.add(step("SUMMARY", runId + "-summary", "In one sentence, say what an operator should check first.",
                breakDescription));
        return steps;
    }

    private Step step(String taskClass, String key, String instruction, String input) {
        ChatResponse r = model.forTask(taskClass).call(new Prompt(List.of(new SystemMessage(instruction),
                new UserMessage(input))), key);
        return new Step(taskClass, r.getMetadata().getId(), String.valueOf((Object) r.getMetadata().get("gateway.status")),
                r.getResult().getOutput().getText(), String.valueOf((Object) r.getMetadata().get("gateway.replayOf")));
    }
}
