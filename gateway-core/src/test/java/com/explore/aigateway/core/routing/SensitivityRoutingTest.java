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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("Routing is filtered by clearance, for the first choice and for every failover candidate (13.2, ADR-20)")
class SensitivityRoutingTest {

    private static final PriceEntry PRICE = new PriceEntry(UUID.randomUUID(), "m", "v", "local",
            new BigDecimal("0.001"), new BigDecimal("0.002"), null, Instant.EPOCH);
    private static final List<Message> MESSAGES = List.of(new Message(MessageRole.USER, "hello"));
    private static final Instant NOW = Instant.now();

    private static ModelDescriptor model(String key, DataSensitivity max, boolean fallback) {
        return new ModelDescriptor(key, ProviderId.STUB, key, Set.of(Capability.CHAT, Capability.STREAMING), 128000,
                4096, "local", ModelLifecycle.ACTIVE, fallback, "o200k_base", max);
    }

    /** public-a, public-b (INTERNAL), private-a, private-b (RESTRICTED), in that preference order. */
    private static ModelRouter router() {
        Map<String, ModelDescriptor> models = new LinkedHashMap<>();
        models.put("public-a", model("public-a", DataSensitivity.INTERNAL, true));
        models.put("public-b", model("public-b", DataSensitivity.INTERNAL, true));
        models.put("private-a", model("private-a", DataSensitivity.RESTRICTED, true));
        models.put("private-b", model("private-b", DataSensitivity.RESTRICTED, true));
        return router(models, List.copyOf(models.keySet()));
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
    @DisplayName("a RESTRICTED call skips every model not cleared for it, whatever their order")
    void restrictedSkipsUncleared() {
        RoutedModel routed = router().route(MESSAGES, GenerationSettings.DEFAULTS, NOW, DataSensitivity.RESTRICTED);
        assertEquals("private-a", routed.model().modelKey());
        assertTrue(routed.reason().contains("public-a: not cleared for RESTRICTED"), routed.reason());
    }

    @Test
    @DisplayName("PUBLIC and INTERNAL calls keep the first configured model")
    void lowerLevelsKeepOrder() {
        assertEquals("public-a",
                router().route(MESSAGES, GenerationSettings.DEFAULTS, NOW, DataSensitivity.PUBLIC).model().modelKey());
        assertEquals("public-a",
                router().route(MESSAGES, GenerationSettings.DEFAULTS, NOW, DataSensitivity.INTERNAL).model().modelKey());
    }

    @Test
    @DisplayName("failover candidates for a RESTRICTED call are only cleared models")
    void failoverStaysInsideTheClearedSet() {
        ModelRouter router = router();
        RoutedModel primary = router.route(MESSAGES, GenerationSettings.DEFAULTS, NOW, DataSensitivity.RESTRICTED);
        List<String> fallbacks = router.fallbacksAfter(primary, MESSAGES, GenerationSettings.DEFAULTS, NOW,
                DataSensitivity.RESTRICTED).stream().map(r -> r.model().modelKey()).toList();
        assertEquals(List.of("private-b"), fallbacks);

        RoutedModel first = router.route(MESSAGES, GenerationSettings.DEFAULTS, NOW, DataSensitivity.PUBLIC);
        List<String> forPublic = router.fallbacksAfter(first, MESSAGES, GenerationSettings.DEFAULTS, NOW,
                DataSensitivity.PUBLIC).stream().map(r -> r.model().modelKey()).toList();
        assertEquals(List.of("public-b", "private-a", "private-b"), forPublic,
                "a cleared model may serve lower-level data");
    }

    @Test
    @DisplayName("no cleared model at all is a sensitivity refusal that names models and levels, never content")
    void noClearedModelIsASensitivityRefusal() {
        Map<String, ModelDescriptor> only = new LinkedHashMap<>();
        only.put("public-a", model("public-a", DataSensitivity.INTERNAL, true));
        ModelRouter router = router(only, List.of("public-a"));
        SensitivityBlockedException refused = assertThrows(SensitivityBlockedException.class,
                () -> router.route(MESSAGES, GenerationSettings.DEFAULTS, NOW, DataSensitivity.RESTRICTED));
        assertEquals(DataSensitivity.RESTRICTED, refused.level());
        assertEquals(List.of("public-a: not cleared for RESTRICTED data (declares INTERNAL)"), refused.reasons());
        assertFalse(refused.getMessage().contains("hello"));
    }

    @Test
    @DisplayName("a model missing for another reason is an ordinary no-eligible-model, not a sensitivity refusal")
    void otherReasonsStayOrdinary() {
        ModelRouter router = router(Map.of(), List.of("ghost"));
        NoEligibleModelException refused = assertThrows(NoEligibleModelException.class,
                () -> router.route(MESSAGES, GenerationSettings.DEFAULTS, NOW, DataSensitivity.RESTRICTED));
        assertFalse(refused instanceof SensitivityBlockedException);
    }

    @Test
    @DisplayName("a stream is filtered the same way")
    void streamsAreFiltered() {
        assertEquals("private-a", router().routeForStream(MESSAGES, GenerationSettings.DEFAULTS, NOW,
                DataSensitivity.RESTRICTED).model().modelKey());
    }

    @Test
    @DisplayName("narrowing is reported only when a failover model was left out for its clearance alone")
    void narrowingIsDetected() {
        ModelRouter router = router();
        RoutedModel privatePrimary = router.route(MESSAGES, GenerationSettings.DEFAULTS, NOW,
                DataSensitivity.RESTRICTED);
        assertTrue(router.failoverNarrowedBySensitivity(privatePrimary, MESSAGES, GenerationSettings.DEFAULTS, NOW,
                DataSensitivity.RESTRICTED));

        RoutedModel publicPrimary = router.route(MESSAGES, GenerationSettings.DEFAULTS, NOW, DataSensitivity.PUBLIC);
        assertFalse(router.failoverNarrowedBySensitivity(publicPrimary, MESSAGES, GenerationSettings.DEFAULTS, NOW,
                DataSensitivity.PUBLIC), "a PUBLIC call is never narrowed");

        Map<String, ModelDescriptor> lone = new LinkedHashMap<>();
        lone.put("private-a", model("private-a", DataSensitivity.RESTRICTED, true));
        ModelRouter alone = router(lone, List.of("private-a"));
        RoutedModel only = alone.route(MESSAGES, GenerationSettings.DEFAULTS, NOW, DataSensitivity.RESTRICTED);
        assertFalse(alone.failoverNarrowedBySensitivity(only, MESSAGES, GenerationSettings.DEFAULTS, NOW,
                DataSensitivity.RESTRICTED), "nothing else exists, so nothing was excluded");
    }

    @Test
    @DisplayName("a model that declares nothing is cleared for INTERNAL and never for RESTRICTED")
    void defaultClearanceIsInternal() {
        ModelDescriptor undeclared = new ModelDescriptor("m", ProviderId.STUB, "m", Set.of(Capability.CHAT), 8000, 1000,
                "local", ModelLifecycle.ACTIVE, true, "o200k_base");
        assertEquals(DataSensitivity.INTERNAL, undeclared.maxSensitivity());
    }
}
