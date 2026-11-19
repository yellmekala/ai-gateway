// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.eval;

import com.explore.aigateway.api.security.TenantContextFactory;
import com.explore.aigateway.core.eval.AssertionSpec;
import com.explore.aigateway.core.eval.AssertionType;
import com.explore.aigateway.core.eval.EvalCase;
import com.explore.aigateway.core.eval.EvalDataset;
import com.explore.aigateway.core.eval.EvalRun;
import com.explore.aigateway.core.eval.EvalScoring;
import com.explore.aigateway.core.eval.judge.JudgeRun;
import com.explore.aigateway.core.eval.judge.JudgeScoring;
import com.explore.aigateway.core.eval.judge.JudgeVerdict;
import com.explore.aigateway.core.invocation.TaskClass;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Evaluation datasets and runs for a tenant's prompts. Under {@code /api/v1/prompts/**}, so the same
 * roles that may promote (PROMPT_OWNER, PROMPT_ADMIN) may evaluate. Every read is tenant-scoped.
 * <p>
 * There is no threshold, model or setting in any request body: the threshold is configuration and the
 * generation settings are the candidate version's own.
 */
@RestController
@RequestMapping("/api/v1/prompts/{promptId}")
public class EvalController {

    private final EvalService service;
    private final TenantContextFactory tenants;

    public EvalController(EvalService service, TenantContextFactory tenants) {
        this.service = service;
        this.tenants = tenants;
    }

    public record DatasetRequest(@NotEmpty @Size(max = EvalDataset.MAX_CASES) List<@Valid CaseInput> cases) {
    }

    public record CaseInput(@NotBlank @Size(max = 64) String caseKey,
                            @Size(max = 32) Map<@NotBlank @Size(max = 64) String, @NotNull @Size(max = 4_000) String> variables,
                            @NotNull @Valid AssertionInput assertion,
                            BigDecimal weight) {

        @Override
        public String toString() {
            return "CaseInput[caseKey=" + caseKey + ", variables=<redacted>]";
        }

        EvalCase toCase() {
            return new EvalCase(caseKey, variables, assertion.toSpec(), weight);
        }
    }

    public record AssertionInput(@NotNull AssertionType type, @Size(max = 500) String value, Integer number,
                                 Boolean ignoreCase, @Size(max = 20) List<@Size(max = 500) String> values) {

        AssertionSpec toSpec() {
            return new AssertionSpec(type, value, number, Boolean.TRUE.equals(ignoreCase), values);
        }
    }

    public record EvaluateRequest(@Min(1) int datasetVersion, @NotNull TaskClass taskClass,
                                  @Min(1) @Max(5) Integer repeats, Boolean judge) {
    }

    /**
     * The advisory judge record (14.1, ADR-22). {@code advisory} is always true and is in the body so no reader
     * mistakes it for promotion evidence. Integer scores and reason codes only.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record JudgeView(UUID evalRunId, boolean advisory, String rubricId, int rubricVersion, int judged,
                            int notScored, BigDecimal advisoryScorePct, BigDecimal judgeCostUsd,
                            List<Map<String, Object>> cases, Instant ranAt) {

        static JudgeView of(JudgeRun j) {
            List<Map<String, Object>> cases = new ArrayList<>();
            for (JudgeScoring.CaseJudgement c : j.cases()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("caseKey", c.caseKey());
                switch (c.verdict()) {
                    case JudgeVerdict.Scored s -> m.put("scores", new TreeMap<>(s.scores()));
                    case JudgeVerdict.NotScored n -> m.put("reason", n.reason());
                }
                cases.add(m);
            }
            return new JudgeView(j.evalRunId(), j.advisory(), j.rubricId(), j.rubricVersion(), j.judged(),
                    j.notScored(), j.advisoryScorePct(), j.judgeCostUsd(), cases, j.ranAt());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DatasetSummary(String promptId, int datasetVersion, int cases) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RunView(UUID runId, String promptId, int candidateVersion, String candidateChecksum,
                          int datasetVersion, Map<String, Object> pinnedSettings, int passed, int failed,
                          BigDecimal scorePct, BigDecimal thresholdPct, boolean promotionAllowed,
                          List<EvalScoring.FailingCase> failingCases, String ranBy, Instant ranAt,
                          JudgeView judge) {

        static RunView of(EvalRun r) {
            return of(r, null);
        }

        static RunView of(EvalRun r, JudgeRun j) {
            return new RunView(r.id(), r.promptId(), r.candidateVersion(), r.candidateChecksum(), r.datasetVersion(),
                    r.pinnedSettings(), r.passed(), r.failed(), r.scorePct(), r.thresholdPct(), r.promotionAllowed(),
                    r.failingCases(), r.ranBy(), r.ranAt(), j == null ? null : JudgeView.of(j));
        }
    }

    @PutMapping("/eval-datasets/{datasetVersion}")
    public ResponseEntity<DatasetSummary> registerDataset(@PathVariable String promptId,
                                                          @PathVariable int datasetVersion,
                                                          @Valid @RequestBody DatasetRequest request) {
        EvalDataset dataset = service.registerDataset(tenants.current(), promptId, datasetVersion,
                request.cases().stream().map(CaseInput::toCase).toList());
        return ResponseEntity.created(URI.create("/api/v1/prompts/" + promptId + "/eval-datasets/" + datasetVersion))
                .body(new DatasetSummary(promptId, datasetVersion, dataset.cases().size()));
    }

    @GetMapping("/eval-datasets")
    public List<Integer> datasetVersions(@PathVariable String promptId) {
        return service.datasetVersions(tenants.current(), promptId);
    }

    @GetMapping("/eval-datasets/{datasetVersion}")
    public DatasetSummary dataset(@PathVariable String promptId, @PathVariable int datasetVersion) {
        EvalDataset d = service.dataset(tenants.current(), promptId, datasetVersion);
        return new DatasetSummary(promptId, datasetVersion, d.cases().size());
    }

    @PostMapping("/versions/{version}/evaluate")
    public RunView evaluate(@PathVariable String promptId, @PathVariable int version,
                            @Valid @RequestBody EvaluateRequest request) {
        EvalService.Outcome o = service.run(tenants.current(), promptId, version, request.datasetVersion(),
                request.taskClass(), request.repeats(), Boolean.TRUE.equals(request.judge()));
        return RunView.of(o.run(), o.judge());
    }

    /** The advisory judge record of one run. 404 if the run was not judged, or is another tenant's. */
    @GetMapping("/eval-runs/{runId}/judge")
    public JudgeView judge(@PathVariable String promptId, @PathVariable UUID runId) {
        return JudgeView.of(service.judgeFor(tenants.current(), runId));
    }

    @GetMapping("/versions/{version}/eval-runs")
    public List<RunView> runs(@PathVariable String promptId, @PathVariable int version) {
        return service.runs(tenants.current(), promptId, version).stream().map(RunView::of).toList();
    }
}
