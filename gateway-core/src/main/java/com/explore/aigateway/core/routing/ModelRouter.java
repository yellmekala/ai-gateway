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
 */
public final class ModelRouter {

    static final Set<Capability> CHAT_ONLY = Set.of(Capability.CHAT);
    static final Set<Capability> CHAT_AND_STREAMING = Set.of(Capability.CHAT, Capability.STREAMING);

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

    public RoutedModel route(List<Message> messages, GenerationSettings settings, Instant at) {
        return route(messages, settings, at, CHAT_ONLY);
    }

    /** A streamed call also needs {@link Capability#STREAMING}; a model that cannot stream is not a candidate. */
    public RoutedModel routeForStream(List<Message> messages, GenerationSettings settings, Instant at) {
        return route(messages, settings, at, CHAT_AND_STREAMING);
    }

    private RoutedModel route(List<Message> messages, GenerationSettings settings, Instant at,
                              Set<Capability> required) {
        GenerationSettings s = settings == null ? GenerationSettings.DEFAULTS : settings;
        List<String> reasons = new ArrayList<>();
        for (String key : preference) {
            Optional<RoutedModel> routed = tryRoute(key, messages, s, at, reasons, false, required);
            if (routed.isPresent()) {
                return routed.get();
            }
        }
        throw new NoEligibleModelException(reasons);
    }

    /**
     * Candidates to fail over to after {@code primary}, in preference order. Only models marked
     * {@code fallback_eligible} qualify. The caller decides whether a failure permits failover at
     * all: only NOT_SENT and RETRYABLE_FAILURE do, never an unknown outcome (ADR-12).
     */
    public List<RoutedModel> fallbacksAfter(RoutedModel primary, List<Message> messages, GenerationSettings settings,
                                            Instant at) {
        GenerationSettings s = settings == null ? GenerationSettings.DEFAULTS : settings;
        List<RoutedModel> fallbacks = new ArrayList<>();
        boolean afterPrimary = false;
        for (String key : preference) {
            if (key.equals(primary.model().modelKey())) {
                afterPrimary = true;
                continue;
            }
            if (afterPrimary) {
                tryRoute(key, messages, s, at, new ArrayList<>(), true, CHAT_ONLY).ifPresent(fallbacks::add);
            }
        }
        return fallbacks;
    }

    private Optional<RoutedModel> tryRoute(String key, List<Message> messages, GenerationSettings s, Instant at,
                                           List<String> reasons, boolean asFallback,
                                           Set<Capability> required) {
        Optional<Candidate> candidate = candidate(key, at, reasons, required);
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
            if (candidate(key, at, new ArrayList<>(), CHAT_ONLY).isPresent()) {
                eligible.add(key);
            }
        }
        return eligible;
    }

    public List<String> preference() {
        return preference;
    }

    private Optional<Candidate> candidate(String key, Instant at, List<String> reasons, Set<Capability> required) {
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
            reasons.add(key + ": lacks capability " + (required.contains(Capability.STREAMING) && model.supports(CHAT_ONLY)
                    ? "STREAMING" : "CHAT"));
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
        return Optional.of(new Candidate(model, price.get()));
    }

    private static String truncate(String reason) {
        return reason.length() <= 256 ? reason : reason.substring(0, 253) + "...";
    }

    private record Candidate(ModelDescriptor model, PriceEntry price) {
    }
}
