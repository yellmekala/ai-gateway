// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.security;

import com.explore.aigateway.api.GatewayApplication;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D1.2.3, identity-provider login against a real Keycloak (Testcontainers, the platform's image version). The repo's
 * partial import ({@code deploy/keycloak/gateway-console-partial-import.json}) is applied to a fresh {@code platform}
 * realm, user passwords are generated for this run only, and the console's flow is driven over HTTP exactly as a
 * browser would: authorization code with PKCE S256 for the public client {@code gateway-console}. The gateway in this
 * context trusts the Keycloak key set (JWKS), not the test key, so a 200 here means the realm issues tokens the gateway
 * accepts: issuer, audience, RS256, {@code tenant_id}, {@code sub} and {@code roles}.
 */
@SpringBootTest(classes = GatewayApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("it")
@DisplayName("Console sign-in through Keycloak: realm import, PKCE, gateway acceptance (D1.2.3)")
class ConsoleOidcLoginIT {

    private static final String ADMIN_PASSWORD = UUID.randomUUID().toString();
    private static final String REDIRECT = "http://localhost:5173/";
    private static final ObjectMapper JSON = new ObjectMapper();

    static final GenericContainer<?> KEYCLOAK = new GenericContainer<>(DockerImageName.parse("quay.io/keycloak/keycloak:26.3"))
            .withCommand("start-dev")
            .withEnv("KC_BOOTSTRAP_ADMIN_USERNAME", "admin")
            .withEnv("KC_BOOTSTRAP_ADMIN_PASSWORD", ADMIN_PASSWORD)
            .withExposedPorts(8080)
            .waitingFor(Wait.forHttp("/realms/master").forPort(8080).withStartupTimeout(Duration.ofMinutes(4)));

    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
                    .withDatabaseName("gateway").withUsername("gateway").withPassword("gateway");

    static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    static {
        KEYCLOAK.start();
        POSTGRES.start();
        REDIS.start();
    }

    private static final Map<String, String> PASSWORDS = new HashMap<>();
    private static final HttpClient PLAIN = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    static String base() {
        return "http://" + KEYCLOAK.getHost() + ":" + KEYCLOAK.getMappedPort(8080);
    }

    static String issuer() {
        return base() + "/realms/platform";
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("gateway.security.issuer", ConsoleOidcLoginIT::issuer);
        registry.add("gateway.security.audience", () -> "ai-gateway");
        registry.add("gateway.security.jwk-set-uri", () -> issuer() + "/protocol/openid-connect/certs");
        registry.add("gateway.security.public-key-location", () -> "");
        String redis = "redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379);
        registry.add("GATEWAY_REDIS_BUDGET_URL", () -> redis);
        registry.add("GATEWAY_REDIS_CACHE_URL", () -> redis);
        registry.add("GATEWAY_CONSOLE_ORIGINS", () -> "http://localhost:5173");
    }

    @LocalServerPort
    int port;

    @BeforeAll
    static void importRealm() throws Exception {
        if (!PASSWORDS.isEmpty()) {
            return;
        }
        String admin = form(base() + "/realms/master/protocol/openid-connect/token", Map.of(
                "grant_type", "password", "client_id", "admin-cli", "username", "admin", "password", ADMIN_PASSWORD))
                .get("access_token").asText();
        assertEquals(201, adminCall("POST", "/admin/realms", admin, "{\"realm\":\"platform\",\"enabled\":true}").statusCode());
        String partial = Files.readString(Path.of("../deploy/keycloak/gateway-console-partial-import.json"));
        HttpResponse<String> imported = adminCall("POST", "/admin/realms/platform/partialImport", admin, partial);
        assertEquals(200, imported.statusCode(), imported.body());
        for (String user : List.of("console-auditor-a", "console-reviewer-a", "console-operator-a")) {
            JsonNode found = JSON.readTree(adminCall("GET", "/admin/realms/platform/users?exact=true&username=" + user,
                    admin, null).body());
            String id = found.get(0).get("id").asText();
            String password = UUID.randomUUID().toString();
            assertEquals(204, adminCall("PUT", "/admin/realms/platform/users/" + id + "/reset-password", admin,
                    "{\"type\":\"password\",\"temporary\":false,\"value\":\"" + password + "\"}").statusCode());
            PASSWORDS.put(user, password);
        }
    }

    @Test
    @DisplayName("an auditor signs in with code + PKCE; the gateway accepts the token for auditor reads and refuses writes")
    void auditorLogin() throws Exception {
        String token = login("console-auditor-a", REDIRECT);
        JsonNode claims = claims(token);
        assertEquals(issuer(), claims.get("iss").asText());
        assertTrue(claims.get("aud").toString().contains("ai-gateway"));
        assertEquals("tenant-a", claims.get("tenant_id").asText());
        assertTrue(claims.get("roles").toString().contains("SECURITY_AUDITOR"));
        assertNotNull(claims.get("sub"));

        String window = "from=" + java.time.Instant.now().minusSeconds(3600) + "&to=" + java.time.Instant.now().plusSeconds(60);
        assertEquals(200, gateway("GET", "/api/v1/audit/events?" + window, token));
        assertEquals(200, gateway("GET", "/api/v1/audit/policy-decisions?" + window, token));
        assertEquals(200, gateway("GET", "/api/v1/review-queue", token));
        assertEquals(403, gateway("GET", "/api/v1/admin/budgets/tenant-a", token));
        assertEquals(403, gateway("POST", "/api/v1/review-queue/" + UUID.randomUUID() + "/decision", token));
    }

    @Test
    @DisplayName("an operator and a reviewer from the same realm cannot use the auditor-only reads")
    void otherRolesRefused() throws Exception {
        String window = "from=" + java.time.Instant.now().minusSeconds(3600) + "&to=" + java.time.Instant.now().plusSeconds(60);
        String operator = login("console-operator-a", REDIRECT);
        assertEquals(200, gateway("GET", "/api/v1/admin/budgets/tenant-a", operator));
        assertEquals(403, gateway("GET", "/api/v1/audit/events?" + window, operator));
        String reviewer = login("console-reviewer-a", REDIRECT);
        assertEquals(200, gateway("GET", "/api/v1/review-queue", reviewer));
        assertEquals(403, gateway("GET", "/api/v1/audit/events?" + window, reviewer));
    }

    @Test
    @DisplayName("the client is public and PKCE-only: no verifier, a wrong verifier or an unregistered redirect is refused")
    void pkceEnforced() throws Exception {
        String verifier = UUID.randomUUID() + "-" + UUID.randomUUID();
        String code = authorize("console-auditor-a", REDIRECT, challenge(verifier));
        assertEquals(400, exchange(code, REDIRECT, "wrong-" + verifier).statusCode());

        String plainChallengeless = authorizeUrl(REDIRECT, null);
        HttpResponse<String> noPkce = PLAIN.send(HttpRequest.newBuilder(URI.create(plainChallengeless)).build(),
                HttpResponse.BodyHandlers.ofString());
        // Keycloak answers a PKCE-less request by sending the browser back with an OAuth error and no code.
        String back = noPkce.headers().firstValue("Location").orElse("");
        assertEquals(302, noPkce.statusCode());
        assertTrue(back.startsWith(REDIRECT) && back.contains("error=invalid_request") && !back.contains("code="),
                "a request without a challenge is refused: " + back.replaceAll("state=[^&]*", "state=..."));

        HttpResponse<String> badRedirect = PLAIN.send(HttpRequest.newBuilder(URI.create(
                authorizeUrl("https://attacker.example/", challenge(verifier)))).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(400, badRedirect.statusCode(), "an unregistered redirect URI is refused");
    }

    // ---- the browser's side of the flow -----------------------------------------------------------------------

    private static String login(String user, String redirect) throws Exception {
        String verifier = UUID.randomUUID() + "-" + UUID.randomUUID();
        String code = authorize(user, redirect, challenge(verifier));
        HttpResponse<String> token = exchange(code, redirect, verifier);
        assertEquals(200, token.statusCode(), token.body());
        return JSON.readTree(token.body()).get("access_token").asText();
    }

    private static String authorizeUrl(String redirect, String challenge) {
        StringBuilder url = new StringBuilder(issuer() + "/protocol/openid-connect/auth?response_type=code"
                + "&client_id=gateway-console&scope=openid&state=" + UUID.randomUUID()
                + "&redirect_uri=" + enc(redirect));
        if (challenge != null) {
            url.append("&code_challenge=").append(challenge).append("&code_challenge_method=S256");
        }
        return url.toString();
    }

    /** Opens the login page, submits the form, and returns the code from the redirect back to the console. */
    private static String authorize(String user, String redirect, String challenge) throws Exception {
        // Cookies by hand: java.net.CookieManager does not match a cookie set by host "localhost" on the way back.
        HttpClient browser = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        HttpResponse<String> page = browser.send(HttpRequest.newBuilder(URI.create(authorizeUrl(redirect, challenge)))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, page.statusCode(), "login page");
        Matcher action = Pattern.compile("action=\"([^\"]+)\"").matcher(page.body());
        assertTrue(action.find(), "login form");
        HttpResponse<String> submitted = browser.send(HttpRequest.newBuilder(URI.create(action.group(1).replace("&amp;", "&")))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Cookie", page.headers().allValues("Set-Cookie").stream().map(c -> c.split(";", 2)[0])
                        .collect(Collectors.joining("; ")))
                .POST(HttpRequest.BodyPublishers.ofString(encode(Map.of("username", user,
                        "password", PASSWORDS.get(user), "credentialId", "")))).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(302, submitted.statusCode(), "login accepted for " + user + ": "
                + submitted.body().replaceAll("(?s).*<title>|</title>.*", ""));
        String location = submitted.headers().firstValue("Location").orElseThrow();
        assertTrue(location.startsWith(redirect), location);
        Matcher code = Pattern.compile("[?&]code=([^&]+)").matcher(location);
        assertTrue(code.find(), location);
        return java.net.URLDecoder.decode(code.group(1), StandardCharsets.UTF_8);
    }

    private static HttpResponse<String> exchange(String code, String redirect, String verifier) throws Exception {
        return PLAIN.send(HttpRequest.newBuilder(URI.create(issuer() + "/protocol/openid-connect/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(encode(Map.of("grant_type", "authorization_code",
                        "code", code, "redirect_uri", redirect, "client_id", "gateway-console",
                        "code_verifier", verifier)))).build(), HttpResponse.BodyHandlers.ofString());
    }

    private int gateway(String method, String path, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json");
        b = "POST".equals(method) ? b.POST(HttpRequest.BodyPublishers.ofString("{\"decision\":\"APPROVED\",\"label\":\"BENIGN\"}"))
                : b.GET();
        return PLAIN.send(b.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    private static String challenge(String verifier) throws Exception {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
    }

    private static JsonNode claims(String jwt) throws Exception {
        return JSON.readTree(Base64.getUrlDecoder().decode(jwt.split("\\.")[1]));
    }

    private static JsonNode form(String url, Map<String, String> fields) throws Exception {
        HttpResponse<String> r = PLAIN.send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(encode(fields))).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, r.statusCode(), r.body());
        return JSON.readTree(r.body());
    }

    private static HttpResponse<String> adminCall(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base() + path)).header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json");
        b = body == null ? b.method(method, HttpRequest.BodyPublishers.noBody())
                : b.method(method, HttpRequest.BodyPublishers.ofString(body));
        return PLAIN.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String encode(Map<String, String> fields) {
        return fields.entrySet().stream().map(e -> enc(e.getKey()) + "=" + enc(e.getValue()))
                .collect(Collectors.joining("&"));
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
