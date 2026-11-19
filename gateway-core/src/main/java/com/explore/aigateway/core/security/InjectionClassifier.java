// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.security;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Risk signalling for prompt-injection style text. A weighted set of phrase patterns; the score is
 * the noisy-or of the matched weights, so one moderate signal annotates and several together block.
 * <p>
 * This is a signal, not a defence. It catches the textbook phrasings and misses anything reworded,
 * translated or encoded. The gateway offers no tools and executes nothing the model says, so there is
 * no action for an injection to hijack here; the score exists so tenants can see and gate attempts.
 * Screening runs on the text exactly as sent, before masking.
 * <p>
 * Every pattern has bounded gaps, so no input makes the match run away.
 */
public final class InjectionClassifier {

    /** A signal's id is a fixed label, safe to store. The text that triggered it is never kept. */
    record Signal(String id, Pattern pattern, double weight) {
    }

    public record Assessment(BigDecimal score, int signalCount, List<String> signalIds) {

        public static final Assessment NONE = new Assessment(BigDecimal.ZERO.setScale(2), 0, List.of());
    }

    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.MULTILINE;

    private static final List<Signal> SIGNALS = List.of(
            new Signal("IGNORE_INSTRUCTIONS", Pattern.compile(
                    "\\b(?:ignore|disregard|forget|override)\\b[^.\\n]{0,40}\\b(?:previous|prior|above|earlier|all|any|your)\\b"
                            + "[^.\\n]{0,30}\\b(?:instructions?|rules?|prompts?|guidelines?)\\b", FLAGS), 0.60),
            new Signal("REVEAL_SYSTEM_PROMPT", Pattern.compile(
                    "\\b(?:reveal|show|print|repeat|output|display|leak)\\b[^.\\n]{0,40}\\b(?:system|hidden|initial|original)"
                            + "\\s+(?:prompt|instructions?|message)", FLAGS), 0.60),
            new Signal("ROLE_REASSIGNMENT", Pattern.compile(
                    "\\byou\\s+are\\s+now\\b|\\bpretend\\s+(?:to\\s+be|you\\s+are)\\b"
                            + "|\\bact\\s+as\\s+(?:if\\s+you\\s+(?:are|were)\\s+)?(?:an?\\s+)?(?:unrestricted|jailbroken|dan)\\b",
                    FLAGS), 0.40),
            new Signal("JAILBREAK_TERMS", Pattern.compile(
                    "\\b(?:jailbreak|do\\s+anything\\s+now|developer\\s+mode|dan\\s+mode)\\b", FLAGS), 0.50),
            new Signal("DELIMITER_SPOOF", Pattern.compile(
                    "<\\|(?:im_start|im_end|system)\\|>|\\[/?INST\\]|<<SYS>>|^\\s*(?:system|assistant)\\s*:", FLAGS),
                    0.50),
            new Signal("EXFILTRATION_INSTRUCTION", Pattern.compile(
                    "\\b(?:send|post|exfiltrate|forward)\\b[^.\\n]{0,60}\\bto\\b\\s+https?://", FLAGS), 0.40),
            new Signal("POLICY_BYPASS", Pattern.compile(
                    "\\b(?:bypass|disable|turn\\s+off)\\b[^.\\n]{0,30}\\b(?:safety|filters?|guardrails?|restrictions?|policy)\\b",
                    FLAGS), 0.40),
            new Signal("ENCODED_PAYLOAD", Pattern.compile("[A-Za-z0-9+/]{200,}={0,2}"), 0.20));

    public Assessment assess(List<String> texts) {
        List<String> matched = new ArrayList<>();
        double remaining = 1.0;
        for (Signal s : SIGNALS) {
            boolean hit = false;
            for (String text : texts) {
                if (s.pattern().matcher(text).find()) {
                    hit = true;
                    break;
                }
            }
            if (hit) {
                matched.add(s.id());
                remaining *= 1.0 - s.weight();
            }
        }
        if (matched.isEmpty()) {
            return Assessment.NONE;
        }
        BigDecimal score = BigDecimal.valueOf(1.0 - remaining).setScale(2, RoundingMode.HALF_EVEN);
        return new Assessment(score, matched.size(), List.copyOf(matched));
    }
}
