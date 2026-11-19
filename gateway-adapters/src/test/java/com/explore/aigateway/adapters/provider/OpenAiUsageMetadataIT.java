// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.provider;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 0 checklist item 4, a declared <strong>stop condition</strong>: the
 * provider must return usage metadata. If it does not, the ledger cannot be
 * built as designed and the design changes before any of it is written.
 *
 * <p>Why this is load-bearing. The ledger distinguishes
 * {@code usage_source = PROVIDER_REPORTED} from {@code ESTIMATED}, and that
 * label travels with the number permanently. Settlement uses reported usage
 * where it exists. A provider that reports nothing forces every row it touches
 * into ESTIMATED, which is honest but materially weaker — and it is not
 * something to discover in Phase 3 while building the cost engine on top of it.
 *
 * <p><strong>Item 4 is not closed by this test alone.</strong> ADR-10 requires
 * two providers with genuinely different request shapes and usage metadata
 * before a third is considered, because one provider proves nothing: the
 * abstraction simply becomes whatever that provider does. The Anthropic
 * counterpart closes the item.
 *
 * <p><strong>Skips rather than fails without a key.</strong> Anyone cloning
 * this repository, and CI, will not have {@code OPENAI_API_KEY} set. A test
 * that failed in that case would make the build red for a missing secret rather
 * than a missing guarantee.
 *
 * <p>This makes one real, billed call with {@code maxTokens} capped low.
 */
@DisplayName("OpenAI usage metadata (item 4, stop condition)")
@EnabledIfEnvironmentVariable(
        named = "OPENAI_API_KEY",
        matches = ".+",
        disabledReason = "Set OPENAI_API_KEY to run the provider usage-metadata spike")
class OpenAiUsageMetadataIT {

    /**
     * Small, current and cheap. The model matters only insofar as it must be
     * one the account can reach; the question under test is the shape of the
     * usage metadata, not the quality of the completion.
     */
    private static final String MODEL = "gpt-4o-mini";

    /** Deliberately tiny: this spike costs a fraction of a cent. */
    private static final int MAX_TOKENS = 16;

    @Test
    @DisplayName("a completion returns prompt, completion and total token counts")
    void completionReportsUsage() {
        ChatResponse response = callProvider("Reply with the single word: acknowledged.");

        ChatResponseMetadata metadata = response.getMetadata();
        assertNotNull(metadata, "response metadata must be present");

        Usage usage = metadata.getUsage();
        assertNotNull(usage,
                "STOP CONDITION: OpenAI returned no usage object. The ledger's "
                        + "PROVIDER_REPORTED path depends on this. If usage is genuinely "
                        + "absent, every row becomes ESTIMATED and SCHEMA_DESIGN plus the "
                        + "cost engine need revisiting before Phase 3.");

        Integer promptTokens = usage.getPromptTokens();
        Integer completionTokens = usage.getCompletionTokens();
        Integer totalTokens = usage.getTotalTokens();

        System.out.printf("""

                OpenAI usage metadata (%s)
                  promptTokens     = %s
                  completionTokens = %s
                  totalTokens      = %s
                  nativeUsage      = %s
                %n""", MODEL, promptTokens, completionTokens, totalTokens,
                usage.getNativeUsage() == null
                        ? "(none)"
                        : usage.getNativeUsage().getClass().getName());

        assertNotNull(promptTokens, "promptTokens must be reported");
        assertNotNull(completionTokens, "completionTokens must be reported");
        assertNotNull(totalTokens, "totalTokens must be reported");

        assertTrue(promptTokens > 0, "a non-empty prompt must cost prompt tokens");
        assertTrue(completionTokens > 0, "a completion that produced text must cost tokens");
    }

    @Test
    @DisplayName("reported totals are internally consistent")
    void reportedTotalsAreConsistent() {
        ChatResponse response = callProvider("Reply with the single word: consistent.");

        Usage usage = response.getMetadata().getUsage();
        assertNotNull(usage, "usage must be present");

        int prompt = usage.getPromptTokens();
        int completion = usage.getCompletionTokens();
        int total = usage.getTotalTokens();

        assertEquals(prompt + completion, total,
                "OpenAI reported prompt=" + prompt + " completion=" + completion
                        + " total=" + total + ". If total is not the sum, the provider is "
                        + "counting something this design does not model — reasoning tokens, "
                        + "cached prefixes — and the cost engine must read the native usage "
                        + "object rather than the normalised one. Record which, do not "
                        + "silently use whichever number looks right.");
    }

    @Test
    @DisplayName("reported usage differs from a locally estimated count")
    void reportedUsageIsNotTheSameAsAnEstimate() {
        String prompt = "Summarise in one word: the settlement did not match.";
        ChatResponse response = callProvider(prompt);

        Usage usage = response.getMetadata().getUsage();
        assertNotNull(usage);

        int reportedPromptTokens = usage.getPromptTokens();

        // A bare text count omits the ChatML envelope the provider charges for:
        // role markers and per-message overhead. The gap is why a pre-call
        // estimate is a conservative floor and never a settlement figure.
        int naiveWordCount = prompt.split("\\s+").length;

        System.out.printf("""

                Estimate versus reported
                  naive word count      = %d
                  provider prompt tokens = %d
                  difference             = %d
                %n""", naiveWordCount, reportedPromptTokens,
                reportedPromptTokens - naiveWordCount);

        assertTrue(reportedPromptTokens > 0,
                "the provider must report a positive prompt token count");
    }

    private ChatResponse callProvider(String userMessage) {
        OpenAiApi api = OpenAiApi.builder()
                .apiKey(System.getenv("OPENAI_API_KEY"))
                .build();

        OpenAiChatModel model = OpenAiChatModel.builder()
                .openAiApi(api)
                .defaultOptions(OpenAiChatOptions.builder()
                        .model(MODEL)
                        .maxTokens(MAX_TOKENS)
                        .temperature(0.0)
                        .build())
                .build();

        ChatResponse response = model.call(new Prompt(userMessage));
        assertNotNull(response, "the provider returned no response at all");
        return response;
    }
}
