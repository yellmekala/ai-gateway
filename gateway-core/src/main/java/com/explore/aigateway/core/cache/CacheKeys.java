// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.cache;

import com.explore.aigateway.core.hash.CanonicalDigest;

import java.math.BigDecimal;

/**
 * Canonical cache keys. Each field is length-prefixed, so no two different identities can collide by
 * concatenation. Numbers are written in a canonical form: {@code 0.7} and {@code 0.70} are the same
 * temperature and give the same key. Stop-sequence order is kept, because providers honour the list
 * in order.
 * <p>
 * Keys are tenant-namespaced in clear ({@code cache:{tenant}:...}) so a per-tenant purge can find
 * them, and the tenant is inside the digest as well, so a key cannot be replayed under another prefix.
 */
public final class CacheKeys {

    private CacheKeys() {
    }

    private static final java.util.regex.Pattern SAFE = java.util.regex.Pattern.compile("[A-Za-z0-9._-]{1,64}");

    public static String exact(CacheIdentity id) {
        return tenantPrefix(id.tenantId()) + digest(id);
    }

    /**
     * The tenant's key prefix. A tenant id outside {@code [A-Za-z0-9._-]} is replaced by a hash of it,
     * so no id can contain the separator or a SCAN glob character and make one tenant's purge prefix
     * match another tenant's keys.
     */
    public static String tenantPrefix(String tenantId) {
        String namespace = SAFE.matcher(tenantId).matches()
                ? tenantId : "h" + CanonicalDigest.sha256(tenantId).substring(0, 40);
        return "cache:" + namespace + ":";
    }

    /** SHA-256 over every component, in declaration order. */
    public static String digest(CacheIdentity id) {
        CanonicalDigest d = new CanonicalDigest()
                .field(id.tenantId())
                .field(id.modelKey())
                .field(id.taskClass().name())
                .field(id.promptId())
                .field(id.promptVersion() == null ? null : id.promptVersion().toString())
                .field(id.resolvedPromptChecksum())
                .field(id.messagesDigest())
                .field(number(id.temperature()))
                .field(number(id.topP()))
                .field(id.maxOutputTokens() == null ? null : id.maxOutputTokens().toString())
                .field(id.stopSequences().size());
        for (String stop : id.stopSequences()) {
            d.field(stop);
        }
        return d.field(id.seed() == null ? null : id.seed().toString())
                .field(id.responseSchemaDigest())
                .field(id.toolDefinitionsDigest())
                .field(id.safetySettings())
                .field(id.locale())
                .field(id.policyVersion())
                .field(id.sensitivity().name())
                .hex();
    }

    private static String number(BigDecimal value) {
        return value == null ? null : value.stripTrailingZeros().toPlainString();
    }
}
