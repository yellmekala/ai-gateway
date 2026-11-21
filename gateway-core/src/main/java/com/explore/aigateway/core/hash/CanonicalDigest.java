// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.core.hash;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Builds a SHA-256 over a sequence of fields, each written with its length in front.
 * <p>
 * Plain concatenation would make {@code ["ab","c"]} and {@code ["a","bc"]} hash the same. For a
 * request fingerprint that means two different requests look identical; for a prompt checksum it
 * means two different prompts pass as the same evaluated artifact. Length prefixes close both.
 * <p>
 * Null is written as a fixed marker that cannot collide with a real value, because every real value
 * carries a length prefix and the marker does not.
 */
public final class CanonicalDigest {

    private final StringBuilder canonical = new StringBuilder();

    public CanonicalDigest field(String value) {
        if (value == null) {
            canonical.append("-;");
        } else {
            canonical.append(value.length()).append(':').append(value).append(';');
        }
        return this;
    }

    public CanonicalDigest field(long value) {
        return field(Long.toString(value));
    }

    public CanonicalDigest field(boolean value) {
        return field(value ? "true" : "false");
    }

    public String hex() {
        return sha256(canonical.toString());
    }

    public static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            // Every compliant JVM ships SHA-256; reaching this means the runtime is broken.
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
