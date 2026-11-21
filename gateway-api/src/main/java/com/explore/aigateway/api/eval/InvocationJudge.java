// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.eval;

import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.api.invocation.InvocationCommand;
import com.explore.aigateway.api.invocation.InvocationResult;
import com.explore.aigateway.api.invocation.InvocationService;
import com.explore.aigateway.core.eval.judge.JudgePort;
import com.explore.aigateway.core.eval.judge.JudgePrompt;
import com.explore.aigateway.core.eval.judge.JudgeReplyParser;
import com.explore.aigateway.core.eval.judge.JudgeVerdict;
import com.explore.aigateway.core.eval.judge.Rubric;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.ledger.LedgerEntry;
import com.explore.aigateway.core.ledger.LedgerStore;
import com.explore.aigateway.core.tenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * The gateway's judge (14.1, ADR-22): one ordinary call through {@link InvocationService} as the evaluating
 * tenant. That is the point of the design: the judge is masked, screened, routed, budget-checked and rate-limited
 * like any call, and each one writes its own ledger row, whose cost is read back and summed on the judge record.
 * <p>
 * Temperature 0 and a small output cap: the reply is one line. A failed call is a reason code, never an
 * exception, so a judge outage leaves the deterministic result standing. Neither the reply nor the output is
 * logged.
 */
final class InvocationJudge implements JudgePort {

    private static final Logger log = LoggerFactory.getLogger(InvocationJudge.class);
    static final GenerationSettings SETTINGS = new GenerationSettings(BigDecimal.ZERO, null, 64, List.of(), null);

    private final InvocationService invocations;
    private final LedgerStore ledger;
    private final TenantContext caller;

    InvocationJudge(InvocationService invocations, LedgerStore ledger, TenantContext caller) {
        this.invocations = invocations;
        this.ledger = ledger;
        this.caller = caller;
    }

    @Override
    public Judged judge(Rubric rubric, Map<String, String> caseInput, String candidateOutput, String callKey) {
        if (candidateOutput == null) {
            return new Judged(new JudgeVerdict.NotScored(JudgeVerdict.NO_OUTPUT), BigDecimal.ZERO);
        }
        InvocationCommand command = new InvocationCommand(TaskClass.CLASSIFICATION,
                JudgePrompt.messages(rubric, caseInput, candidateOutput), SETTINGS);
        try {
            InvocationResult result = invocations.invoke(caller, callKey, command);
            BigDecimal cost = ledger.findById(caller.tenantId(), result.invocationId())
                    .map(LedgerEntry::actualCostUsd).orElse(null);
            return new Judged(JudgeReplyParser.parse(rubric, result.output()), cost == null ? BigDecimal.ZERO : cost);
        } catch (GatewayException e) {
            log.info("Judge call {} not scored: {}", callKey, e.code());
            return new Judged(new JudgeVerdict.NotScored(JudgeVerdict.CALL_FAILED), BigDecimal.ZERO);
        }
    }
}
