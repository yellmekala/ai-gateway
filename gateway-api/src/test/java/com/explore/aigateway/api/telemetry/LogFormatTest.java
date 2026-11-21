// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.telemetry;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 10.3. The shipped {@code application.yml} writes ECS JSON to the console: one object per line, parseable,
 * with the level, the logger, the service name, the process and the thread, plus the trace and span ids when a span is
 * current. {@code GATEWAY_LOG_FORMAT=} (empty) gives plain text.
 * <p>
 * Method: start a minimal Spring Boot application (no web server, no database, no auto-configuration) on the real
 * {@code application.yml}, log through it, and parse what reached standard output. Nothing here is a formatter of
 * this project's own: the test proves the configuration is on and that a trace id placed in the logging context
 * reaches the line, which is how a log is joined to a trace. That a line carries no payload is
 * {@code PayloadLeakageIT}'s job.
 */
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Console logs are ECS JSON by default and plain text on request (10.3)")
class LogFormatTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Logger LOG = LoggerFactory.getLogger("com.explore.aigateway.api.telemetry.LogFormatTest");

    @Configuration(proxyBeanMethods = false)
    static class Minimal {
    }

    /**
     * Spring Boot does not reconfigure Logback while it is marked as initialised by another application context that is
     * still open, and the test context cache keeps contexts open in the surefire JVM. Without this, each test here
     * would inherit whatever format an earlier test's context set. Production runs one application per JVM; this is
     * test isolation. Found by the full build: the class passed when run alone.
     */
    @org.junit.jupiter.api.BeforeEach
    void releaseLoggingFromEarlierContexts() {
        org.springframework.boot.logging.LoggingSystem.get(LogFormatTest.class.getClassLoader()).cleanUp();
    }

    private static void runAndLog(String... properties) {
        List<String> all = new ArrayList<>(List.of("spring.main.banner-mode=off", "spring.application.name=ai-gateway"));
        all.addAll(List.of(properties));
        try (var context = new SpringApplicationBuilder(Minimal.class).web(WebApplicationType.NONE)
                .properties(all.toArray(String[]::new)).run()) {
            MDC.put("traceId", "0af7651916cd43dd8448eb211c80319c");
            MDC.put("spanId", "b7ad6b7169203331");
            try {
                LOG.info("format-check invocation 4f5a done");
                LOG.warn("format-check with failure", new IllegalStateException("provider said no"));
            } finally {
                MDC.clear();
            }
        }
    }

    private static JsonNode lineWith(CapturedOutput output, String text) throws Exception {
        for (String line : output.getAll().split("\\R")) {
            if (line.contains(text) && line.startsWith("{")) {
                return JSON.readTree(line);
            }
        }
        throw new AssertionError("no JSON line containing '" + text + "' in:\n" + output.getAll());
    }

    @Test
    @DisplayName("by default a log call is one JSON object with ECS fields, the service name and the trace and span ids")
    void ecsByDefault(CapturedOutput output) throws Exception {
        runAndLog();

        JsonNode line = lineWith(output, "format-check invocation");
        assertEquals("format-check invocation 4f5a done", line.get("message").asText());
        assertNotNull(line.get("@timestamp"));
        assertEquals("INFO", line.at("/log/level").asText());
        assertEquals("com.explore.aigateway.api.telemetry.LogFormatTest", line.at("/log/logger").asText());
        assertEquals("ai-gateway", line.at("/service/name").asText());
        assertTrue(line.at("/process/pid").isNumber());
        assertFalse(line.at("/process/thread/name").asText().isEmpty());
        assertNotNull(line.at("/ecs/version").asText());
        assertEquals("0af7651916cd43dd8448eb211c80319c", line.get("traceId").asText(),
                "the trace id in the logging context reaches the line");
        assertEquals("b7ad6b7169203331", line.get("spanId").asText());
    }

    @Test
    @DisplayName("an exception is fields of the same object, not extra lines, so one event is one line")
    void exceptionStaysInOneLine(CapturedOutput output) throws Exception {
        runAndLog();

        JsonNode line = lineWith(output, "format-check with failure");
        assertEquals("WARN", line.at("/log/level").asText());
        assertEquals("java.lang.IllegalStateException", line.at("/error/type").asText());
        assertTrue(line.at("/error/stack_trace").asText().contains("IllegalStateException"));
        long jsonLines = output.getAll().lines().filter(l -> l.startsWith("{")).count();
        long otherLines = output.getAll().lines().filter(l -> l.contains("format-check") && !l.startsWith("{")).count();
        assertTrue(jsonLines >= 2);
        assertEquals(0, otherLines, "no log event spilled onto a line that is not JSON");
    }

    @Test
    @DisplayName("GATEWAY_LOG_FORMAT= (empty) gives plain text for reading by eye")
    void plainTextOnRequest(CapturedOutput output) {
        runAndLog("GATEWAY_LOG_FORMAT=");

        String line = output.getAll().lines().filter(l -> l.contains("format-check invocation")).findFirst()
                .orElseThrow(() -> new AssertionError(output.getAll()));
        assertFalse(line.startsWith("{"), "plain text is not a JSON object: " + line);
        assertTrue(line.contains("INFO"));
    }
}
