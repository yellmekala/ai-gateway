// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.eval;

import com.explore.aigateway.api.config.GatewayProperties;
import com.explore.aigateway.api.error.GatewayException;
import com.explore.aigateway.api.invocation.InvocationCommand;
import com.explore.aigateway.api.invocation.InvocationResult;
import com.explore.aigateway.api.invocation.InvocationService;
import com.explore.aigateway.core.audit.AuditAction;
import com.explore.aigateway.core.audit.AuditEvent;
import com.explore.aigateway.core.audit.AuditStore;
import com.explore.aigateway.core.eval.AssertionEvaluator;
import com.explore.aigateway.core.eval.AssertionResult;
import com.explore.aigateway.core.eval.EvalCase;
import com.explore.aigateway.core.eval.EvalDataset;
import com.explore.aigateway.core.eval.EvalPolicy;
import com.explore.aigateway.core.eval.EvalRun;
import com.explore.aigateway.core.eval.EvalScoring;
import com.explore.aigateway.core.eval.EvalStore;
import com.explore.aigateway.core.eval.judge.JudgePort;
import com.explore.aigateway.core.eval.judge.JudgeRun;
import com.explore.aigateway.core.eval.judge.JudgeScoring;
import com.explore.aigateway.core.eval.judge.JudgeStore;
import com.explore.aigateway.core.eval.judge.Rubric;
import com.explore.aigateway.core.ledger.LedgerStore;
import com.explore.aigateway.core.invocation.TaskClass;
import com.explore.aigateway.core.prompt.PromptRuleViolation;
import com.explore.aigateway.core.prompt.PromptStore;
import com.explore.aigateway.core.prompt.PromptVersion;
import com.explore.aigateway.core.tenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Registers datasets and runs a candidate prompt version against one, storing the result as promotion
 * evidence (plan 6.1 to 6.3).
 * <p>
 * Every case is a real call through {@link InvocationService}, as the caller's tenant, so it is masked,
 * budget-checked and recorded in the ledger like any other call, with the candidate's prompt id and
 * version on the row. It is the only caller that may pin a version, and it bypasses the caches.
 * <p>
 * Nothing in a run record holds model output: failing cases carry the case key, the assertion type and
 * a reason code.
 * <p>
 * <b>Infrastructure failures are not evidence.</b> A provider outage, a budget block or an exhausted
 * circuit breaker says nothing about the candidate, so such a call aborts the run without recording a
 * score. Only two outcomes score a case: an answer that is asserted on, and a risk-policy block of the
 * rendered prompt (recorded as {@code CALL_RISK_BLOCKED}, since a prompt the gateway refuses to send
 * cannot pass).
 */
@Service
public class EvalService {

    private static final Logger log = LoggerFactory.getLogger(EvalService.class);
    private static final String TARGET_TYPE = "prompt_version";
    private static final int MAX_RATE_LIMIT_WAITS = 5;

    private final PromptStore prompts;
    private final EvalStore evals;
    private final InvocationService invocations;
    private final AuditStore audit;
    private final TransactionOperations transactions;
    private final Clock clock;
    private final GatewayProperties properties;
    private final JudgeStore judges;
    private final LedgerStore ledger;

    public EvalService(PromptStore prompts, EvalStore evals, InvocationService invocations, AuditStore audit,
                       TransactionOperations transactions, Clock clock, GatewayProperties properties,
                       JudgeStore judges, LedgerStore ledger) {
        this.judges = judges;
        this.ledger = ledger;
        this.prompts = prompts;
        this.evals = evals;
        this.invocations = invocations;
        this.audit = audit;
        this.transactions = transactions;
        this.clock = clock;
        this.properties = properties;
    }

    public EvalDataset registerDataset(TenantContext caller, String promptId, int datasetVersion, List<EvalCase> cases) {
        if (prompts.listVersions(caller.tenantId(), promptId).isEmpty()) {
            throw GatewayException.notFound("Prompt");
        }
        EvalDataset dataset = new EvalDataset(promptId, datasetVersion, cases);
        Instant now = clock.instant();
        try {
            transactions.executeWithoutResult(tx -> {
                evals.insertDataset(caller.tenantId(), dataset, caller.subject(), now);
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("datasetVersion", datasetVersion);
                details.put("cases", dataset.cases().size());
                audit.append(new AuditEvent(UUID.randomUUID(), caller.tenantId(), caller.subject(),
                        AuditAction.EVAL_DATASET_REGISTERED, "eval_dataset", promptId + "#" + datasetVersion, details,
                        now));
            });
        } catch (EvalStore.DatasetExistsException e) {
            throw new GatewayException(HttpStatus.CONFLICT, "DATASET_EXISTS", e.getMessage(), null, null);
        }
        return dataset;
    }

    public EvalDataset dataset(TenantContext caller, String promptId, int datasetVersion) {
        return evals.findDataset(caller.tenantId(), promptId, datasetVersion)
                .orElseThrow(() -> GatewayException.notFound("Dataset"));
    }

