// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.adapters.cache;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Objects;

/**
 * AES-256-GCM for cached content at rest (Redis L2, pgvector semantic entries).
 * <p>
 * Format: {@code version(1) | iv(12) | ciphertext+tag}. The cache key is the associated data, so a
 * ciphertext copied under another key, including another tenant's, fails authentication instead of
 * decrypting. A fresh random IV per encryption; never reused with the same key.
 * <p>
 * The key comes from configuration ({@code GATEWAY_CACHE_KEY}, base64, 32 bytes), never from the
 * repository. Rotating it makes old entries undecryptable, which for a short-TTL cache is a purge,
 * not a data loss.
 */
public final class AesGcmCipher {

    private static final byte VERSION = 1;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public AesGcmCipher(byte[] key) {
        Objects.requireNonNull(key, "key");
        if (key.length != 32) {
            throw new IllegalArgumentException("cache encryption key must be 32 bytes (AES-256)");
        }
        this.key = new SecretKeySpec(key.clone(), "AES");
    }

    public static AesGcmCipher fromBase64(String encoded) {
        return new AesGcmCipher(Base64.getDecoder().decode(encoded.strip()));
    }

    /** A random key for one process lifetime, for local runs without a configured key. */
    public static AesGcmCipher ephemeral() {
        byte[] k = new byte[32];
        new SecureRandom().nextBytes(k);
        return new AesGcmCipher(k);
    }

    public byte[] encrypt(byte[] plaintext, String associatedData) {
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
            byte[] sealed = cipher.doFinal(plaintext);
            return ByteBuffer.allocate(1 + IV_BYTES + sealed.length).put(VERSION).put(iv).put(sealed).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("cache encryption failed", e);
        }
    }

    /** @throws GeneralSecurityException if the ciphertext was altered, moved, or sealed with another key */
    public byte[] decrypt(byte[] envelope, String associatedData) throws GeneralSecurityException {
        if (envelope.length < 1 + IV_BYTES + TAG_BITS / 8 || envelope[0] != VERSION) {
            throw new GeneralSecurityException("not a cache envelope");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, envelope, 1, IV_BYTES));
        cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
        return cipher.doFinal(envelope, 1 + IV_BYTES, envelope.length - 1 - IV_BYTES);
    }
}
