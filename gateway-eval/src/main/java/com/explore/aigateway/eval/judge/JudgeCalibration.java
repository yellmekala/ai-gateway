// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.eval.judge;

import com.explore.aigateway.core.eval.judge.JudgePort;
import com.explore.aigateway.core.eval.judge.JudgeVerdict;
import com.explore.aigateway.core.eval.judge.Rubric;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Phase 14.1 (ADR-22): checks a judge against answers a person scored first. A judge whose scores do not track
 * the hand scores is noise, whatever it costs; this is how that is found out before anyone reads its numbers.
 * <p>
 * Per criterion: exact agreement, agreement within one point, and mean absolute error over the items the judge
 * scored; plus coverage (items scored / items asked). The sample is small and synthetic, so the figures say
 * whether a judge is usable at all on this rubric, not how good it is in general.
 */
public final class JudgeCalibration {

    public record Item(String caseKey, Map<String, String> input, String answer, Map<String, Integer> human) {
        @Override
        public String toString() {
            return "Item[caseKey=" + caseKey + "]";
        }
    }

    public record Sample(String name, int version, String rubric, String note, List<Item> items) {
        public Sample {
            items = List.copyOf(items);
        }

        public static Sample load(String resource) {
            try (InputStream in = JudgeCalibration.class.getResourceAsStream(resource)) {
                if (in == null) {
                    throw new IllegalArgumentException("no resource " + resource);
                }
                return new ObjectMapper().readValue(in, Sample.class);
            } catch (IOException e) {
                throw new IllegalStateException("cannot read " + resource, e);
            }
        }
    }

    public record CriterionAgreement(String criterion, BigDecimal exact, BigDecimal withinOne,
                                     BigDecimal meanAbsoluteError) {
    }

    /** One scored item: the hand scores and the judge's, integers only. Never the answer text. */
    public record CaseAgreement(String caseKey, Map<String, Integer> human, Map<String, Integer> judge) {
    }

    public record Report(String sample, int asked, int scored, BigDecimal coverage,
                         List<CriterionAgreement> criteria, Map<String, String> notScored,
                         BigDecimal judgeCostUsd, List<CaseAgreement> cases) {

        public String render() {
            StringBuilder b = new StringBuilder();
            b.append("sample=").append(sample).append(" asked=").append(asked).append(" scored=").append(scored)
                    .append(" coverage=").append(coverage).append(" judge-cost-usd=").append(judgeCostUsd)
                    .append('\n').append("criterion     exact   within-1  mean-abs-error\n");
            for (CriterionAgreement c : criteria) {
                b.append(String.format("%-13s %-7s %-9s %s%n", c.criterion(), c.exact(), c.withinOne(),
                        c.meanAbsoluteError()));
            }
            notScored.forEach((k, v) -> b.append("not scored: ").append(k).append(' ').append(v).append('\n'));
            b.append("case                 human (f/fmt/r)  judge (f/fmt/r)\n");
            for (CaseAgreement c : cases) {
                b.append(String.format("%-20s %-16s %s%n", c.caseKey(), triple(c.human()), triple(c.judge())));
            }
            return b.toString();
        }

        /** Scores in criterion-key order (faithfulness/format/relevance), integers only. */
        private static String triple(Map<String, Integer> scores) {
            StringBuilder t = new StringBuilder();
            scores.keySet().stream().sorted().forEach(k -> t.append(t.isEmpty() ? "" : "/").append(scores.get(k)));
            return t.toString();
        }
    }

    private JudgeCalibration() {
    }

    public static Report run(Sample sample, Rubric rubric, JudgePort judge, String keyPrefix) {
        if (!(rubric.id() + "@" + rubric.version()).equals(sample.rubric())) {
            throw new IllegalArgumentException("sample was scored against " + sample.rubric() + ", not "
                    + rubric.id() + "@" + rubric.version());
        }
        List<Map.Entry<Item, Map<String, Integer>>> scored = new ArrayList<>();
        Map<String, String> notScored = new LinkedHashMap<>();
        BigDecimal cost = BigDecimal.ZERO;
        for (Item item : sample.items()) {
            if (!item.human().keySet().equals(rubric.keys())) {
                throw new IllegalArgumentException("item " + item.caseKey() + " is not scored on every criterion");
            }
            JudgePort.Judged judged = judge.judge(rubric, item.input(), item.answer(), keyPrefix + item.caseKey());
            cost = cost.add(judged.costUsd());
            switch (judged.verdict()) {
                case JudgeVerdict.Scored s -> scored.add(Map.entry(item, s.scores()));
                case JudgeVerdict.NotScored n -> notScored.put(item.caseKey(), n.reason());
            }
        }
        List<CriterionAgreement> criteria = new ArrayList<>();
        for (String key : rubric.keys()) {
            int exact = 0;
            int withinOne = 0;
            int absError = 0;
            for (Map.Entry<Item, Map<String, Integer>> e : scored) {
                int diff = Math.abs(e.getKey().human().get(key) - e.getValue().get(key));
                exact += diff == 0 ? 1 : 0;
                withinOne += diff <= 1 ? 1 : 0;
                absError += diff;
            }
            criteria.add(new CriterionAgreement(key, ratio(exact, scored.size()), ratio(withinOne, scored.size()),
                    ratio(absError, scored.size())));
        }
        List<CaseAgreement> cases = new ArrayList<>();
        for (Map.Entry<Item, Map<String, Integer>> e : scored) {
            cases.add(new CaseAgreement(e.getKey().caseKey(), e.getKey().human(), e.getValue()));
        }
        return new Report(sample.name() + "@v" + sample.version(), sample.items().size(), scored.size(),
                ratio(scored.size(), sample.items().size()), criteria, notScored, cost, cases);
    }

    private static BigDecimal ratio(int n, int d) {
        return d == 0 ? null : BigDecimal.valueOf(n).divide(BigDecimal.valueOf(d), 4, RoundingMode.DOWN);
    }
}
