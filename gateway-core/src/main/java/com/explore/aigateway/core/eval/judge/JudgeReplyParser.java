// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.eval.judge;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a judge's reply strictly. The reply must contain exactly one line of the form
 * {@code SCORES relevance=4 faithfulness=5 format=3}, naming every criterion of the rubric once, each an
 * integer in range, and nothing else on that line. Anything else is not scored: a reply that is almost right
 * is not guessed at, because a guessed score would be presented as the judge's.
 */
public final class JudgeReplyParser {

    private static final Pattern LINE = Pattern.compile("(?m)^\\s*SCORES((?:\\s+[a-z_]+=-?\\d{1,3})+)\\s*$");
    private static final Pattern PAIR = Pattern.compile("([a-z_]+)=(-?\\d{1,3})");

    private JudgeReplyParser() {
    }

    public static JudgeVerdict parse(Rubric rubric, String reply) {
        if (reply == null || reply.isBlank()) {
            return new JudgeVerdict.NotScored(JudgeVerdict.UNPARSEABLE);
        }
        Matcher line = LINE.matcher(reply);
        if (!line.find()) {
            return new JudgeVerdict.NotScored(JudgeVerdict.UNPARSEABLE);
        }
        String pairs = line.group(1);
        if (line.find()) {
            return new JudgeVerdict.NotScored(JudgeVerdict.UNPARSEABLE); // two score lines: which one is meant?
        }
        Map<String, Integer> scores = new LinkedHashMap<>();
        Matcher pair = PAIR.matcher(pairs);
        while (pair.find()) {
            String key = pair.group(1);
            if (!rubric.keys().contains(key) || scores.containsKey(key)) {
                return new JudgeVerdict.NotScored(JudgeVerdict.UNPARSEABLE);
            }
            int value = Integer.parseInt(pair.group(2));
            if (value < Rubric.MIN_SCORE || value > Rubric.MAX_SCORE) {
                return new JudgeVerdict.NotScored(JudgeVerdict.OUT_OF_RANGE);
            }
            scores.put(key, value);
        }
        if (!scores.keySet().equals(rubric.keys())) {
            return new JudgeVerdict.NotScored(JudgeVerdict.MISSING_CRITERION);
        }
        return new JudgeVerdict.Scored(scores);
    }
}
