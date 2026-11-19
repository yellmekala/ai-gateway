// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.security;

import com.explore.aigateway.api.support.AbstractApiIT;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * S-3 readiness: a token shaped like one a shared identity provider (a Keycloak realm) would issue to a service
 * account is accepted, and the usage is attributed to the tenant in the token.
 * <p>
 * No identity provider runs here. The gateway is pointed at a local JWKS endpoint (the path a realm uses: a key set
 * fetched by URL, tokens carrying a {@code kid}), and the tokens are signed with the key that endpoint publishes. The
 * realm-style issuer and the {@code azp}, {@code scope} and {@code realm_access} claims imitate what a realm emits;
 * what a real realm emits is UNVERIFIED until the platform spike runs against one.
 */
@DisplayName("Service-account tokens from a shared issuer (S-3)")
@org.springframework.test.context.ContextConfiguration(initializers = ServiceTokenIT.RealmProperties.class)
class ServiceTokenIT extends AbstractApiIT {

    private static final String ISSUER = "https://sso.test.example/realms/platform";
    private static final String SERVICE_SUBJECT = "6f1c2b0e-5d1a-4c55-9d3e-2f0a7a9b1c11";
    private static final KeyPair REALM_KEY = generate();
    private static final String KID = "realm-key-1";
    private static final HttpServer JWKS = startJwks();

