// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.routing;

import com.explore.aigateway.core.sensitivity.DataSensitivity;
import com.explore.aigateway.core.catalogue.ModelCatalogue;
import com.explore.aigateway.core.catalogue.ModelDescriptor;
import com.explore.aigateway.core.catalogue.ModelLifecycle;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.pricing.PriceEntry;
import com.explore.aigateway.core.provider.Capability;
import com.explore.aigateway.core.provider.ProviderId;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("A streamed call routes only to a model that can stream (plan 7.1)")
class StreamRoutingTest {

    private static final PriceEntry PRICE = new PriceEntry(UUID.randomUUID(), "m", "v", "local",
            new BigDecimal("0.001"), new BigDecimal("0.002"), null, Instant.EPOCH);

    private static ModelDescriptor model(String key, Set<Capability> capabilities) {
        return new ModelDescriptor(key, ProviderId.STUB, key, capabilities, 128000, 4096, "local",
                ModelLifecycle.ACTIVE, true, "o200k_base");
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

    private static final List<Message> MESSAGES = List.of(new Message(MessageRole.USER, "hello"));

    @Test
    @DisplayName("a chat-only model first in line is skipped for a stream and used for a plain call")
    void streamSkipsAModelThatCannotStream() {
        ModelRouter router = router(Map.of(
                "chat-only", model("chat-only", Set.of(Capability.CHAT)),
                "streams", model("streams", Set.of(Capability.CHAT, Capability.STREAMING))),
                List.of("chat-only", "streams"));

        assertEquals("chat-only", router.route(MESSAGES, GenerationSettings.DEFAULTS, Instant.now(), DataSensitivity.PUBLIC).model().modelKey());
        RoutedModel forStream = router.routeForStream(MESSAGES, GenerationSettings.DEFAULTS, Instant.now(), DataSensitivity.PUBLIC);
        assertEquals("streams", forStream.model().modelKey());
        assertTrue(forStream.reason().contains("chat-only: lacks capability STREAMING"), forStream.reason());
    }

    @Test
    @DisplayName("with no streaming model configured, a stream is refused with the reason; a plain call still works")
    void noStreamingModel() {
        ModelRouter router = router(Map.of("chat-only", model("chat-only", Set.of(Capability.CHAT))),
                List.of("chat-only"));

        router.route(MESSAGES, GenerationSettings.DEFAULTS, Instant.now(), DataSensitivity.PUBLIC);
        NoEligibleModelException refused = assertThrows(NoEligibleModelException.class,
                () -> router.routeForStream(MESSAGES, GenerationSettings.DEFAULTS, Instant.now(), DataSensitivity.PUBLIC));
        assertTrue(refused.reasons().get(0).contains("STREAMING"), refused.reasons().toString());
    }
}
