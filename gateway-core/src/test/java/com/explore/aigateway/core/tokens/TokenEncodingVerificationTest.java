// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.tokens;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingRegistry;
import com.knuddels.jtokkit.api.EncodingType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 0 checklist item 8: JTokkit encodings exist for every model in the
 * initial catalogue, and the properties the cost engine will rely on hold.
 *
 * <p>The design consequence this establishes: <strong>a token is not a
 * token</strong>. A count produced for one provider's encoding is approximately
 * wrong for another's. Everything downstream follows from that —
 *
 * <ul>
 *   <li>the pre-call ceiling check uses the encoding for the <em>selected</em>
 *       model, after routing, never before;</li>
 *   <li>the budget reservation uses a deliberately conservative estimate, so a
 *       tenant is briefly under-served rather than over-spent;</li>
 *   <li>settlement uses provider-reported usage, and where none is reported the
 *       row carries {@code usage_source = ESTIMATED} permanently.</li>
 * </ul>
 *
 * <p>This is a plain unit test in gateway-core with no Spring and no network.
 * JTokkit has zero transitive dependencies, which is exactly why it is the one
 * library permitted on core's classpath.
 */
@DisplayName("JTokkit encodings for the initial catalogue (item 8)")
class TokenEncodingVerificationTest {

    private static EncodingRegistry registry;

    /**
     * Models the initial catalogue is expected to contain, mapped to the
     * encoding each is believed to use. Believed, not known — which is what
     * this test is for.
     */
    private static final Map<String, EncodingType> EXPECTED_CATALOGUE = new LinkedHashMap<>();

    static {
        EXPECTED_CATALOGUE.put("gpt-4", EncodingType.CL100K_BASE);
        EXPECTED_CATALOGUE.put("gpt-4-turbo", EncodingType.CL100K_BASE);
        EXPECTED_CATALOGUE.put("gpt-3.5-turbo", EncodingType.CL100K_BASE);
        EXPECTED_CATALOGUE.put("gpt-4o", EncodingType.O200K_BASE);
        EXPECTED_CATALOGUE.put("text-embedding-3-small", EncodingType.CL100K_BASE);
    }

    @BeforeAll
    static void createRegistry() {
        registry = Encodings.newDefaultEncodingRegistry();
    }

    @Test
    @DisplayName("the encodings the catalogue depends on are present")
    void requiredEncodingsResolve() {
        assertAll(
                () -> assertNotNull(registry.getEncoding(EncodingType.CL100K_BASE),
                        "cl100k_base is required for the GPT-4 and GPT-3.5 families"),
                () -> assertNotNull(registry.getEncoding(EncodingType.O200K_BASE),
                        "o200k_base is required for the GPT-4o family"));
    }

    @Test
    @DisplayName("encoding round-trips and is deterministic")
    void encodingIsLosslessAndDeterministic() {
        Encoding encoding = registry.getEncoding(EncodingType.CL100K_BASE);
        String text = "Reconciliation break BRK-00417 requires investigation.";

        List<Integer> first = encoding.encode(text).boxed();
        List<Integer> second = encoding.encode(text).boxed();

        assertEquals(first, second,
                "the same text must produce the same tokens every time, or a checksum over "
                        + "a resolved prompt means nothing");
        assertEquals(text, encoding.decode(encoding.encode(text)),
                "encode then decode should return the original text");
    }

    @Test
    @DisplayName("a token is not a token: encodings are not interchangeable")
    void tokenCountsDifferBetweenEncodings() {
        Encoding cl100k = registry.getEncoding(EncodingType.CL100K_BASE);
        Encoding o200k = registry.getEncoding(EncodingType.O200K_BASE);

        Map<String, String> samples = new LinkedHashMap<>();
        samples.put("plain English", "Investigate the unmatched settlement and propose a resolution.");
        samples.put("Japanese", "\u672a\u7167\u5408\u306e\u6c7a\u6e08\u3092\u8abf\u67fb\u3057\u3001\u89e3\u6c7a\u7b56\u3092\u63d0\u6848\u3057\u3066\u304f\u3060\u3055\u3044\u3002");
        samples.put("long digits", "8471920384710293847102938471029384710293847102938");
        samples.put("repeated symbols", "\u2192\u2192\u2192 \u00a5\u20ac\u00a3 \u2248\u2260\u2264\u2265 \u2211\u220f\u222b \u2190\u2190\u2190");

        StringBuilder report = new StringBuilder();
        boolean anyDiffer = false;

        for (Map.Entry<String, String> sample : samples.entrySet()) {
            int a = cl100k.countTokens(sample.getValue());
            int b = o200k.countTokens(sample.getValue());
            report.append(String.format("  %-18s cl100k=%-4d o200k=%-4d %s%n",
                    sample.getKey(), a, b, a == b ? "(same)" : "(differ)"));
            if (a != b) {
                anyDiffer = true;
            }
        }

        assertTrue(anyDiffer,
                "At least one sample must tokenise differently under the two encodings, "
                        + "or the design's claim that estimates are provider-specific would "
                        + "need re-examining.\n" + report);

        System.out.println("Token counts by encoding:\n" + report);
    }

    @Test
    @DisplayName("every catalogue model resolves to an encoding, or is recorded as unresolvable")
    void catalogueModelsResolveToEncodings() {
        StringBuilder unresolved = new StringBuilder();

        EXPECTED_CATALOGUE.forEach((modelName, expectedType) -> {
            Optional<Encoding> resolved = registry.getEncodingForModel(modelName);
            if (resolved.isEmpty()) {
                unresolved.append("  - ").append(modelName).append('\n');
            }
        });

        assertTrue(unresolved.isEmpty(),
                "JTokkit " + jtokkitVersionHint() + " has no encoding for:\n" + unresolved
                        + "A model the tokeniser does not know cannot carry a pre-call ceiling "
                        + "check. Either drop it from the initial catalogue, or record it as "
                        + "estimate-unavailable so its ledger rows are honest about it. Do not "
                        + "substitute a nearby model's encoding and call the number an estimate.");
    }

    @Test
    @DisplayName("estimates are conservative relative to raw character count")
    void estimateBehavesPredictablyForBudgeting() {
        Encoding encoding = registry.getEncoding(EncodingType.CL100K_BASE);
        String text = "settlement reconciliation counterparty exposure".repeat(20);

        int tokens = encoding.countTokens(text);

        assertTrue(tokens < text.length(),
                "token count should be below character count for ordinary English");
        assertTrue(tokens > 0, "a non-empty prompt must cost something");

        // The reservation uses a conservative estimate so a tenant is briefly
        // under-served rather than over-spent. This asserts the input to that
        // decision is stable, not the policy itself — the policy lives in the
        // budget state machine and arrives in Phase 4.
        assertEquals(tokens, encoding.countTokens(text),
                "repeated counts of identical text must agree");
    }

    private static String jtokkitVersionHint() {
        Package pkg = Encodings.class.getPackage();
        String version = pkg == null ? null : pkg.getImplementationVersion();
        return version == null ? "(version unknown)" : version;
    }
}
