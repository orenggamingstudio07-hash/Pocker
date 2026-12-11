package com.poker.config;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

@ConfigurationProperties(prefix = "app.jwt")
public class JwtProperties {

    private static final String DEV_FALLBACK_SECRET = "local-dev-only-change-me-use-32b-min-secret";

    private final Environment environment;
    private String secret;
    private long expirationMs = 86_400_000L;

    public JwtProperties(Environment environment) {
        this.environment = environment;
    }

    @PostConstruct
    void validateProdSecret() {
        if (environment != null && environment.acceptsProfiles(Profiles.of("prod"))) {
            if (secret == null || secret.isBlank() || DEV_FALLBACK_SECRET.equals(secret) || secret.length() < 32) {
                throw new IllegalStateException(
                        "JWT_SECRET must be explicitly configured (min 32 chars, non-dev) when 'prod' profile is active"
                );
            }
        }
    }

    public String getSecret() {
        return secret;
    }

    public void setSecret(String secret) {
        this.secret = secret;
    }

    public long getExpirationMs() {
        return expirationMs;
    }

    public void setExpirationMs(long expirationMs) {
        this.expirationMs = expirationMs;
    }
}
