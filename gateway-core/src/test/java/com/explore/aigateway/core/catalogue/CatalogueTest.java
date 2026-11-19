// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.catalogue;

import com.explore.aigateway.core.sensitivity.DataSensitivity;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.invocation.MessageRole;
import com.explore.aigateway.core.pricing.PriceEntry;
import com.explore.aigateway.core.provider.Capability;
import com.explore.aigateway.core.provider.ProviderId;
import com.explore.aigateway.core.routing.ModelRouter;
import com.explore.aigateway.core.routing.NoEligibleModelException;
import com.explore.aigateway.core.routing.RoutedModel;
import com.explore.aigateway.core.tokens.TokenEstimator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 3.2: catalogue semantics, against an in-memory catalogue. The SQL side, including price
 * immutability, is {@code CatalogueIT} in gateway-adapters.
 */
@DisplayName("Catalogue and model selection (plan 3.2)")
class CatalogueTest {

    private static final Instant MARCH = Instant.parse("2026-03-15T00:00:00Z");
    private static final Instant APRIL = Instant.parse("2026-04-15T00:00:00Z");
    private static final List<Message> HELLO = List.of(new Message(MessageRole.USER, "hello there"));

    private final MemoryCatalogue catalogue = new MemoryCatalogue();
    private final TokenEstimator estimator = new TokenEstimator();

    private static ModelDescriptor model(String key, ProviderId provider, ModelLifecycle lifecycle, Capability... caps) {
        return new ModelDescriptor(key, provider, key + "-remote", Set.of(caps), 8000, 1000, "global", lifecycle,
                false, "o200k_base");
    }

    private static PriceEntry price(String key, String version, Instant from, String input) {
        return new PriceEntry(UUID.randomUUID(), key, version, "global", new BigDecimal(input),
                new BigDecimal("0.002"), null, from);
    }

    private ModelRouter router(Set<ProviderId> wired, String... preference) {
        return new ModelRouter(catalogue, List.of(preference), wired, estimator);
    }

    @Test
    @DisplayName("the price in force is the latest one that has started; a future price is not used")
    void priceInForce() {
        catalogue.add(model("m1", ProviderId.STUB, ModelLifecycle.ACTIVE, Capability.CHAT));
        catalogue.add(price("m1", "2026-03", Instant.parse("2026-03-01T00:00:00Z"), "0.001"));
        catalogue.add(price("m1", "2026-04", Instant.parse("2026-04-01T00:00:00Z"), "0.003"));

        assertEquals("2026-03", router(Set.of(ProviderId.STUB), "m1").route(HELLO, null, MARCH, DataSensitivity.PUBLIC).price().pricingVersion());
        assertEquals("2026-04", router(Set.of(ProviderId.STUB), "m1").route(HELLO, null, APRIL, DataSensitivity.PUBLIC).price().pricingVersion());
    }

    @Test
    @DisplayName("the first eligible model in preference order wins, and the reason says why the others lost")
    void preferenceOrder() {
        catalogue.add(model("retired", ProviderId.STUB, ModelLifecycle.RETIRED, Capability.CHAT));
        catalogue.add(model("embed-only", ProviderId.STUB, ModelLifecycle.ACTIVE, Capability.EMBEDDING));
        catalogue.add(model("unwired", ProviderId.BEDROCK, ModelLifecycle.ACTIVE, Capability.CHAT));
        catalogue.add(model("unpriced", ProviderId.STUB, ModelLifecycle.ACTIVE, Capability.CHAT));
        catalogue.add(model("ok", ProviderId.STUB, ModelLifecycle.DEPRECATED, Capability.CHAT));
        catalogue.add(price("ok", "v1", Instant.EPOCH, "0.001"));
        catalogue.add(price("retired", "v1", Instant.EPOCH, "0.001"));

        RoutedModel routed = router(Set.of(ProviderId.STUB), "missing", "retired", "embed-only", "unwired", "unpriced", "ok")
                .route(HELLO, null, MARCH, DataSensitivity.PUBLIC);

        assertEquals("ok", routed.model().modelKey(), "deprecated still serves");
        assertTrue(routed.reason().contains("missing: not in the catalogue"));
        assertTrue(routed.reason().contains("retired: RETIRED"));
        assertTrue(routed.reason().contains("lacks capability CHAT"));
        assertTrue(routed.reason().contains("BEDROCK is not configured"));
        assertTrue(routed.reason().contains("no price in force"));
        assertTrue(routed.reason().length() <= 256, "fits the ledger column");
    }

