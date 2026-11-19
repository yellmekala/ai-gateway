// Copyright (c) 2026 the owner of this repository. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
// Canary: ai-gateway-canary-d55cd71ed1a7467290bf
package com.explore.aigateway.aggregator.config;

import com.explore.aigateway.aggregator.api.JsonSecurityErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ResourceLoader;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.util.matcher.RequestMatcher;

import java.io.IOException;
import java.io.InputStream;
import java.security.interfaces.RSAPublicKey;
import java.util.List;

/**
 * Stateless JWT resource server, validated the way the gateway's is (RS256 only, issuer, audience, expiry with a
 * bounded skew, a tenant claim that must be present) but configured here: the two deployables share no code.
 * <p>
 * Dead-letter actions are by role: a PLATFORM_OPERATOR asks, a PLATFORM_ADMIN decides. The "different person"
 * rule is on the token subject in the service, not on roles, so one person holding both still cannot self-approve.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    public static final String ROLE_CONSUMER = "GATEWAY_CONSUMER";
    public static final String ROLE_OPERATOR = "GATEWAY_OPERATOR";
    public static final String ROLE_PLATFORM_OPERATOR = "PLATFORM_OPERATOR";
    public static final String ROLE_PLATFORM_ADMIN = "PLATFORM_ADMIN";
    public static final String TENANT_CLAIM = "tenant_id";
    public static final String ROLES_CLAIM = "roles";

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, JsonSecurityErrorHandler errors,
                                            Environment environment) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        // Phase 10: metrics on the management port only, as in the gateway (no shared code).
                        .requestMatchers(prometheusOnManagementPort(environment)).permitAll()
                        .requestMatchers("/error").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/usage/**")
                        .hasAnyRole(ROLE_CONSUMER, ROLE_OPERATOR)
                        .requestMatchers(HttpMethod.GET, "/api/v1/admin/dlq", "/api/v1/admin/dlq/**")
                        .hasAnyRole(ROLE_PLATFORM_OPERATOR, ROLE_PLATFORM_ADMIN)
                        .requestMatchers(HttpMethod.POST, "/api/v1/admin/dlq/*/request-replay",
                                "/api/v1/admin/dlq/*/request-discard")
                        .hasRole(ROLE_PLATFORM_OPERATOR)
                        .requestMatchers(HttpMethod.POST, "/api/v1/admin/dlq/*/approve", "/api/v1/admin/dlq/*/reject")
                        .hasRole(ROLE_PLATFORM_ADMIN)
                        .anyRequest().denyAll())
                .oauth2ResourceServer(rs -> rs
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(converter()))
                        .authenticationEntryPoint(errors)
                        .accessDeniedHandler(errors))
                .exceptionHandling(e -> e.authenticationEntryPoint(errors).accessDeniedHandler(errors));
        return http.build();
    }

    /**
     * {@code /actuator/prometheus} only when the request arrived on the management port
     * ({@code management.server.port}). With no separate management port this never matches: metrics are then served
     * nowhere rather than on the API port.
     */
    static RequestMatcher prometheusOnManagementPort(Environment environment) {
        return request -> {
            String managementPort = environment.getProperty("local.management.port");
            return managementPort != null
                    && Integer.parseInt(managementPort) == request.getLocalPort()
                    && "/actuator/prometheus".equals(request.getRequestURI());
        };
    }

    @Bean
    JwtDecoder jwtDecoder(AggregatorProperties properties, ResourceLoader loader) {
        AggregatorProperties.Security security = properties.security();
        boolean hasJwks = security.jwkSetUri() != null && !security.jwkSetUri().isBlank();
        boolean hasKey = security.publicKeyLocation() != null && !security.publicKeyLocation().isBlank();
        if (hasJwks == hasKey) {
            throw new IllegalStateException(
                    "Set exactly one of aggregator.security.jwk-set-uri or aggregator.security.public-key-location");
        }
        NimbusJwtDecoder decoder;
        if (hasJwks) {
            decoder = NimbusJwtDecoder.withJwkSetUri(security.jwkSetUri()).jwsAlgorithm(SignatureAlgorithm.RS256).build();
        } else {
            try (InputStream in = loader.getResource(security.publicKeyLocation()).getInputStream()) {
                RSAPublicKey key = RsaKeyConverters.x509().convert(in);
                decoder = NimbusJwtDecoder.withPublicKey(key).signatureAlgorithm(SignatureAlgorithm.RS256).build();
            } catch (IOException e) {
                throw new IllegalStateException("Cannot read JWT public key from " + security.publicKeyLocation(), e);
            }
        }
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(security.clockSkew()),
                new JwtIssuerValidator(security.issuer()),
                new JwtClaimValidator<List<String>>("aud", aud -> aud != null && aud.contains(security.audience())),
                new JwtClaimValidator<String>(TENANT_CLAIM, t -> t != null && !t.isBlank())));
        return decoder;
    }

    private static JwtAuthenticationConverter converter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter((Jwt jwt) -> {
            List<String> roles = jwt.getClaimAsStringList(ROLES_CLAIM);
            if (roles == null) {
                return List.<GrantedAuthority>of();
            }
            return roles.stream().<GrantedAuthority>map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList();
        });
        return converter;
    }
}
