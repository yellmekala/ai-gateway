// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.support;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/**
 * Mints signed test tokens with a key pair generated per JVM.
 * <p>
 * Nothing is committed: the private key exists only in memory for the test run, and the public key
 * is written to a temp file that the gateway reads as its trust anchor. A second, unrelated key pair
 * signs the "forged" tokens used to prove a wrong signature is rejected.
 */
public final class TestTokens {

    public static final String ISSUER = "https://issuer.test.example";
    public static final String AUDIENCE = "ai-gateway";

    private static final KeyPair TRUSTED = generate();
    private static final KeyPair UNTRUSTED = generate();
    private static final String PUBLIC_KEY_LOCATION = writePublicKey(TRUSTED);

    private TestTokens() {
    }

    public static String publicKeyLocation() {
        return PUBLIC_KEY_LOCATION;
    }

    public static String consumer(String tenant) {
        return token(tenant, "user-" + tenant, List.of("GATEWAY_CONSUMER"));
    }

    public static String token(String tenant, String subject, List<String> roles) {
        return builder().tenant(tenant).subject(subject).roles(roles).sign();
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String tenant = "tenant-a";
        private String subject = "user-a";
        private List<String> roles = List.of("GATEWAY_CONSUMER");
        private String issuer = ISSUER;
        private String audience = AUDIENCE;
        private Instant expiresAt = Instant.now().plusSeconds(600);
        private KeyPair keys = TRUSTED;
        private boolean withSubject = true;
        private final java.util.Map<String, Object> extraClaims = new java.util.LinkedHashMap<>();

        public Builder tenant(String v) { tenant = v; return this; }
        public Builder subject(String v) { subject = v; return this; }
        public Builder roles(List<String> v) { roles = v; return this; }
        public Builder issuer(String v) { issuer = v; return this; }
        public Builder audience(String v) { audience = v; return this; }
        public Builder expiresAt(Instant v) { expiresAt = v; return this; }
        public Builder forged() { keys = UNTRUSTED; return this; }
        public Builder noSubject() { withSubject = false; return this; }
        /** Any claim, any JSON type; written after the standard ones so it can override them (hardening tests). */
        public Builder claim(String name, Object value) { extraClaims.put(name, value); return this; }

        public String sign() {
            RSAKey jwk = new RSAKey.Builder((RSAPublicKey) keys.getPublic())
                    .privateKey((RSAPrivateKey) keys.getPrivate())
                    .keyID(UUID.randomUUID().toString())
                    .build();
            NimbusJwtEncoder encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(jwk)));
            JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                    .issuer(issuer)
                    .audience(List.of(audience))
                    .issuedAt(expiresAt.minusSeconds(600))
                    .expiresAt(expiresAt)
                    .claim("roles", roles);
            if (withSubject) {
                claims.subject(subject);
            }
            if (tenant != null) {
                claims.claim("tenant_id", tenant);
            }
            extraClaims.forEach(claims::claim);
            return encoder.encode(JwtEncoderParameters.from(
                    JwsHeader.with(SignatureAlgorithm.RS256).build(), claims.build())).getTokenValue();
        }
    }

    private static KeyPair generate() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String writePublicKey(KeyPair pair) {
        try {
            String pem = "-----BEGIN PUBLIC KEY-----\n"
                    + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(pair.getPublic().getEncoded())
                    + "\n-----END PUBLIC KEY-----\n";
            Path file = Files.createTempFile("gateway-test-jwt", ".pem");
            Files.writeString(file, pem);
            file.toFile().deleteOnExit();
            return file.toUri().toString();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
