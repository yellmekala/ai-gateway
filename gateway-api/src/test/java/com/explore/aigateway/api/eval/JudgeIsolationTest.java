// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.eval;

import com.explore.aigateway.api.config.GatewayProperties;
import com.explore.aigateway.api.error.GatewayException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Release-blocking (14.1, ADR-22): nothing on the promotion path can read a judge score. The promotion code is
 * the prompt package of the API, the core prompt package and the JDBC prompt store; none of them may name the
 * judge package, its store or its table. A source scan, because a reference is a reference however it compiles.
 */
@DisplayName("The judge score is unreachable from promotion (14.1, blocking)")
class JudgeIsolationTest {

    private static final List<String> FORBIDDEN = List.of("eval.judge", "JudgeStore", "JudgeRun", "eval_judge_score",
            "advisoryScore");

    private static final List<Path> PROMOTION_PATH = List.of(
            Path.of("src/main/java/com/explore/aigateway/api/prompt"),
            Path.of("../gateway-core/src/main/java/com/explore/aigateway/core/prompt"),
            Path.of("../gateway-adapters/src/main/java/com/explore/aigateway/adapters/persistence/prompt"));

    @Test
    void promotionCodeNeverNamesTheJudge() throws IOException {
        List<String> offences = new ArrayList<>();
        int scanned = 0;
        for (Path dir : PROMOTION_PATH) {
            assertTrue(Files.isDirectory(dir), "missing " + dir.toAbsolutePath());
            try (Stream<Path> files = Files.walk(dir)) {
                for (Path f : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                    scanned++;
                    String src = Files.readString(f);
                    for (String word : FORBIDDEN) {
                        if (src.contains(word)) {
                            offences.add(f + " names " + word);
                        }
                    }
                }
            }
        }
        assertTrue(scanned > 5, "scanned only " + scanned + " files: the paths are wrong");
        assertEquals(List.of(), offences);
    }

    @Test
    @DisplayName("asking for the judge on a gateway where it is off is refused before any call")
    void judgeOffIsRefusedBeforeAnyCall() {
        GatewayProperties properties = new GatewayProperties("p", null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null,
                new GatewayProperties.Eval(new BigDecimal("90.00"), new GatewayProperties.Eval.Judge(false)),
                null, null, null);
        // Every other collaborator is null: the refusal must come before any of them is touched.
        EvalService service = new EvalService(null, null, null, null, null, null, properties, null, null);

        GatewayException e = assertThrows(GatewayException.class,
                () -> service.run(null, "p", 1, 1, null, null, true));
        assertEquals("JUDGE_DISABLED", e.code());
        assertEquals(422, e.status().value());
    }
}
