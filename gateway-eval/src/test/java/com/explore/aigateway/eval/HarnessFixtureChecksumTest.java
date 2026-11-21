// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.eval;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Phase 14 fixtures are immutable: a figure measured on v1 must stay reproducible on v1. */
@DisplayName("Phase 14 harness fixtures are pinned")
class HarnessFixtureChecksumTest {

    @Test
    void everyPinnedFixtureMatches() throws IOException, NoSuchAlgorithmException {
        String pins = read("/HARNESS_CHECKSUMS.sha256");
        int checked = 0;
        for (String line : pins.split("\n")) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.trim().split("\\s+");
            String content = read("/" + parts[1]).replace("\r", "");
            String actual = HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
            assertEquals(parts[0], actual, parts[1] + " changed: publish v2 instead of editing v1");
            checked++;
        }
        assertTrue(checked >= 2);
    }

    private static String read(String resource) throws IOException {
        try (InputStream in = HarnessFixtureChecksumTest.class.getResourceAsStream(resource)) {
            assertNotNull(in, resource);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r", "");
        }
    }
}
