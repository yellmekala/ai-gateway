// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.tools;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Which tool names each OAuth client may offer a model (D1.3.1, ADR-24). Keyed by the token's client id, never by
 * anything in the request.
 * <p>
 * Deny by default: a client with no entry, or a token with no client id, may offer no tool at all. The list does not
 * make the gateway run anything; it bounds what a client can ask a model to request, so a compromised or confused
 * caller cannot widen its own tool surface through the gateway, and the ledger's tool names stay a closed set.
 */
public final class ToolAllowList {

    private final Map<String, Set<String>> byClient;

    public ToolAllowList(Map<String, ? extends Collection<String>> byClient) {
        Objects.requireNonNull(byClient, "byClient");
        java.util.HashMap<String, Set<String>> copy = new java.util.HashMap<>();
        byClient.forEach((client, names) -> copy.put(client, Set.copyOf(names == null ? List.of() : names)));
        this.byClient = Map.copyOf(copy);
    }

    public static ToolAllowList denyAll() {
        return new ToolAllowList(Map.of());
    }

    /** The names in {@code requested} this client may not offer, sorted; empty when all are allowed. */
    public List<String> notAllowed(String clientId, Collection<String> requested) {
        Set<String> allowed = clientId == null ? Set.of() : byClient.getOrDefault(clientId, Set.of());
        List<String> refused = new ArrayList<>(new TreeSet<>(requested));
        refused.removeIf(allowed::contains);
        return List.copyOf(refused);
    }

    public Set<String> allowedFor(String clientId) {
        return clientId == null ? Set.of() : byClient.getOrDefault(clientId, Set.of());
    }
}
