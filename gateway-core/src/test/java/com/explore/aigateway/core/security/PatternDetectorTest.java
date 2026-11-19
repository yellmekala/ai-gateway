// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 5.1. Detection and masking, named as what it is: pattern-based detection of structured
 * identifiers. The corpus has three parts and each one is a claim:
 * <ul>
 *   <li>true positives: every detector finds the identifiers it is built for, in several shapes;</li>
 *   <li>false positives: things that look like identifiers and are not (failed checksum, order
 *       numbers, UUIDs, versions) are left alone;</li>
 *   <li>known misses: forms the detectors deliberately do not catch are pinned, so the limit is a
 *       tested fact and not a surprise. If one of these starts matching, the README's scope
 *       statement needs to change with it.</li>
 * </ul>
 * All values are published test numbers or generated checksummed numbers. None belongs to anyone.
 */
@DisplayName("Pattern detectors and masking (plan 5.1)")
class PatternDetectorTest {

    private static final PatternDetector DETECTOR = new PatternDetector();
    private static final Masker MASKER = new Masker(DETECTOR);

    private static Map<DetectorType, Integer> counts(String text) {
        return MASKER.mask(text).counts();
    }

    @ParameterizedTest(name = "{0} is found as {1}")
    @CsvSource(delimiter = '|', value = {
            "Mail jane.doe+billing@example.co.uk about it | EMAIL",
            "card 4111111111111111 declined | PAYMENT_CARD",
            "card 4111 1111 1111 1111 declined | PAYMENT_CARD",
            "card 4111-1111-1111-1111 declined | PAYMENT_CARD",
            "card 4111.1111.1111.1111 declined | PAYMENT_CARD",
            "card ４１１１１１１１１１１１１１１１ fullwidth | PAYMENT_CARD",
            "card 4111​1111​1111​1111 zero-width | PAYMENT_CARD",
            "amex 378282246310005 declined | PAYMENT_CARD",
            "pay to GB82 WEST 1234 5698 7654 32 today | IBAN",
            "pay to GB82WEST12345698765432 today | IBAN",
            "pay to DE89 3704 0044 0532 0130 00 today | IBAN",
            "ssn 123-45-6789 on file | US_SSN",
            "pan ABCPE1234F on file | IN_PAN",
            "call +44 20 7946 0958 now | PHONE_INTERNATIONAL",
            "call +14155550100 now | PHONE_INTERNATIONAL"})
    void findsTheIdentifiersItIsBuiltFor(String text, DetectorType expected) {
        assertEquals(Map.of(expected, 1), counts(text));
    }

    @Test
    @DisplayName("Aadhaar numbers are found in grouped form when the Verhoeff check passes")
    void findsGroupedAadhaar() {
        String valid = aadhaarWithCheckDigit("2345 6789 012");
        assertEquals(Map.of(DetectorType.IN_AADHAAR, 1), counts("id " + valid + " end"));
        // Same digits with the check digit broken: not an Aadhaar number.
        char last = valid.charAt(valid.length() - 1);
        String broken = valid.substring(0, valid.length() - 1) + (char) ('0' + (last - '0' + 1) % 10);
        assertTrue(counts("id " + broken + " end").isEmpty());
    }

    @ParameterizedTest(name = "not an identifier: {0}")
    @ValueSource(strings = {
            "card 4111111111111112 declined",
            "order 1234567890123456 shipped",
            "ref 0000000000000",
            "build 2026-11-09 13:53:21 ok",
            "id 3f2b8c1e-4d5a-4b6c-8d7e-9f0a1b2c3d4e",
            "version 10.2.345.6789",
            "ssn 000-12-3456 and 666-12-3456 and 900-12-3456 and 123-00-4567 and 123-45-0000",
            "iban-looking GB00 WEST 1234 5698 7654 32",
            "pan-looking ABCXE1234F",
            "phone-looking +1 and +123456 and +1234567890123456789",
            "at-sign alone: user @ host and meet@noon",
            "amount 12,345,678.90 USD"})
    void leavesLookalikesAlone(String text) {
        assertTrue(counts(text).isEmpty(), () -> "unexpected match in a lookalike corpus entry: " + counts(text));
    }

