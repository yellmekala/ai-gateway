// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.prompt;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.explore.aigateway.api.support.TestTokens;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2.4: register, list, read and diff, behind the prompt roles, scoped to the caller's tenant.
 */
@DisplayName("Prompt registry endpoints (plan 2.4)")
class PromptRegistryIT extends AbstractApiIT {

    @Autowired
    private JdbcTemplate jdbc;

    private static String owner(String tenant) {
        return TestTokens.token(tenant, "owner-1", List.of("PROMPT_OWNER"));
    }

    private static String admin(String tenant) {
        return TestTokens.token(tenant, "admin-1", List.of("PROMPT_ADMIN"));
    }

    @Test
    @DisplayName("register two versions, list them, read one, diff them")
    void registerListReadDiff() {
        String tenant = "tenant-reg-" + UUID.randomUUID();
        String token = owner(tenant);

        Reply v1 = registerPrompt(token, promptBody("recon.summary", "Summarise {{account}}."));
        Reply v2 = registerPrompt(token, promptBody("recon.summary", "Summarise {{account}}.\nKeep it short."));

        assertEquals(201, v1.status());
        assertEquals(1, v1.body().get("version").asInt());
        assertEquals("DRAFT", v1.text("status"));
        assertEquals(64, v1.text("checksum").length());
        assertEquals("/api/v1/prompts/recon.summary/versions/1", v1.headers().get("location").get(0));
        assertEquals(2, v2.body().get("version").asInt());

        Reply list = get("/api/v1/prompts", token);
        assertEquals(200, list.status());
        assertEquals(1, list.body().size());
        assertEquals(2, list.body().get(0).get("latestVersion").asInt());
        assertTrue(list.body().get(0).get("activeVersion").isNull());

        Reply versions = get("/api/v1/prompts/recon.summary/versions", token);
        assertEquals(2, versions.body().size());
        assertFalse(versions.body().get(0).has("userTemplate"), "lists carry metadata, not text");

        Reply detail = get("/api/v1/prompts/recon.summary/versions/2", token);
        assertEquals("Summarise {{account}}.\nKeep it short.", detail.text("userTemplate"));
        assertEquals("account", detail.body().get("variables").get(0).get("name").asText());

        Reply diff = get("/api/v1/prompts/recon.summary/diff?from=1&to=2", token);
        assertEquals(200, diff.status());
        JsonNode lines = diff.body().get("userTemplate");
        assertEquals("SAME", lines.get(0).get("op").asText());
        assertEquals("ADDED", lines.get(1).get("op").asText());
        assertEquals("Keep it short.", lines.get(1).get("text").asText());
        assertEquals(v1.text("checksum"), diff.text("fromChecksum"));

        Integer audits = jdbc.queryForObject(
                "SELECT count(*) FROM audit_event WHERE tenant_id = ? AND action = 'PROMPT_REGISTERED'",
                Integer.class, tenant);
        assertEquals(2, audits);
    }

    @Test
    @DisplayName("registry rules surface as 400s with the rule as the code")
    void rulesAreEnforced() {
        String token = owner("tenant-rules-" + UUID.randomUUID());

        Reply expression = registerPrompt(token, promptBody("p.expr", "Hi {{account.name}}"));
        assertEquals(400, expression.status());
        assertEquals("TEMPLATE_EXPRESSION_NOT_ALLOWED", expression.text("code"));

        Reply undeclared = registerPrompt(token, promptBody("p.undeclared", "Hi {{account}} in {{region}}"));
        assertEquals("UNDECLARED_VARIABLE", undeclared.text("code"));

        Map<String, Object> templatedSystem = new HashMap<>(promptBody("p.sys", "Hi {{account}}"));
        templatedSystem.put("systemPrompt", "You serve {{account}}.");
        assertEquals("SYSTEM_PROMPT_NOT_TEMPLATABLE",
                registerPrompt(admin("tenant-rules-x"), templatedSystem).text("code"));

        Reply badId = registerPrompt(token, promptBody("Bad Id!", "Hi {{account}}"));
        assertEquals("INVALID_PROMPT_ID", badId.text("code"));
    }

    @Test
    @DisplayName("an owner cannot introduce a system prompt; an admin can")
    void systemPromptNeedsAdmin() {
        String tenant = "tenant-sys-" + UUID.randomUUID();
        Map<String, Object> withSystem = new HashMap<>(promptBody("p.system", "Hi {{account}}"));
        withSystem.put("systemPrompt", "Answer in one sentence.");

        Reply byOwner = registerPrompt(owner(tenant), withSystem);
        assertEquals(403, byOwner.status());
        assertEquals("SYSTEM_PROMPT_REVIEW_REQUIRED", byOwner.text("code"));

        assertEquals(201, registerPrompt(admin(tenant), withSystem).status());
        // Same system prompt, new template: the owner may iterate on that.
        Map<String, Object> templateChange = new HashMap<>(withSystem);
        templateChange.put("userTemplate", "Hello {{account}}");
        assertEquals(201, registerPrompt(owner(tenant), templateChange).status());
    }

    @Test
    @DisplayName("roles: a consumer cannot register; an owner cannot read another tenant's prompt")
    void rolesAndTenantScope() {
        String tenantA = "tenant-a-" + UUID.randomUUID();
        String tenantB = "tenant-b-" + UUID.randomUUID();
        registerPrompt(owner(tenantA), promptBody("shared.name", "Hi {{account}}"));

        assertEquals(403, registerPrompt(TestTokens.consumer(tenantA), promptBody("x", "Hi {{account}}")).status());
        assertEquals(403, get("/api/v1/prompts", TestTokens.token(tenantA, "ops", List.of("GATEWAY_OPERATOR"))).status());

        Reply crossTenant = get("/api/v1/prompts/shared.name/versions/1", owner(tenantB));
        Reply missing = get("/api/v1/prompts/never.registered/versions/1", owner(tenantB));
        assertEquals(404, crossTenant.status());
        assertEquals(missing.text("code"), crossTenant.text("code"));
        assertEquals(missing.text("message"), crossTenant.text("message"));
        assertEquals(0, get("/api/v1/prompts", owner(tenantB)).body().size());

        // The same prompt id in tenant B is an independent prompt, numbered from 1.
        assertEquals(1, registerPrompt(owner(tenantB), promptBody("shared.name", "Yo {{account}}"))
                .body().get("version").asInt());
    }

    @Test
    @DisplayName("unknown fields in the register body are refused")
    void unknownFieldsAreRejected() {
        Map<String, Object> body = new HashMap<>(promptBody("p.unknown", "Hi {{account}}"));
        body.put("status", "ACTIVE");
        assertEquals(400, registerPrompt(owner("tenant-unknown"), body).status());
    }
}
