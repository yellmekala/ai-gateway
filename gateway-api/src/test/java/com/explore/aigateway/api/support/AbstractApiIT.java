package com.explore.aigateway.api.support;

import com.explore.aigateway.api.GatewayApplication;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/**
 * Singleton-container base for api integration tests.
 * <p>
 * Same rule as the adapters base: containers start once per JVM in a static block, no
 * {@code @Testcontainers}, no {@code @Container}. Every subclass uses the same Spring context
 * configuration, so Spring's context cache starts the application once as well.
 * <p>
 * Redis joined in Phase 4, for the budget projection and the L2 cache. Both point at the same
 * container here; tests that need one of them broken override that URL in their own context.
 */
@SpringBootTest(classes = GatewayApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.test.context.ActiveProfiles("it")
public abstract class AbstractApiIT {

    protected static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
                    .withDatabaseName("gateway")
                    .withUsername("gateway")
                    .withPassword("gateway")
                    .withStartupTimeout(Duration.ofMinutes(3));

    protected static final org.testcontainers.containers.GenericContainer<?> REDIS =
            new org.testcontainers.containers.GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
                    .withExposedPorts(6379)
                    .withStartupTimeout(Duration.ofMinutes(2));

    static {
        POSTGRES.start();
        REDIS.start();
    }

    protected static String redisUrl() {
        return "redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379);
    }

    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @LocalServerPort
    protected int port;

    @Autowired
    protected ObjectMapper objectMapper;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("gateway.security.issuer", () -> TestTokens.ISSUER);
        registry.add("gateway.security.audience", () -> TestTokens.AUDIENCE);
        registry.add("gateway.security.public-key-location", TestTokens::publicKeyLocation);
        registry.add("gateway.security.jwk-set-uri", () -> "");
        // Env-style names, which application.yml reads as placeholders: a subclass that registers
        // gateway.redis.cache-url itself (to break the cache) then wins. Registering the same
        // gateway.* name here would win over the subclass instead.
        registry.add("GATEWAY_REDIS_BUDGET_URL", AbstractApiIT::redisUrl);
        registry.add("GATEWAY_REDIS_CACHE_URL", AbstractApiIT::redisUrl);
    }

    protected record Reply(int status, JsonNode body, Map<String, java.util.List<String>> headers) {
        public String text(String field) {
            JsonNode node = body.get(field);
            return node == null || node.isNull() ? null : node.asText();
        }
    }

    protected Reply post(String path, String token, Map<String, String> headers, Object body) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            body instanceof String s ? s : objectMapper.writeValueAsString(body)));
            return send(builder, token, headers);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    protected Reply put(String path, String token, Object body) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)));
            return send(builder, token, Map.of());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    protected Reply get(String path, String token) {
        return send(HttpRequest.newBuilder(uri(path)).GET(), token, Map.of());
    }

    protected Reply chat(String token, String key, Object body) {
        return post("/api/v1/chat", token, Map.of("Idempotency-Key", key), body);
    }

    protected Reply registerPrompt(String token, Map<String, Object> body) {
        return post("/api/v1/prompts", token, Map.of(), body);
    }

    protected Reply promote(String token, String promptId, int version, String checksum, Integer expectedActive) {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("candidateChecksum", checksum);
        body.put("expectedActiveVersion", expectedActive);
        return post("/api/v1/prompts/" + promptId + "/versions/" + version + "/promote", token, Map.of(), body);
    }

    /** A one-variable prompt body; {@code template} must use {{account}}. */
    protected static Map<String, Object> promptBody(String promptId, String template) {
        return Map.of("promptId", promptId,
                "userTemplate", template,
                "variables", java.util.List.of(Map.of("name", "account", "type", "STRING", "required", true,
                        "maxLength", 40)));
    }

    protected static Map<String, Object> promptChat(String promptId, Map<String, String> variables) {
        return Map.of("taskClass", "SUMMARY", "prompt", Map.of("promptId", promptId, "variables", variables));
    }

    protected static Map<String, Object> chatBody(String content) {
        return Map.of("taskClass", "SUMMARY",
                "messages", java.util.List.of(Map.of("role", "USER", "content", content)));
    }

    private Reply send(HttpRequest.Builder builder, String token, Map<String, String> headers) {
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        headers.forEach(builder::header);
        try {
            HttpResponse<String> response = HTTP.send(builder.timeout(Duration.ofSeconds(30)).build(),
                    HttpResponse.BodyHandlers.ofString());
            JsonNode json = response.body() == null || response.body().isBlank()
                    ? objectMapper.createObjectNode() : objectMapper.readTree(response.body());
            return new Reply(response.statusCode(), json, response.headers().map());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
