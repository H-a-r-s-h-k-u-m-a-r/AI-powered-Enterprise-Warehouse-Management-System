package com.warehouseos.iam;

import java.time.Duration;
import java.util.Objects;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;

import com.warehouseos.audit.AuditLog;

@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

    private static final Logger LOG = LoggerFactory.getLogger(SecurityConfiguration.class);

    @Bean
    @Profile("standalone")
    SecurityFilterChain standaloneSecurity(HttpSecurity http) throws Exception {
        return http.authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                .requestCache(AbstractHttpConfigurer::disable).build();
    }

    @Bean
    @Profile("local")
    SecurityFilterChain localSecurity(HttpSecurity http, AuditLog audit) throws Exception {
        return http.csrf(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .headers(headers -> headers
                        .referrerPolicy(policy -> policy.policy(ReferrerPolicy.NO_REFERRER))
                        .contentSecurityPolicy(policy -> policy.policyDirectives("default-src 'none'; frame-ancestors 'none'; base-uri 'none'")))
                .authorizeHttpRequests(requests -> requests.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/api/v1/me", "/api/v1/me/warehouses", "/api/v1/tenants/**",
                                "/api/v1/companies/**", "/api/v1/warehouses/**", "/api/v1/iam/**",
                                "/api/v1/audit/**", "/api/v1/master/**", "/api/v1/inbound/**", "/api/v1/inventory/**",
                                "/api/v1/outbound/**", "/api/v1/waves/**", "/api/v1/execution/**",
                                "/api/v1/shipping/**", "/api/v1/console/**", "/api/v1/integration/**", "/api/v1/copilot/**", "/api/v1/support/**",
                                "/api/v1/recovery/**", "/api/v1/prediction/**", "/api/v1/automation/**",
                                "/api/v1/operations/instance", "/api/v1/operations/instance/summary",
                                "/api/v1/administration/**").authenticated()
                        .anyRequest().denyAll())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, exception) -> reject(audit, response, 401))
                        .accessDeniedHandler((request, response, exception) -> reject(audit, response, 403)))
                .oauth2ResourceServer(server -> server
                        .authenticationEntryPoint((request, response, exception) -> reject(audit, response, 401))
                        .jwt(jwt -> {}))
                .build();
    }

    @Bean
    @Profile("local")
    JwtDecoder jwtDecoder(@Value("${warehouse.oidc.issuer}") String issuer,
            @Value("${warehouse.oidc.audience}") String audience,
            @Value("${warehouse.oidc.jwks-uri:${warehouse.oidc.issuer}/protocol/openid-connect/certs}") String jwksUri) {
        var decoder = NimbusJwtDecoder.withJwkSetUri(jwksUri)
                .jwsAlgorithm(SignatureAlgorithm.RS256).build();
        decoder.setJwtValidator(claimValidators(issuer, audience));
        return decoder;
    }

    static OAuth2TokenValidator<Jwt> claimValidators(String issuer, String audience) {
        return new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(Duration.ZERO), new JwtIssuerValidator(issuer),
                new JwtClaimValidator<java.time.Instant>("exp", Objects::nonNull),
                new JwtClaimValidator<java.util.List<String>>("aud", values -> values != null && values.contains(audience)),
                new JwtClaimValidator<String>("typ", "Bearer"::equals),
                new JwtClaimValidator<String>("sub", subject -> subject != null && !subject.isBlank()));
    }

    private static void reject(AuditLog audit, HttpServletResponse response, int status) throws java.io.IOException {
        try {
            audit.security(status == 401 ? "AUTHENTICATION_REQUIRED" : "ACCESS_DENIED");
        } catch (RuntimeException unavailable) {
            LOG.warn("Could not persist WarehouseOS security event for HTTP {}", status);
        }
        response.setStatus(status);
        response.setContentType("application/problem+json");
        if (status == 401) {
            response.setHeader("WWW-Authenticate", "Bearer");
            response.getWriter().write("{\"status\":401,\"detail\":\"A valid access token is required.\"}");
        } else {
            response.getWriter().write("{\"status\":403,\"detail\":\"This identity lacks the required permission.\"}");
        }
    }
}