    public List<Integer> datasetVersions(TenantContext caller, String promptId) {
        if (prompts.listVersions(caller.tenantId(), promptId).isEmpty()) {
            throw GatewayException.notFound("Prompt");
        }
        return evals.datasetVersions(caller.tenantId(), promptId);
    }

    public List<EvalRun> runs(TenantContext caller, String promptId, int version) {
        return evals.runsFor(caller.tenantId(), promptId, version);
    }

    public EvalRun run(TenantContext caller, String promptId, int version, int datasetVersion, TaskClass taskClass,
                       Integer requestedRepeats) {
        return run(caller, promptId, version, datasetVersion, taskClass, requestedRepeats, false).run();
    }

    /** A run and, when asked for, its advisory judge record (null otherwise). */
    public record Outcome(EvalRun run, JudgeRun judge) {
    }

    /**
     * {@code judge}: also grade each case's answer with a model (14.1, ADR-22). The deterministic run is scored and
     * stored first and is final; the judge record is written after it, in its own transaction, and promotion never
     * reads it. Answers are held in memory for the length of the run only.
     */
    public Outcome run(TenantContext caller, String promptId, int version, int datasetVersion, TaskClass taskClass,
                       Integer requestedRepeats, boolean judge) {
        if (judge && !properties.eval().judgeEnabled()) {
            throw new GatewayException(HttpStatus.UNPROCESSABLE_ENTITY, "JUDGE_DISABLED",
                    "Model-graded scoring is not enabled on this gateway.", null, null);
        }
        PromptVersion candidate = prompts.findVersion(caller.tenantId(), promptId, version)
                .orElseThrow(() -> GatewayException.notFound("Prompt version"));
        if (!candidate.contentIntact()) {
            throw new GatewayException(HttpStatus.INTERNAL_SERVER_ERROR, "PROMPT_INTEGRITY_FAILURE",
                    "This prompt version failed its integrity check.", null, null);
        }
        EvalDataset dataset = dataset(caller, promptId, datasetVersion);
        int repeats = EvalPolicy.repeatsFor(candidate.definition().settings(), requestedRepeats);

        // Before any spend: every case must fit this version's variable schema.
        List<String> incompatible = new ArrayList<>();
        for (EvalCase c : dataset.cases()) {
            try {
                candidate.resolve(c.variables());
            } catch (PromptRuleViolation e) {
                incompatible.add(c.caseKey());
            }
        }
        if (!incompatible.isEmpty()) {
            throw new GatewayException(HttpStatus.UNPROCESSABLE_ENTITY, "EVAL_DATASET_INCOMPATIBLE",
                    "These cases do not fit this version's variables, so nothing was run.", null, null)
                    .withDetails(Map.of("caseKeys", incompatible));
        }

        UUID runId = UUID.randomUUID();
        List<EvalScoring.CaseOutcome> outcomes = new ArrayList<>();
        Map<String, String> firstAnswers = new LinkedHashMap<>();
        for (EvalCase c : dataset.cases()) {
            outcomes.add(evaluateCase(caller, candidate, c, taskClass, repeats, runId, firstAnswers));
        }
        EvalScoring.Summary summary = EvalScoring.score(outcomes, properties.eval().thresholdPct());

        Instant now = clock.instant();
        EvalRun run = new EvalRun(runId, caller.tenantId(), promptId, version, candidate.checksum(), datasetVersion,
                EvalPolicy.pinned(candidate.definition().settings(), repeats), summary.passed(), summary.failed(),
                summary.scorePct(), summary.thresholdPct(), summary.promotionAllowed(), summary.failing(),
                caller.subject(), now);
        transactions.executeWithoutResult(tx -> {
            evals.insertRun(run);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("candidateVersion", version);
            details.put("candidateChecksum", candidate.checksum());
            details.put("datasetVersion", datasetVersion);
            details.put("scorePct", run.scorePct().toPlainString());
            details.put("thresholdPct", run.thresholdPct().toPlainString());
            details.put("promotionAllowed", run.promotionAllowed());
            details.put("failed", run.failed());
            audit.append(new AuditEvent(UUID.randomUUID(), caller.tenantId(), caller.subject(),
                    AuditAction.EVAL_RUN_RECORDED, TARGET_TYPE, promptId + "@" + version, details, now));
        });
        log.info("Evaluation run {} for {} v{}: {} passed, {} failed, score {} (threshold {})", runId, promptId, version,
                run.passed(), run.failed(), run.scorePct(), run.thresholdPct());
        if (!judge) {
            return new Outcome(run, null);
        }
        return new Outcome(run, judgeRun(caller, run, dataset, firstAnswers));
    }

    /** The advisory judge record for a run, or 404 if there is none (or it is another tenant's). */
    public JudgeRun judgeFor(TenantContext caller, UUID evalRunId) {
        return judges.findForEvalRun(caller.tenantId(), evalRunId)
                .orElseThrow(() -> GatewayException.notFound("Judge record"));
    }