    @Autowired
    private JdbcTemplate jdbc;
    /**
     * The base class registers a public key file as a dynamic property, and a subclass cannot override a dynamic
     * property of its superclass. This initializer adds the realm's settings in front of every other source.
     */
    static class RealmProperties implements org.springframework.context.ApplicationContextInitializer<
            org.springframework.context.ConfigurableApplicationContext> {
        @Override
        public void initialize(org.springframework.context.ConfigurableApplicationContext context) {
            context.getEnvironment().getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource(
                    "s3-realm", Map.of(
                    "gateway.security.issuer", ISSUER,
                    "gateway.security.public-key-location", "",
                    "gateway.security.jwk-set-uri", "http://localhost:" + JWKS.getAddress().getPort()
                            + "/realms/platform/protocol/openid-connect/certs")));
        }
    }

    @AfterAll
    static void stop() {
        JWKS.stop(0);
    }

    @Test
    @DisplayName("a service-account token (sub, aud [ai-gateway], tenant_id, roles) is accepted and the ledger carries its tenant and sub")
    void accepted() {
        String tenant = "tenant-s3-" + UUID.randomUUID();
        String key = "s3-" + UUID.randomUUID();
        Reply reply = chat(token(tenant, List.of("ai-gateway"), List.of("GATEWAY_CONSUMER"), true), key, chatBody("hello"));

        assertEquals(200, reply.status(), String.valueOf(reply.body()));
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT tenant_id, subject FROM invocation_ledger WHERE idempotency_key = ?", key);
        assertEquals(tenant, row.get("tenant_id"));
        assertEquals(SERVICE_SUBJECT, row.get("subject"));
    }

    @Test
    @DisplayName("the invocation the service created can be read back with the same token, and not by another tenant")
    void lookupWithServiceToken() {
        String tenant = "tenant-s3-" + UUID.randomUUID();
        String token = token(tenant, List.of("ai-gateway"), List.of("GATEWAY_CONSUMER"), true);
        String id = chat(token, "s3-" + UUID.randomUUID(), chatBody("hello")).text("invocationId");

        assertEquals(200, get("/api/v1/invocations/" + id, token).status());
        assertEquals(404, get("/api/v1/invocations/" + id,
                token("tenant-other-" + UUID.randomUUID(), List.of("ai-gateway"), List.of("GATEWAY_CONSUMER"), true))
                .status());
    }

    @Test
    @DisplayName("aud as a single string (how a realm writes one audience) is accepted")
    void singleStringAudience() {
        String token = tokenWithClaims(Map.of("tenant_id", "tenant-s3-" + UUID.randomUUID(), "aud", "ai-gateway",
                "roles", List.of("GATEWAY_CONSUMER")));
        assertEquals(200, chat(token, "s3-" + UUID.randomUUID(), chatBody("hello")).status());
    }

    @Test
    @DisplayName("aud [eka-api] only is rejected with 401; a token that lists ai-gateway among several audiences is accepted")
    void audienceMustContainTheGateway() {
        String tenant = "tenant-s3-" + UUID.randomUUID();
        Reply otherAudience = chat(token(tenant, List.of("eka-api"), List.of("GATEWAY_CONSUMER"), true),
                "s3-" + UUID.randomUUID(), chatBody("hello"));
        assertEquals(401, otherAudience.status());
        assertEquals("UNAUTHENTICATED", otherAudience.text("code"));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM invocation_ledger WHERE tenant_id = ?",
                Integer.class, tenant), "a rejected token writes no row");

        assertEquals(200, chat(token(tenant, List.of("eka-api", "ai-gateway"), List.of("GATEWAY_CONSUMER"), true),
                "s3-" + UUID.randomUUID(), chatBody("hello")).status());
    }

    @Test
    @DisplayName("roles only under realm_access.roles (a realm's default place) are not read: 403, not 200")
    void rolesMustBeATopLevelClaim() {
        Reply reply = chat(token("tenant-s3-" + UUID.randomUUID(), List.of("ai-gateway"), List.of("GATEWAY_CONSUMER"),
                false), "s3-" + UUID.randomUUID(), chatBody("hello"));
        assertEquals(403, reply.status());
        assertEquals("FORBIDDEN", reply.text("code"));
    }

    @Test
    @DisplayName("a token signed by a key the key set does not publish is 401")
    void unknownSigningKey() {
        KeyPair other = generate();
        String token = sign(other, Map.of("tenant_id", "tenant-s3-x", "aud", List.of("ai-gateway"),
                "roles", List.of("GATEWAY_CONSUMER")));
        assertEquals(401, chat(token, "s3-" + UUID.randomUUID(), chatBody("hello")).status());
    }

    @Test
    @DisplayName("a token without exp is 401: it would otherwise never expire")
    void missingExpiryIsRejected() {
        String tenant = "tenant-s3-noexp-" + UUID.randomUUID();
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer(ISSUER).subject(SERVICE_SUBJECT).issuedAt(Instant.now())
                .claim("tenant_id", tenant).claim("aud", List.of("ai-gateway"))
                .claim("roles", List.of("GATEWAY_CONSUMER")).build();
        Reply reply = chat(sign(REALM_KEY, claims), "s3-" + UUID.randomUUID(), chatBody("hello"));
        assertEquals(401, reply.status());
        assertEquals("UNAUTHENTICATED", reply.text("code"));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM invocation_ledger WHERE tenant_id = ?",
                Integer.class, tenant));
    }

    /** realmStyleRoles=false puts the roles under realm_access.roles only; true also writes the top-level claim. */
    private static String token(String tenant, List<String> audience, List<String> roles, boolean topLevelRoles) {
        java.util.Map<String, Object> claims = new java.util.HashMap<>();
        claims.put("tenant_id", tenant);
        claims.put("aud", audience);
        claims.put("azp", "reconcile-ai");
        claims.put("scope", "profile email");
        claims.put("preferred_username", "service-account-reconcile-ai");
        claims.put("realm_access", Map.of("roles", roles));
        if (topLevelRoles) {
            claims.put("roles", roles);
        }
        return tokenWithClaims(claims);
    }

    private static String tokenWithClaims(Map<String, Object> claims) {
        return sign(REALM_KEY, claims);
    }

    private static String sign(KeyPair keys, Map<String, Object> claims) {
        Instant now = Instant.now();
        JwtClaimsSet.Builder builder = JwtClaimsSet.builder().issuer(ISSUER).subject(SERVICE_SUBJECT)
                .issuedAt(now).expiresAt(now.plusSeconds(300));
        claims.forEach(builder::claim);
        return sign(keys, builder.build());
    }

    private static String sign(KeyPair keys, JwtClaimsSet claims) {
        RSAKey jwk = new RSAKey.Builder((RSAPublicKey) keys.getPublic())
                .privateKey((RSAPrivateKey) keys.getPrivate()).keyID(KID).build();
        NimbusJwtEncoder encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(jwk)));
        return encoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(SignatureAlgorithm.RS256).keyId(KID).build(), claims)).getTokenValue();
    }

    private static KeyPair generate() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static HttpServer startJwks() {
        try {
            RSAKey publicJwk = new RSAKey.Builder((RSAPublicKey) REALM_KEY.getPublic()).keyID(KID)
                    .algorithm(com.nimbusds.jose.JWSAlgorithm.RS256).keyUse(com.nimbusds.jose.jwk.KeyUse.SIGNATURE).build();
            byte[] body = new JWKSet(publicJwk).toString().getBytes(StandardCharsets.UTF_8);
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/realms/platform/protocol/openid-connect/certs", exchange -> {
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
