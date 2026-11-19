// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.invocation;

import com.explore.aigateway.core.provider.ModelProvider;
import com.explore.aigateway.core.provider.ProviderId;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The adapters wired in this deployment, by provider. Routing picks a model; the model names its
 * provider; this finds the adapter. Two adapters for one provider is a wiring error, caught at startup.
 */
public class ProviderRegistry {

    private final Map<ProviderId, ModelProvider> byId = new EnumMap<>(ProviderId.class);

    public ProviderRegistry(List<ModelProvider> providers) {
        for (ModelProvider provider : providers) {
            if (byId.putIfAbsent(provider.id(), provider) != null) {
                throw new IllegalStateException("two adapters registered for provider " + provider.id());
            }
        }
    }

    public ModelProvider get(ProviderId id) {
        ModelProvider provider = byId.get(id);
        if (provider == null) {
            throw new IllegalStateException("no adapter wired for provider " + id);
        }
        return provider;
    }

    public Set<ProviderId> ids() {
        return Set.copyOf(byId.keySet());
    }
}
