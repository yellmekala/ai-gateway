// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.console;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Serves the console same-origin. Two things only: the runtime config script, and the SPA fallback for the console's
 * own routes. The fallback is a whitelist ({@code /console/**}, {@code /callback}); it can never shadow
 * {@code /api/**}, {@code /actuator/**} or any other path, which keep their own answers (401 without a token).
 */
@Controller
public class ConsoleController {

    private final ConsoleUiProperties ui;
    private final ObjectMapper json;

    public ConsoleController(ConsoleUiProperties ui, ObjectMapper json) {
        this.ui = ui;
        this.json = json;
    }

    @GetMapping("/console-config.js")
    public ResponseEntity<String> config() throws JsonProcessingException {
        Map<String, String> cfg = new LinkedHashMap<>();
        putIfSet(cfg, "oidcIssuer", ui.oidcIssuer());
        putIfSet(cfg, "oidcClientId", ui.oidcClientId());
        putIfSet(cfg, "apiBase", ui.apiBase());
        // Serialised by Jackson, so a value can never break out of the string; the less-than sign is escaped too.
        String body = "window.__CONSOLE_CONFIG__=" + json.writeValueAsString(cfg).replace("<", "\\u003c") + ";\n";
        return ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.parseMediaType("text/javascript;charset=UTF-8"))
                .cacheControl(CacheControl.noStore())
                .body(body);
    }

    @GetMapping({"/console", "/console/**", "/callback"})
    public String spaFallback() {
        return "forward:/index.html";
    }

    private static void putIfSet(Map<String, String> m, String k, String v) {
        if (v != null && !v.isBlank()) m.put(k, v.trim());
    }
}
