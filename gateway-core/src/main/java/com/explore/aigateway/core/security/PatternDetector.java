// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.security;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds structured identifiers in text. Pure, stateless, thread-safe.
 * <p>
 * Every detector pairs a candidate pattern with a validity check (Luhn for cards, mod 97 for IBANs,
 * Verhoeff for Aadhaar numbers, the published issuance rules for US SSNs), because a bare digit
 * pattern flags order numbers and timestamps. What the checks cannot do is read meaning: a card
 * number written in words, split across messages or obfuscated passes through. See
 * {@code PatternDetectorTest} for the pinned limits.
 * <p>
 * A {@link Match} holds offsets and a type, never the matched text, so a list of matches is safe to
 * pass around and count.
 */
public final class PatternDetector {

    public record Match(DetectorType type, int start, int end) {
    }

    private static final Pattern EMAIL = Pattern.compile(
            "[A-Za-z0-9._%+\\-]{1,64}@[A-Za-z0-9\\-]{1,63}(?:\\.[A-Za-z0-9\\-]{1,63}){0,8}\\.[A-Za-z]{2,24}");
    private static final Pattern CARD = Pattern.compile("(?<!\\d)(?:\\d[ .\\-]?){12,18}\\d(?!\\d)");
    private static final Pattern IBAN = Pattern.compile(
            "(?<![A-Za-z0-9])[A-Z]{2}\\d{2}(?: ?[A-Z0-9]{4}){2,7}(?: ?[A-Z0-9]{1,3})?(?![A-Za-z0-9])");
    private static final Pattern SSN = Pattern.compile("(?<![\\d-])(\\d{3})-(\\d{2})-(\\d{4})(?![\\d-])");
    private static final Pattern IN_PAN =
            Pattern.compile("(?<![A-Za-z0-9])[A-Z]{3}[ABCFGHLJPT][A-Z]\\d{4}[A-Z](?![A-Za-z0-9])");
    private static final Pattern AADHAAR = Pattern.compile("(?<!\\d)[2-9]\\d{3}[ \\-]\\d{4}[ \\-]\\d{4}(?!\\d)");
    private static final Pattern PHONE = Pattern.compile("(?<![\\w+])\\+\\d(?:[ \\-]?\\d){7,14}(?!\\d)");

    /** Earliest first, then longest, then type order, so overlapping candidates resolve the same way every time. */
    private static final Comparator<Match> RESOLUTION = Comparator
            .comparingInt(Match::start)
            .thenComparing(Comparator.comparingInt((Match m) -> m.end() - m.start()).reversed())
            .thenComparingInt(m -> m.type().ordinal());

    public List<Match> detect(String text) {
        List<Match> candidates = new ArrayList<>();
        collect(EMAIL, text, DetectorType.EMAIL, candidates, s -> true);
        collect(CARD, text, DetectorType.PAYMENT_CARD, candidates, PatternDetector::validCard);
        collect(IBAN, text, DetectorType.IBAN, candidates, PatternDetector::validIban);
        collect(SSN, text, DetectorType.US_SSN, candidates, PatternDetector::validSsn);
        collect(IN_PAN, text, DetectorType.IN_PAN, candidates, s -> true);
        collect(AADHAAR, text, DetectorType.IN_AADHAAR, candidates, PatternDetector::validAadhaar);
        collect(PHONE, text, DetectorType.PHONE_INTERNATIONAL, candidates, PatternDetector::validPhone);
        candidates.sort(RESOLUTION);
        List<Match> accepted = new ArrayList<>();
        int coveredUntil = -1;
        for (Match m : candidates) {
            if (m.start() >= coveredUntil) {
                accepted.add(m);
                coveredUntil = m.end();
            }
        }
        return accepted;
    }

    private static void collect(Pattern pattern, String text, DetectorType type, List<Match> out,
                                Predicate<String> valid) {
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            if (valid.test(m.group())) {
                out.add(new Match(type, m.start(), m.end()));
            }
        }
    }

    static boolean validCard(String raw) {
        String digits = raw.replaceAll("[ .\\-]", "");
        // A run of one repeated digit (all zeros passes Luhn) is a placeholder, not a card.
        return digits.length() >= 13 && digits.length() <= 19 && digits.chars().distinct().count() > 1
                && luhn(digits);
    }

    static boolean luhn(String digits) {
        int sum = 0;
        boolean doubleIt = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int d = digits.charAt(i) - '0';
            if (doubleIt) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            doubleIt = !doubleIt;
        }
        return sum % 10 == 0;
    }

    static boolean validIban(String raw) {
        String compact = raw.replace(" ", "");
        if (compact.length() < 15 || compact.length() > 34) {
            return false;
        }
        String rearranged = compact.substring(4) + compact.substring(0, 4);
        StringBuilder numeric = new StringBuilder();
        for (char c : rearranged.toCharArray()) {
            numeric.append(Character.isDigit(c) ? String.valueOf(c) : String.valueOf(c - 'A' + 10));
        }
        return new BigInteger(numeric.toString()).mod(BigInteger.valueOf(97)).intValue() == 1;
    }

    static boolean validSsn(String raw) {
        String[] parts = raw.split("-");
        int area = Integer.parseInt(parts[0]);
        int group = Integer.parseInt(parts[1]);
        int serial = Integer.parseInt(parts[2]);
        return area != 0 && area != 666 && area < 900 && group != 0 && serial != 0;
    }

    private static final int[][] VERHOEFF_D = {
            {0, 1, 2, 3, 4, 5, 6, 7, 8, 9}, {1, 2, 3, 4, 0, 6, 7, 8, 9, 5}, {2, 3, 4, 0, 1, 7, 8, 9, 5, 6},
            {3, 4, 0, 1, 2, 8, 9, 5, 6, 7}, {4, 0, 1, 2, 3, 9, 5, 6, 7, 8}, {5, 9, 8, 7, 6, 0, 4, 3, 2, 1},
            {6, 5, 9, 8, 7, 1, 0, 4, 3, 2}, {7, 6, 5, 9, 8, 2, 1, 0, 4, 3}, {8, 7, 6, 5, 9, 3, 2, 1, 0, 4},
            {9, 8, 7, 6, 5, 4, 3, 2, 1, 0}};
    private static final int[][] VERHOEFF_P = {
            {0, 1, 2, 3, 4, 5, 6, 7, 8, 9}, {1, 5, 7, 6, 2, 8, 3, 0, 9, 4}, {5, 8, 0, 3, 7, 9, 6, 1, 4, 2},
            {8, 9, 1, 6, 0, 4, 3, 5, 2, 7}, {9, 4, 5, 3, 1, 2, 6, 8, 7, 0}, {4, 2, 8, 6, 5, 7, 3, 9, 0, 1},
            {2, 7, 9, 3, 8, 0, 6, 4, 1, 5}, {7, 0, 4, 6, 9, 1, 3, 2, 5, 8}};

    /** Verhoeff check over the 12 digits, as Aadhaar numbers are issued. Grouped form only: see the pattern. */
    static boolean validAadhaar(String raw) {
        String digits = raw.replaceAll("[ \\-]", "");
        int c = 0;
        for (int i = 0; i < digits.length(); i++) {
            int digit = digits.charAt(digits.length() - 1 - i) - '0';
            c = VERHOEFF_D[c][VERHOEFF_P[i % 8][digit]];
        }
        return c == 0;
    }

    static boolean validPhone(String raw) {
        int digits = raw.replaceAll("\\D", "").length();
        return digits >= 8 && digits <= 15;
    }
}
