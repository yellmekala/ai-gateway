// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.console;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("Console runtime config script")
class ConsoleControllerTest {

    @Test
    @DisplayName("configured issuer and client are emitted as a JS assignment, no-store")
    void emitsConfig() throws Exception {
        var r = new ConsoleController(new ConsoleUiProperties("https://auth.example/realms/platform", "gateway-console", null),
                new ObjectMapper()).config();
        assertEquals("window.__CONSOLE_CONFIG__={\"oidcIssuer\":\"https://auth.example/realms/platform\",\"oidcClientId\":\"gateway-console\"};\n",
                r.getBody());
        assertTrue(r.getHeaders().getCacheControl().contains("no-store"));
    }

    @Test
    @DisplayName("blank settings give an empty object; markup characters are escaped")
    void emptyAndEscaped() throws Exception {
        assertEquals("window.__CONSOLE_CONFIG__={};\n",
                new ConsoleController(new ConsoleUiProperties("", " ", null), new ObjectMapper()).config().getBody());
        String body = new ConsoleController(new ConsoleUiProperties("x</script>", null, null), new ObjectMapper()).config().getBody();
        assertFalse(body.contains("</script>"));
    }
}
