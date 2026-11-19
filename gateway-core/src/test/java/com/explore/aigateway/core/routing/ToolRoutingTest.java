// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.routing;

import com.explore.aigateway.core.catalogue.ModelCatalogue;
import com.explore.aigateway.core.catalogue.ModelDescriptor;
import com.explore.aigateway.core.catalogue.ModelLifecycle;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.pricing.PriceEntry;
import com.explore.aigateway.core.provider.Capability;
import com.explore.aigateway.core.provider.ProviderId;
import com.explore.aigateway.core.sensitivity.DataSensitivity;
import com.explore.aigateway.core.tokens.TokenEstimator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("An agent tool step routes only to a model that declares tool calling (D1.3.1)")
class ToolRoutingTest {

    private static final PriceEntry PRICE = new PriceEntry(UUID.randomUUID(), "m", "v", "local",
            new BigDecimal("0.001"), new BigDecimal("0.002"), null, Instant.EPOCH);
    private static final List<Message> MESSAGES = List.of(new Message(MessageRole.USER, "hello"));

    private static ModelDescriptor model(String key, Set<Capability> capabilities, DataSensitivity max) {
        return new ModelDescriptor(key, ProviderId.STUB, key, capabilities, 128000, 4096, "local",
                ModelLifecycle.ACTIVE, true, "o200k_base", max);
    }

    private static ModelRouter router(Map<String, ModelDescriptor> models, List<String> preference) {
        ModelCatalogue catalogue = new ModelCatalogue() {
            @Override
            public Optional<ModelDescriptor> findModel(String modelKey) {
                return Optional.ofNullable(models.get(modelKey));
            }

            @Override
            public Optional<PriceEntry> priceInForce(String modelKey, String region, Instant at) {
                return Optional.of(PRICE);
            }
        };
        return new ModelRouter(catalogue, preference, Set.of(ProviderId.STUB), new TokenEstimator());
    }

    @Test
    @DisplayName("a chat-only model first in line is skipped for a tool step, with the capability named")
    void toolStepSkipsAModelWithoutTools() {
        ModelRouter router = router(Map.of(
                "chat-only", model("chat-only", Set.of(Capability.CHAT), DataSensitivity.INTERNAL),
                "tools", model("tools", Set.of(Capability.CHAT, Capability.TOOL_CALLING), DataSensitivity.INTERNAL)),
                List.of("chat-only", "tools"));

        assertEquals("chat-only", router.route(MESSAGES, GenerationSettings.DEFAULTS, Instant.now(),
                DataSensitivity.PUBLIC).model().modelKey());
        RoutedModel routed = router.routeForTools(MESSAGES, GenerationSettings.DEFAULTS, Instant.now(),
                DataSensitivity.PUBLIC);
        assertEquals("tools", routed.model().modelKey());
        assertTrue(routed.reason().contains("chat-only: lacks capability TOOL_CALLING"), routed.reason());
    }

    @Test
    @DisplayName("no tool-capable model: ToolsNotSupportedException, while a plain call still routes")
    void noToolModel() {
        ModelRouter router = router(Map.of("chat-only",
                model("chat-only", Set.of(Capability.CHAT, Capability.STREAMING), DataSensitivity.INTERNAL)),
                List.of("chat-only"));

        router.route(MESSAGES, GenerationSettings.DEFAULTS, Instant.now(), DataSensitivity.PUBLIC);
        ToolsNotSupportedException refused = assertThrows(ToolsNotSupportedException.class,
                () -> router.routeForTools(MESSAGES, GenerationSettings.DEFAULTS, Instant.now(),
                        DataSensitivity.PUBLIC));
        assertTrue(refused.reasons().get(0).contains("TOOL_CALLING"), refused.reasons().toString());
    }

    @Test
    @DisplayName("sensitivity refuses before the tool capability: a RESTRICTED step with no cleared model is SENSITIVITY_BLOCKED")
    void sensitivityWinsOverTools() {
        ModelRouter router = router(Map.of(
                "public-tools", model("public-tools", Set.of(Capability.CHAT, Capability.TOOL_CALLING),
                        DataSensitivity.INTERNAL)),
                List.of("public-tools"));

        assertThrows(SensitivityBlockedException.class, () -> router.routeForTools(MESSAGES,
                GenerationSettings.DEFAULTS, Instant.now(), DataSensitivity.RESTRICTED));
    }

    @Test
    @DisplayName("failover for a tool step never lands on a model that cannot take tools")
    void failoverStaysToolCapable() {
        ModelRouter router = router(Map.of(
                "primary", model("primary", Set.of(Capability.CHAT, Capability.TOOL_CALLING), DataSensitivity.INTERNAL),
                "chat-only", model("chat-only", Set.of(Capability.CHAT), DataSensitivity.INTERNAL),
                "backup", model("backup", Set.of(Capability.CHAT, Capability.TOOL_CALLING), DataSensitivity.INTERNAL)),
                List.of("primary", "chat-only", "backup"));
        RoutedModel primary = router.routeForTools(MESSAGES, GenerationSettings.DEFAULTS, Instant.now(),
                DataSensitivity.PUBLIC);

        List<String> forTools = router.fallbacksAfter(primary, MESSAGES, GenerationSettings.DEFAULTS, Instant.now(),
                DataSensitivity.PUBLIC, true).stream().map(r -> r.model().modelKey()).toList();
        List<String> plain = router.fallbacksAfter(primary, MESSAGES, GenerationSettings.DEFAULTS, Instant.now(),
                DataSensitivity.PUBLIC).stream().map(r -> r.model().modelKey()).toList();

        assertEquals(List.of("backup"), forTools);
        assertFalse(forTools.contains("chat-only"));
        assertEquals(List.of("chat-only", "backup"), plain, "a plain call's failover is unchanged");
    }
}