    private JudgeRun judgeRun(TenantContext caller, EvalRun run, EvalDataset dataset, Map<String, String> answers) {
        Rubric rubric = Rubric.ANSWER_QUALITY_V1;
        JudgePort judge = new InvocationJudge(invocations, ledger, caller);
        List<JudgeScoring.CaseJudgement> judgements = new ArrayList<>();
        java.math.BigDecimal cost = java.math.BigDecimal.ZERO;
        for (EvalCase c : dataset.cases()) {
            JudgePort.Judged judged = judge.judge(rubric, c.variables(), answers.get(c.caseKey()),
                    "judge-" + run.id() + "-" + c.caseKey());
            judgements.add(new JudgeScoring.CaseJudgement(c.caseKey(), judged.verdict()));
            cost = cost.add(judged.costUsd());
        }
        JudgeScoring.Summary summary = JudgeScoring.score(rubric, judgements);
        Instant now = clock.instant();
        JudgeRun record = new JudgeRun(UUID.randomUUID(), caller.tenantId(), run.id(), rubric.id(), rubric.version(),
                summary.judged(), summary.notScored(), summary.advisoryScorePct(), cost, judgements, caller.subject(),
                now);
        transactions.executeWithoutResult(tx -> {
            judges.insert(record);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("evalRunId", run.id().toString());
            details.put("rubric", rubric.id() + "@" + rubric.version());
            details.put("judged", record.judged());
            details.put("notScored", record.notScored());
            details.put("advisoryScorePct",
                    record.advisoryScorePct() == null ? null : record.advisoryScorePct().toPlainString());
            details.put("advisory", true);
            audit.append(new AuditEvent(UUID.randomUUID(), caller.tenantId(), caller.subject(),
                    AuditAction.EVAL_JUDGE_RECORDED, TARGET_TYPE, run.promptId() + "@" + run.candidateVersion(),
                    details, now));
        });
        log.info("Judge record for evaluation run {}: {} judged, {} not scored, advisory score {}", run.id(),
                record.judged(), record.notScored(), record.advisoryScorePct());
        return record;
    }

    private EvalScoring.CaseOutcome evaluateCase(TenantContext caller, PromptVersion candidate, EvalCase c,
                                                 TaskClass taskClass, int repeats, UUID runId,
                                                 Map<String, String> firstAnswers) {
        String reason = AssertionResult.OK;
        boolean passed = true;
        for (int repeat = 1; repeat <= repeats; repeat++) {
            Answered answered = callAndAssert(caller, candidate, c, taskClass, runId, repeat);
            if (repeat == 1 && answered.output() != null) {
                firstAnswers.put(c.caseKey(), answered.output());
            }
            AssertionResult result = answered.result();
            if (!result.passed()) {
                passed = false;
                reason = result.reason();
                break;
            }
        }
        return new EvalScoring.CaseOutcome(c.caseKey(), c.assertion().type(), c.weight(), passed, reason);
    }

    /** An assertion result and the answer it was made on (null when no answer came back). Never stored. */
    private record Answered(AssertionResult result, String output) {
        @Override
        public String toString() {
            return "Answered[result=" + result + ", output=<redacted>]";
        }
    }

    private Answered callAndAssert(TenantContext caller, PromptVersion candidate, EvalCase c,
                                   TaskClass taskClass, UUID runId, int repeat) {
        String key = "eval-" + runId + "-" + c.caseKey() + "-" + repeat;
        InvocationCommand command = InvocationCommand.forEvaluation(taskClass, candidate.promptId(),
                candidate.version(), c.variables());
        for (int wait = 0; ; wait++) {
            try {
                InvocationResult result = invocations.invoke(caller, key, command);
                return new Answered(AssertionEvaluator.evaluate(c.assertion(), result.output()), result.output());
            } catch (GatewayException e) {
                if ("RATE_LIMITED".equals(e.code()) && wait < MAX_RATE_LIMIT_WAITS) {
                    // The tenant's own rate limit, hit by this run's own calls. Nothing was written, so wait and retry.
                    pause(e.retryAfterSeconds() == null ? 1 : Math.min(e.retryAfterSeconds(), 5));
                    continue;
                }
                if ("RISK_BLOCKED".equals(e.code())) {
                    return new Answered(AssertionResult.fail("CALL_RISK_BLOCKED"), null);
                }
                throw new GatewayException(HttpStatus.SERVICE_UNAVAILABLE, "EVAL_INCOMPLETE",
                        "A call failed for reasons unrelated to the candidate, so no score was recorded.", null, null)
                        .withDetails(Map.of("caseKey", c.caseKey(), "failureCode", e.code(), "repeat", repeat));
            }
        }
    }

    private static void pause(long seconds) {
        try {
            Thread.sleep(seconds * 1000);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting out the rate limit", ie);
        }
    }
}
