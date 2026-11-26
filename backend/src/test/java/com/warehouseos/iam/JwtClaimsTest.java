package com.warehouseos.iam;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import static org.assertj.core.api.Assertions.assertThat;

class JwtClaimsTest {

    private static final String ISSUER = "https://issuer.invalid/realms/test";
    private static final String AUDIENCE = "warehouseos-api";
    private final Instant now = Instant.now();

    @Test
    void acceptsOnlyCurrentAccessTokenClaimsForTheConfiguredIssuerAndAudience() {
        var validators = SecurityConfiguration.claimValidators(ISSUER, AUDIENCE);
        assertThat(validators.validate(claims(ISSUER, AUDIENCE, "Bearer", now.plusSeconds(60))).hasErrors()).isFalse();
        assertThat(validators.validate(claims(ISSUER, AUDIENCE, "Bearer", now.minusSeconds(1))).hasErrors()).isTrue();
        assertThat(validators.validate(claims(ISSUER, AUDIENCE, "Bearer", null)).hasErrors()).isTrue();
        assertThat(validators.validate(claims(ISSUER, AUDIENCE, "ID", now.plusSeconds(60))).hasErrors()).isTrue();
        assertThat(validators.validate(claims(ISSUER, "other-api", "Bearer", now.plusSeconds(60))).hasErrors()).isTrue();
        assertThat(validators.validate(claims(ISSUER + "-other", AUDIENCE, "Bearer", now.plusSeconds(60)))
                .hasErrors()).isTrue();
    }

    private Jwt claims(String issuer, String audience, String type, Instant expiration) {
        var claims = new HashMap<String, Object>(
                Map.of("iss", issuer, "aud", List.of(audience), "typ", type, "sub", "account"));
        if (expiration != null) claims.put("exp", expiration);
        return new Jwt("claim-fixture", expiration == null ? null : expiration.minusSeconds(30), expiration,
                Map.of("alg", "RS256"), claims);
    }
}