    @Test
    @DisplayName("no eligible model is an exception naming every reason, with no request content")
    void noneEligible() {
        catalogue.add(model("m1", ProviderId.STUB, ModelLifecycle.RETIRED, Capability.CHAT));
        NoEligibleModelException e = assertThrows(NoEligibleModelException.class,
                () -> router(Set.of(ProviderId.STUB), "m1").route(HELLO, null, MARCH, DataSensitivity.PUBLIC));
        assertEquals(List.of("m1: RETIRED"), e.reasons());
        assertTrue(router(Set.of(ProviderId.STUB), "m1").eligibleModels(MARCH).isEmpty());
    }

    @Test
    @DisplayName("an input that cannot fit the context window is refused before any call")
    void contextWindow() {
        catalogue.add(model("small", ProviderId.STUB, ModelLifecycle.ACTIVE, Capability.CHAT));
        catalogue.add(price("small", "v1", Instant.EPOCH, "0.001"));
        String big = "word ".repeat(9000);
        NoEligibleModelException e = assertThrows(NoEligibleModelException.class, () -> router(Set.of(ProviderId.STUB),
                "small").route(List.of(new Message(MessageRole.USER, big)), null, MARCH, DataSensitivity.PUBLIC));
        assertTrue(e.reasons().get(0).contains("exceeds the context window"));
        assertTrue(!e.getMessage().contains("word word"), "no request text in the reason");
    }

    @Test
    @DisplayName("the estimate prices estimated input plus the output ceiling")
    void estimateUsesTheCeiling() {
        catalogue.add(model("m1", ProviderId.STUB, ModelLifecycle.ACTIVE, Capability.CHAT));
        catalogue.add(price("m1", "v1", Instant.EPOCH, "0.001"));

        RoutedModel defaults = router(Set.of(ProviderId.STUB), "m1").route(HELLO, null, MARCH, DataSensitivity.PUBLIC);
        RoutedModel capped = router(Set.of(ProviderId.STUB), "m1").route(HELLO,
                new GenerationSettings(null, null, 50, null, null), MARCH, DataSensitivity.PUBLIC);

        assertEquals(1000, defaults.outputCeiling(), "no max tokens set: the model's maximum");
        assertEquals(50, capped.outputCeiling());
        assertTrue(defaults.estimatedCost().amountUsd().compareTo(capped.estimatedCost().amountUsd()) > 0);
        assertTrue(defaults.estimatedInputTokens() > 2, "framing overhead is counted, so the estimate leans high");
    }

    @Test
    @DisplayName("descriptor invariants")
    void descriptorInvariants() {
        assertThrows(IllegalArgumentException.class, () -> new ModelDescriptor("m", ProviderId.STUB, "m", Set.of(),
                100, 200, "global", ModelLifecycle.ACTIVE, false, "o200k_base"));
    }

    private static final class MemoryCatalogue implements ModelCatalogue {
        private final Map<String, ModelDescriptor> models = new HashMap<>();
        private final List<PriceEntry> prices = new ArrayList<>();

        void add(ModelDescriptor m) {
            models.put(m.modelKey(), m);
        }

        void add(PriceEntry p) {
            prices.add(p);
        }

        @Override
        public Optional<ModelDescriptor> findModel(String modelKey) {
            return Optional.ofNullable(models.get(modelKey));
        }

        @Override
        public Optional<PriceEntry> priceInForce(String modelKey, String region, Instant at) {
            return prices.stream()
                    .filter(p -> p.modelKey().equals(modelKey) && p.region().equals(region) && !p.effectiveFrom().isAfter(at))
                    .max(Comparator.comparing(PriceEntry::effectiveFrom));
        }
    }
}
