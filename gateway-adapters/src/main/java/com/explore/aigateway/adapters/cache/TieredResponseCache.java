// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.cache;

import com.explore.aigateway.adapters.redis.RedisConnector;
import com.explore.aigateway.core.cache.CacheTier;
import com.explore.aigateway.core.cache.CacheUnavailableException;
import com.explore.aigateway.core.cache.CachedResponse;
import com.explore.aigateway.core.cache.CacheKeys;
import com.explore.aigateway.core.cache.ResponseCache;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.lettuce.core.KeyScanCursor;
import io.lettuce.core.RedisException;
import io.lettuce.core.ScanArgs;
import io.lettuce.core.ScanCursor;
import io.lettuce.core.SetArgs;

import java.security.GeneralSecurityException;
import java.time.Duration;
import java.util.Optional;

/**
 * Exact-match cache: Caffeine L1 in process, then Redis L2, encrypted.
 * <p>
 * L1 holds plaintext in heap only, bounded in size, with a short TTL, never written to disk. L2 holds
 * AES-GCM ciphertext bound to its key, with a TTL on every entry. Both are keyed by
 * {@code cache:{tenant}:{digest}}.
 * <p>
 * Failure handling is fail-open (ADR-3): any Redis error, and a ciphertext that fails authentication,
 * become {@link CacheUnavailableException}, which the caller treats as a miss and records as
 * {@code DEGRADED}. A tampered or foreign entry is never served.
 * <p>
 * Known limit: a purge clears this replica's L1 and the shared L2. Other replicas' L1 entries live
 * until their short TTL ends. Stated, not hidden; the L1 TTL is kept short for this reason.
 */
public final class TieredResponseCache implements ResponseCache {

    private final Cache<String, CachedResponse> l1;
    private final RedisConnector redis;
    private final AesGcmCipher cipher;
    private final Duration l2Ttl;

    public TieredResponseCache(RedisConnector redis, AesGcmCipher cipher, Duration l1Ttl, long l1MaxEntries,
                               Duration l2Ttl) {
        // Maintenance (eviction, expiry) runs on the calling thread: no background pool, and the size
        // bound holds as soon as put returns rather than eventually.
        this.l1 = Caffeine.newBuilder().executor(Runnable::run).expireAfterWrite(l1Ttl).maximumSize(l1MaxEntries)
                .build();
        this.redis = redis;
        this.cipher = cipher;
        this.l2Ttl = l2Ttl;
    }

    @Override
    public Optional<Hit> get(String tenantId, String key) {
        requireTenantKey(tenantId, key);
        CachedResponse local = l1.getIfPresent(key);
        if (local != null) {
            return Optional.of(new Hit(local, CacheTier.L1));
        }
        byte[] sealed;
        try {
            sealed = redis.binary().get(key);
        } catch (RedisException e) {
            throw new CacheUnavailableException("L2 read failed: " + e.getClass().getSimpleName(), e);
        }
        if (sealed == null) {
            return Optional.empty();
        }
        try {
            CachedResponse response = CachedResponseCodec.decode(cipher.decrypt(sealed, key));
            l1.put(key, response);
            return Optional.of(new Hit(response, CacheTier.L2));
        } catch (GeneralSecurityException e) {
            throw new CacheUnavailableException("L2 entry failed authentication", e);
        }
    }

    @Override
    public void put(String tenantId, String key, CachedResponse response) {
        requireTenantKey(tenantId, key);
        l1.put(key, response);
        try {
            redis.binary().set(key, cipher.encrypt(CachedResponseCodec.encode(response), key),
                    SetArgs.Builder.px(l2Ttl.toMillis()));
        } catch (RedisException e) {
            throw new CacheUnavailableException("L2 write failed: " + e.getClass().getSimpleName(), e);
        }
    }

    @Override
    public long purgeTenant(String tenantId) {
        String prefix = CacheKeys.tenantPrefix(tenantId);
        l1.asMap().keySet().removeIf(k -> k.startsWith(prefix));
        long removed = 0;
        try {
            ScanCursor cursor = ScanCursor.INITIAL;
            ScanArgs match = ScanArgs.Builder.matches(prefix + "*").limit(500);
            do {
                KeyScanCursor<String> page = redis.strings().scan(cursor, match);
                if (!page.getKeys().isEmpty()) {
                    removed += redis.strings().unlink(page.getKeys().toArray(String[]::new));
                }
                cursor = page;
            } while (!cursor.isFinished());
        } catch (RedisException e) {
            throw new CacheUnavailableException("purge failed: " + e.getClass().getSimpleName(), e);
        }
        return removed;
    }

    /** A key outside the caller's namespace is a bug, not a cache miss. */
    private static void requireTenantKey(String tenantId, String key) {
        if (!key.startsWith(CacheKeys.tenantPrefix(tenantId))) {
            throw new IllegalArgumentException("cache key is not in the tenant's namespace");
        }
    }
}
