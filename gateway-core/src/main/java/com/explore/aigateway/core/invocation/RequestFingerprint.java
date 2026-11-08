package com.explore.aigateway.core.invocation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * SHA-256 over a canonical form of a request.
 * <p>
 * Used to tell "the same request retried" from "a different request reusing the key". The second
 * case is a client bug and gets a 422 rather than a silent replay of somebody else's answer.
 * <p>
 * Every field is written with its length in front. Plain concatenation would make
 * {@code ["ab","c"]} and {@code ["a","bc"]} hash the same, which is exactly the collision a
 * fingerprint must not have.
 */
public final class RequestFingerprint {

    private RequestFingerprint() {
    }

    public static String of(TaskClass taskClass, java.util.List<Message> messages, GenerationSettings settings) {
        StringBuilder canonical = new StringBuilder();
        field(canonical, taskClass.name());
        field(canonical, Integer.toString(messages.size()));
        for (Message message : messages) {
            field(canonical, message.role().name());
            field(canonical, message.content());
        }
        GenerationSettings s = settings == null ? GenerationSettings.DEFAULTS : settings;
        field(canonical, s.temperature() == null ? "-" : s.temperature().stripTrailingZeros().toPlainString());
        field(canonical, s.topP() == null ? "-" : s.topP().stripTrailingZeros().toPlainString());
        field(canonical, s.maxOutputTokens() == null ? "-" : s.maxOutputTokens().toString());
        field(canonical, Integer.toString(s.stopSequences().size()));
        s.stopSequences().forEach(stop -> field(canonical, stop));
        field(canonical, s.seed() == null ? "-" : s.seed().toString());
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

    private static void field(StringBuilder out, String value) {
        out.append(value.length()).append(':').append(value).append(';');
    }
}
