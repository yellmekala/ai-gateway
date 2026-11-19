// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.routing;

import com.explore.aigateway.core.catalogue.ModelCatalogue;
import com.explore.aigateway.core.catalogue.ModelDescriptor;
import com.explore.aigateway.core.cost.Cost;
import com.explore.aigateway.core.cost.CostEngine;
import com.explore.aigateway.core.invocation.GenerationSettings;
import com.explore.aigateway.core.invocation.Message;
import com.explore.aigateway.core.pricing.PriceEntry;
import com.explore.aigateway.core.provider.Capability;
import com.explore.aigateway.core.provider.ProviderId;
import com.explore.aigateway.core.sensitivity.DataSensitivity;
import com.explore.aigateway.core.tokens.TokenEstimator;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Picks the model for a call from an operator-configured preference list.
 * <p>
 * Consumers never name a model (ADR-6); the operator orders the candidates and the catalogue decides
 * which of them can serve right now. A candidate is eligible when it exists, is not retired, has the
 * required capabilities, its provider is wired in this deployment, a price is in force for its region,
 * and the estimated input fits its context window. The first eligible candidate wins.
 * <p>
 * No cost-based ranking. Failover candidates (Phase 4) come from {@link #fallbacksAfter}: later models in
 * the same preference list that are marked fallback-eligible.
 * <p>
 * <b>Sensitivity (ADR-20).</b> Every call names the level of the data it carries, and a model is eligible only if it
 * declares clearance for that level. The check is one more eligibility condition, applied in the same place for the
 * first choice and for every failover candidate, so failover cannot leave the cleared set. There is deliberately no
 * overload without a level: a caller must decide.
 */
public final class ModelRouter {

    static final Set<Capability> CHAT_ONLY = Set.of(Capability.CHAT);
    static final Set<Capability> CHAT_AND_STREAMING = Set.of(Capability.CHAT, Capability.STREAMING);
    static final Set<Capability> CHAT_AND_TOOLS = Set.of(Capability.CHAT, Capability.TOOL_CALLING);
    /** The order a missing capability is named in a reason: the first one missing is the one reported. */
    private static final List<Capability> REPORT_ORDER = List.of(Capability.CHAT, Capability.STREAMING,
            Capability.TOOL_CALLING);

    private final ModelCatalogue catalogue;
    private final List<String> preference;
    private final Set<ProviderId> wiredProviders;
    private final TokenEstimator estimator;

    public ModelRouter(ModelCatalogue catalogue, List<String> preference, Set<ProviderId> wiredProviders,
                       TokenEstimator estimator) {
        this.catalogue = Objects.requireNonNull(catalogue, "catalogue");
        this.preference = List.copyOf(preference);
        this.wiredProviders = Set.copyOf(wiredProviders);
        this.estimator = Objects.requireNonNull(estimator, "estimator");
        if (this.preference.isEmpty()) {
            throw new IllegalArgumentException("at least one model must be configured");
        }
    }

    public RoutedModel route(List<Message> messages, GenerationSettings settings, Instant at,
                             DataSensitivity level) {
        return route(messages, settings, at, CHAT_ONLY, level);
    }

    /** A streamed call also needs {@link Capability#STREAMING}; a model that cannot stream is not a candidate. */
    public RoutedModel routeForStream(List<Message> messages, GenerationSettings settings, Instant at,
                                      DataSensitivity level) {
        return route(messages, settings, at, CHAT_AND_STREAMING, level);
    }

    /**
     * D1.3.1: an agent tool step needs a model whose catalogue row declares {@link Capability#TOOL_CALLING}. When the
     * only models that would otherwise serve lack it, the refusal is {@link ToolsNotSupportedException}, not a
     * generic "no eligible model". Sensitivity still refuses first: a level no model is cleared for is the stronger
     * reason.
     */
    public RoutedModel routeForTools(List<Message> messages, GenerationSettings settings, Instant at,
                                     DataSensitivity level) {
        return route(messages, settings, at, CHAT_AND_TOOLS, level);
    }

    private RoutedModel route(List<Message> messages, GenerationSettings settings, Instant at,
                              Set<Capability> required, DataSensitivity level) {
        GenerationSettings s = settings == null ? GenerationSettings.DEFAULTS : settings;
        Trace trace = new Trace();
        for (String key : preference) {
            Optional<RoutedModel> routed = tryRoute(key, messages, s, at, trace, false, required, level);
            if (routed.isPresent()) {
                return routed.get();
            }
        }
        // A model that would have served but is not cleared: the refusal is about sensitivity, not availability.
        if (trace.sensitivityRejected) {
            throw new SensitivityBlockedException(trace.reasons, level);
        }
        if (trace.toolsRejected) {
            throw new ToolsNotSupportedException(trace.reasons);
        }
        throw new NoEligibleModelException(trace.reasons);
    }

    /**
     * Candidates to fail over to after {@code primary}, in preference order. Only models marked
     * {@code fallback_eligible} qualify. The caller decides whether a failure permits failover at
     * all: only NOT_SENT and RETRYABLE_FAILURE do, never an unknown outcome (ADR-12).
     */
    public List<RoutedModel> fallbacksAfter(RoutedModel primary, List<Message> messages, GenerationSettings settings,
                                            Instant at, DataSensitivity level) {
        return fallbacksAfter(primary, messages, settings, at, level, false);
    }

    /** As above; {@code tools} limits failover to models that can take tools, so a tool step never lands on one that cannot. */
    public List<RoutedModel> fallbacksAfter(RoutedModel primary, List<Message> messages, GenerationSettings settings,
                                            Instant at, DataSensitivity level, boolean tools) {
        Set<Capability> required = tools ? CHAT_AND_TOOLS : CHAT_ONLY;
        GenerationSettings s = settings == null ? GenerationSettings.DEFAULTS : settings;
        List<RoutedModel> fallbacks = new ArrayList<>();
        boolean afterPrimary = false;
        for (String key : preference) {
            if (key.equals(primary.model().modelKey())) {
                afterPrimary = true;
                continue;
            }
            if (afterPrimary) {
                tryRoute(key, messages, s, at, new Trace(), true, required, level).ifPresent(fallbacks::add);
            }
        }
        return fallbacks;
    }

    /**
     * True when a model that could have been a failover target was left out only because it is not cleared for
     * {@code level}: it passes every other test, and would pass this one at {@link DataSensitivity#PUBLIC}. The
     * caller uses it to say, after the cleared models failed to send, that the refusal is a sensitivity refusal.
     */
    public boolean failoverNarrowedBySensitivity(RoutedModel primary, List<Message> messages,
                                                 GenerationSettings settings, Instant at, DataSensitivity level) {
        if (level == DataSensitivity.PUBLIC) {
            return false;
        }
        GenerationSettings s = settings == null ? GenerationSettings.DEFAULTS : settings;
        for (String key : preference) {
            if (key.equals(primary.model().modelKey())) {
                continue;
            }
            boolean atPublic = tryRoute(key, messages, s, at, new Trace(), true, CHAT_ONLY, DataSensitivity.PUBLIC)
                    .isPresent();
            if (atPublic && tryRoute(key, messages, s, at, new Trace(), true, CHAT_ONLY, level).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private Optional<RoutedModel> tryRoute(String key, List<Message> messages, GenerationSettings s, Instant at,
                                           Trace trace, boolean asFallback, Set<Capability> required,
                                           DataSensitivity level) {
        List<String> reasons = trace.reasons;
        Optional<Candidate> candidate = candidate(key, at, trace, required, level);
        if (candidate.isEmpty()) {
            return Optional.empty();
        }
        ModelDescriptor model = candidate.get().model();
        if (asFallback && !model.fallbackEligible()) {
            return Optional.empty();
        }
        int input = estimator.estimateInput(messages, model.tokenEncoding());
        int ceiling = s.maxOutputTokens() == null ? model.maxOutput() : Math.min(s.maxOutputTokens(), model.maxOutput());
        if ((long) input + ceiling > model.contextWindow()) {
            reasons.add(key + ": estimated input of " + input + " tokens plus output ceiling exceeds the context window");
            return Optional.empty();
        }
        Cost estimate = CostEngine.price(input, 0, ceiling, candidate.get().price());
        String reason = asFallback ? "fallback candidate"
                : reasons.isEmpty() ? "first configured model"
                : "first eligible configured model (" + String.join("; ", reasons) + ")";
        return Optional.of(new RoutedModel(model, candidate.get().price(), input, ceiling, estimate, truncate(reason)));
    }

    /** Models that could take a minimal call now. Readiness uses this: at least one, never all (ADR-14). */
    public List<String> eligibleModels(Instant at) {
        List<String> eligible = new ArrayList<>();
        for (String key : preference) {
            if (candidate(key, at, new Trace(), CHAT_ONLY, DataSensitivity.PUBLIC).isPresent()) {
                eligible.add(key);
            }
        }
        return eligible;
    }

    public List<String> preference() {
        return preference;
    }

    private Optional<Candidate> candidate(String key, Instant at, Trace trace, Set<Capability> required,
                                          DataSensitivity level) {
        List<String> reasons = trace.reasons;
        Optional<ModelDescriptor> found = catalogue.findModel(key);
        if (found.isEmpty()) {
            reasons.add(key + ": not in the catalogue");
            return Optional.empty();
        }
        ModelDescriptor model = found.get();
        if (!model.lifecycle().servable()) {
            reasons.add(key + ": " + model.lifecycle());
            return Optional.empty();
        }
        if (!model.supports(required)) {
            Capability missing = REPORT_ORDER.stream()
                    .filter(c -> required.contains(c) && !model.capabilities().contains(c))
                    .findFirst().orElse(Capability.CHAT);
            reasons.add(key + ": lacks capability " + missing);
            if (missing == Capability.TOOL_CALLING) {
                trace.toolsRejected = true;
            }
            return Optional.empty();
        }
        if (!wiredProviders.contains(model.provider())) {
            reasons.add(key + ": provider " + model.provider() + " is not configured here");
            return Optional.empty();
        }
        if (!estimator.knows(model.tokenEncoding())) {
            reasons.add(key + ": unknown token encoding " + model.tokenEncoding());
            return Optional.empty();
        }
        Optional<PriceEntry> price = catalogue.priceInForce(key, model.region(), at);
        if (price.isEmpty()) {
            reasons.add(key + ": no price in force for region " + model.region());
            return Optional.empty();
        }
        // Last on purpose: a model rejected here would have served but for its clearance, which is what makes
        // the refusal a sensitivity refusal. The same test runs for the first choice and for every failover candidate.
        if (!model.maxSensitivity().clears(level)) {
            reasons.add(key + ": not cleared for " + level + " data (declares " + model.maxSensitivity() + ")");
            trace.sensitivityRejected = true;
            return Optional.empty();
        }
        return Optional.of(new Candidate(model, price.get()));
    }

    private static String truncate(String reason) {
        return reason.length() <= 256 ? reason : reason.substring(0, 253) + "...";
    }

    /** The reasons a call collected, and whether any model was left out only for its clearance. */
    private static final class Trace {
        final List<String> reasons = new ArrayList<>();
        boolean sensitivityRejected;
        /** D1.3.1: a model that could serve the call was left out only because it cannot take tools. */
        boolean toolsRejected;
    }

    private record Candidate(ModelDescriptor model, PriceEntry price) {
    }
}
