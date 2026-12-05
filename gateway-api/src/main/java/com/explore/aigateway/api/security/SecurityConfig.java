// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.api.security;

import com.explore.aigateway.api.config.ConsoleProperties;
import com.explore.aigateway.api.config.GatewayProperties;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import com.explore.aigateway.api.error.ApiErrorWriter;
import com.explore.aigateway.core.prompt.PromptAuthoringPolicy;
import com.explore.aigateway.core.review.ReviewPolicy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.preauth.AbstractPreAuthenticatedProcessingFilter;

import java.io.IOException;
import java.io.InputStream;
import java.security.interfaces.RSAPublicKey;
import java.util.List;

/**
 * Stateless JWT resource server.
 * <p>
 * The decoder is built here rather than from Boot's resource-server properties because the
 * validation set is the security boundary and should be readable in one place: RS256 only, issuer,
 * audience, expiry with a bounded clock skew, and a tenant claim that must be present. A token
 * without a tenant is rejected at the door instead of producing a request with no tenant to scope by.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    public static final String ROLE_CONSUMER = "GATEWAY_CONSUMER";
    public static final String ROLE_OPERATOR = "GATEWAY_OPERATOR";
    /** D1.2.3: reads ledger metadata, audit events, policy decisions and the review queue. Never writes. */
    public static final String ROLE_AUDITOR = "SECURITY_AUDITOR";

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http,
                                            JsonSecurityErrorHandler errors,
                                            ApiErrorWriter errorWriter,
                                            GatewayProperties properties,
                                            ConsoleProperties console,
                                            Environment environment) throws Exception {
        http
                .cors(cors -> cors.configurationSource(corsSource(console)))
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        // Phase 10: metrics on the management port only. On the API port this path is denied.
                        .requestMatchers(prometheusOnManagementPort(environment)).permitAll()
                        .requestMatchers("/error").permitAll()
                        // Console served same-origin from the image: static assets, runtime config and the SPA's own
                        // routes are public (they hold no data; every API call still needs a token). Nothing under
                        // /api or /actuator is listed here.
                        .requestMatchers(HttpMethod.GET, "/", "/index.html", "/favicon.ico", "/assets/**",
                                "/console-config.js", "/console", "/console/**", "/callback").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/chat").hasRole(ROLE_CONSUMER)
                        .requestMatchers(HttpMethod.POST, "/api/v1/chat/stream").hasRole(ROLE_CONSUMER)
                        .requestMatchers(HttpMethod.GET, "/api/v1/invocations/**")
                        .hasAnyRole(ROLE_CONSUMER, ROLE_OPERATOR)
                        // The caller's own usage, rolled up from the ledger (Phase 8). Tenant from the token.
                        .requestMatchers(HttpMethod.GET, "/api/v1/usage/**")
                        .hasAnyRole(ROLE_CONSUMER, ROLE_OPERATOR)
                        // The console live feed (Phase 9): hints about the caller's own tenant only.
                        .requestMatchers(HttpMethod.GET, "/api/v1/feed").hasAnyRole(ROLE_CONSUMER, ROLE_OPERATOR)
                        // Platform operator actions: budgets, cache purge (Phase 4), outbox backlog (Phase 8).
                        .requestMatchers("/api/v1/admin/**").hasRole(ROLE_OPERATOR)
                        // Prompt text is readable by the people who author it, not by operators.
                        // D1.2.3: the auditor's own read set. GET only; any other method falls through to denyAll.
                        .requestMatchers(HttpMethod.GET, "/api/v1/audit/**").hasRole(ROLE_AUDITOR)
                        // D1.2.4: the review queue. Reviewers read and decide; auditors read only.
                        .requestMatchers(HttpMethod.GET, "/api/v1/review-queue", "/api/v1/review-queue/*")
                        .hasAnyRole(ReviewPolicy.ROLE_REVIEWER, ROLE_AUDITOR)
                        .requestMatchers(HttpMethod.POST, "/api/v1/review-queue/*/decision")
                        .hasRole(ReviewPolicy.ROLE_REVIEWER)
                        .requestMatchers("/api/v1/prompts", "/api/v1/prompts/**")
                        .hasAnyRole(PromptAuthoringPolicy.ROLE_OWNER, PromptAuthoringPolicy.ROLE_ADMIN)
                        .anyRequest().denyAll())
                .oauth2ResourceServer(rs -> rs
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                        .authenticationEntryPoint(errors)
                        .accessDeniedHandler(errors))
                .exceptionHandling(e -> e.authenticationEntryPoint(errors).accessDeniedHandler(errors))
                // Before authentication, so an override attempt is refused even with a valid token.
                .addFilterBefore(new TenantOverrideRejectionFilter(errorWriter),
                        AbstractPreAuthenticatedProcessingFilter.class)
                // Plan 5.6: an oversized body is refused before it is parsed, even for a valid token.
                .addFilterBefore(new RequestSizeLimitFilter(properties.limits().maxRequestBytes(), errorWriter),
                        TenantOverrideRejectionFilter.class);
        return http.build();
    }

    /**
     * {@code /actuator/prometheus}, but only when the request arrived on the management port
     * ({@code management.server.port}, which a deployment does not publish beyond its own network). With no separate
     * management port there is no {@code local.management.port} and this never matches, so metrics are served nowhere
     * rather than on the public API port. Bounded labels keep tenants out of metrics; this keeps metrics away from
     * tenants.
     */
    static RequestMatcher prometheusOnManagementPort(Environment environment) {
        return request -> {
            String managementPort = environment.getProperty("local.management.port");
            return managementPort != null
                    && Integer.parseInt(managementPort) == request.getLocalPort()
                    && "/actuator/prometheus".equals(request.getRequestURI());
        };
    }

    /**
     * Cross-origin access for the console (Phase 9). No configured origin means no CORS configuration at all, so a
     * browser on another origin is refused. Bearer tokens only, never cookies, so credentials are not allowed.
     */
    static CorsConfigurationSource corsSource(ConsoleProperties console) {
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        if (console.allowedOrigins().isEmpty()) {
            return source;
        }
        if (console.allowedOrigins().stream().anyMatch(o -> o.contains("*"))) {
            throw new IllegalStateException("gateway.console.allowed-origins must list exact origins; wildcards are refused");
        }
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(console.allowedOrigins());
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key"));
        config.setExposedHeaders(List.of("Retry-After", "Location"));
        config.setAllowCredentials(false);
        config.setMaxAge(600L);
        source.registerCorsConfiguration("/api/**", config);
        return source;
    }

    @Bean
    JwtDecoder jwtDecoder(GatewayProperties properties, ResourceLoader resourceLoader) {
        GatewayProperties.Security security = properties.security();
        NimbusJwtDecoder decoder = buildDecoder(security, resourceLoader);

        OAuth2TokenValidator<Jwt> audience = new JwtClaimValidator<List<String>>("aud",
                aud -> aud != null && aud.contains(security.audience()));
        // Presence, type and size of tenant_id, sub and roles in one place (security review: a numeric tenant was a 500).
        OAuth2TokenValidator<Jwt> tenantPresent = new ClaimShapeValidator();
        // JwtTimestampValidator checks exp only when it is present; a token without exp would never expire.
        OAuth2TokenValidator<Jwt> expiryPresent = new JwtClaimValidator<Object>("exp", exp -> exp != null);

        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                expiryPresent,
                new JwtTimestampValidator(security.clockSkew()),
                new JwtIssuerValidator(security.issuer()),
                audience,
                tenantPresent));
        return decoder;
    }

    private static NimbusJwtDecoder buildDecoder(GatewayProperties.Security security, ResourceLoader loader) {
        boolean hasJwks = security.jwkSetUri() != null && !security.jwkSetUri().isBlank();
        boolean hasKey = security.publicKeyLocation() != null && !security.publicKeyLocation().isBlank();
        if (hasJwks == hasKey) {
            throw new IllegalStateException(
                    "Set exactly one of gateway.security.jwk-set-uri or gateway.security.public-key-location");
        }
        if (hasJwks) {
            return NimbusJwtDecoder.withJwkSetUri(security.jwkSetUri())
                    .jwsAlgorithm(SignatureAlgorithm.RS256)
                    .build();
        }
        try (InputStream in = loader.getResource(security.publicKeyLocation()).getInputStream()) {
            RSAPublicKey key = RsaKeyConverters.x509().convert(in);
            return NimbusJwtDecoder.withPublicKey(key).signatureAlgorithm(SignatureAlgorithm.RS256).build();
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read JWT public key from " + security.publicKeyLocation(), e);
        }
    }

    private static JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(TenantContextFactory::authorities);
        return converter;
    }
}