    /**
     * Pinned limits. Each of these is personal data a person would call sensitive, and none of it is
     * caught. That is the honest scope of pattern-based detection.
     */
    @ParameterizedTest(name = "known miss: {0}")
    @ValueSource(strings = {
            "card in words: four one one one one one one one one one one one one one one one",
            "card split 4111 1111 / 1111 1111",
            "national phone (415) 555-0100",
            "bare nine digit ssn 123456789",
            "aadhaar without grouping 234567890124",
            "name and address: Jane Doe, 12 High Street, Leeds",
            "account described freely: my savings account at the Leeds branch",
            "obfuscated email jane dot doe at example dot com"})
    void knownMissesStayMisses(String text) {
        assertTrue(counts(text).isEmpty(), "this form is documented as undetected: " + text);
    }

    @Test
    @DisplayName("masking replaces each match with a type token and keeps the surrounding text")
    void masksWithTypeTokens() {
        Masker.Masked m = MASKER.mask("Refund 4111 1111 1111 1111 to jane@example.com, ref ORD-77.");
        assertEquals("Refund [MASKED:PAYMENT_CARD] to [MASKED:EMAIL], ref ORD-77.", m.text());
        assertEquals(Map.of(DetectorType.PAYMENT_CARD, 1, DetectorType.EMAIL, 1), m.counts());
    }

    @Test
    @DisplayName("repeated matches are counted, and two different types in one text are both found")
    void countsRepeats() {
        Map<DetectorType, Integer> c = counts("a@x.io b@y.io c@z.io and ssn 123-45-6789");
        assertEquals(3, c.get(DetectorType.EMAIL));
        assertEquals(1, c.get(DetectorType.US_SSN));
    }

    @Test
    @DisplayName("overlap: a card number is not also reported as a phone number, an IBAN is one match")
    void overlapsResolveToOneMatch() {
        assertEquals(List.of(DetectorType.IBAN),
                DETECTOR.detect("GB82 WEST 1234 5698 7654 32").stream().map(PatternDetector.Match::type).toList());
        assertEquals(List.of(DetectorType.PAYMENT_CARD),
                DETECTOR.detect("+4111111111111111").stream().map(PatternDetector.Match::type).toList());
    }

    @Test
    @DisplayName("the masked output contains none of the original identifiers")
    void maskedOutputHoldsNoOriginal() {
        String raw = "4111111111111111 jane@example.com 123-45-6789 ABCPE1234F GB82WEST12345698765432 +14155550100";
        String masked = MASKER.mask(raw).text();
        for (String original : raw.split(" ")) {
            assertFalse(masked.contains(original), "still present: a masked value");
        }
        assertEquals(6, MASKER.mask(raw).counts().values().stream().mapToInt(Integer::intValue).sum());
    }

    @Test
    @DisplayName("masking is idempotent: masked text masks to itself")
    void idempotent() {
        String once = MASKER.mask("mail jane@example.com card 4111111111111111").text();
        assertEquals(once, MASKER.mask(once).text());
    }

    @Test
    @DisplayName("no input makes detection run away: a long adversarial string finishes fast")
    void boundedWork() {
        String adversarial = "1 ".repeat(15_000) + "a".repeat(15_000) + "@" + "b.".repeat(5_000);
        long start = System.nanoTime();
        DETECTOR.detect(adversarial);
        long ms = (System.nanoTime() - start) / 1_000_000;
        assertTrue(ms < 2_000, "detection took " + ms + " ms");
    }

    @Test
    @DisplayName("results never expose the matched text: a Masked record prints counts, not content")
    void maskedToStringIsRedacted() {
        String printed = MASKER.mask("jane@example.com").toString();
        assertFalse(printed.contains("jane"));
    }

    private static String aadhaarWithCheckDigit(String elevenDigitsGrouped) {
        for (int d = 0; d <= 9; d++) {
            String candidate = elevenDigitsGrouped + d;
            if (PatternDetector.validAadhaar(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("no Verhoeff check digit found");
    }
}
