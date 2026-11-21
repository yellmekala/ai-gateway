// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.eval.judge;

import com.explore.aigateway.core.eval.judge.JudgePort;
import com.explore.aigateway.core.eval.judge.JudgePrompt;
import com.explore.aigateway.core.eval.judge.JudgeReplyParser;
import com.explore.aigateway.core.eval.judge.JudgeVerdict;
import com.explore.aigateway.core.eval.judge.Rubric;
import com.explore.aigateway.core.invocation.Message;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A judge reached through a running gateway's chat API, for calibration (14.1). Going through the gateway, not
 * straight to a provider, keeps the rule that every model call is governed and ledgered: each call here has a
 * ledger row under the idempotency key it is given, and that row is where its cost is read. This client reports
 * cost as zero and the calibration report says where to read the real figure.
 * <p>
 * The token comes from the environment and is never logged. Neither is the reply.
 */
public final class GatewayChatJudge implements JudgePort {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final URI chat;
    private final String token;

    public GatewayChatJudge(String baseUrl, String token) {
        this.chat = URI.create(baseUrl.replaceAll("/+$", "") + "/api/v1/chat");
        this.token = token;
    }

    @Override
    public Judged judge(Rubric rubric, Map<String, String> caseInput, String candidateOutput, String callKey) {
        List<Map<String, String>> messages = new ArrayList<>();
        for (Message m : JudgePrompt.messages(rubric, caseInput, candidateOutput)) {
            messages.add(Map.of("role", m.role().name(), "content", m.content()));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("taskClass", "CLASSIFICATION");
        body.put("messages", messages);
        body.put("settings", Map.of("temperature", 0, "maxOutputTokens", 64));
        try {
            HttpRequest request = HttpRequest.newBuilder(chat)
                    .timeout(Duration.ofSeconds(60))
                    .header("Authorization", "Bearer " + token)
                    .header("Idempotency-Key", callKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return new Judged(new JudgeVerdict.NotScored(JudgeVerdict.CALL_FAILED), BigDecimal.ZERO);
            }
            JsonNode output = JSON.readTree(response.body()).get("output");
            return new Judged(JudgeReplyParser.parse(rubric, output == null ? null : output.asText()), BigDecimal.ZERO);
        } catch (IOException e) {
            return new Judged(new JudgeVerdict.NotScored(JudgeVerdict.CALL_FAILED), BigDecimal.ZERO);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Judged(new JudgeVerdict.NotScored(JudgeVerdict.CALL_FAILED), BigDecimal.ZERO);
        }
    }
}
