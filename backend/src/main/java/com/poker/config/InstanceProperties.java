package com.poker.config;

import com.poker.exception.ApiException;
import com.poker.game.variants.Variants;
import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.http.HttpStatus;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@ConfigurationProperties(prefix = "app.instance")
public class InstanceProperties {

    public static final String ALL_VARIANTS = "ALL";
    private static final Set<String> SUPPORTED_VALUES = Set.of(
            ALL_VARIANTS,
            "TEXAS_HOLDEM",
            "OMAHA",
            "PINEAPPLE",
            "FIVE_CARD_DRAW",
            "RAZZ"
    );

    private String gameVariant = ALL_VARIANTS;
    private String instanceId = "local";
    private long ownerLeaseSeconds = 60;
    private final String processToken = UUID.randomUUID().toString();

    public InstanceProperties() {
    }

    public InstanceProperties(String gameVariant, String instanceId) {
        setGameVariant(gameVariant);
        setInstanceId(instanceId);
    }

    @PostConstruct
    void validate() {
        String normalized = normalizeVariant(gameVariant);
        if (!SUPPORTED_VALUES.contains(normalized)) {
            throw new IllegalStateException(
                    "Unsupported GAME_VARIANT '" + gameVariant + "'. Expected one of: " + SUPPORTED_VALUES
            );
        }
        this.gameVariant = normalized;
        if (this.instanceId == null || this.instanceId.isBlank()) {
            this.instanceId = "local";
        } else {
            this.instanceId = this.instanceId.trim();
        }
    }

    public String getGameVariant() {
        return gameVariant;
    }

    public void setGameVariant(String gameVariant) {
        this.gameVariant = normalizeVariant(gameVariant);
    }

    public String getInstanceId() {
        return instanceId;
    }

    public void setInstanceId(String instanceId) {
        this.instanceId = instanceId == null || instanceId.isBlank() ? "local" : instanceId.trim();
    }

    public String getProcessToken() {
        return processToken;
    }

    public long getOwnerLeaseSeconds() {
        return ownerLeaseSeconds;
    }

    public void setOwnerLeaseSeconds(long ownerLeaseSeconds) {
        this.ownerLeaseSeconds = Math.max(5, ownerLeaseSeconds);
    }

    public boolean isAllVariants() {
        return ALL_VARIANTS.equals(gameVariant);
    }

    public boolean supportsVariant(String variant) {
        if (isAllVariants()) {
            return true;
        }
        if (variant == null || variant.isBlank()) {
            return false;
        }
        try {
            String canonical = Variants.create(variant.trim().toUpperCase(Locale.ROOT)).getName();
            return gameVariant.equalsIgnoreCase(canonical);
        } catch (IllegalArgumentException ex) {
            return gameVariant.equalsIgnoreCase(variant.trim());
        }
    }

    public void assertSupportsVariant(String variant) {
        if (!supportsVariant(variant)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "VARIANT_NOT_SUPPORTED",
                    "This backend instance (" + instanceId + ") only handles " + gameVariant
                            + " tables, not " + (variant == null ? "UNKNOWN" : variant) + "."
            );
        }
    }

    private static String normalizeVariant(String raw) {
        if (raw == null || raw.isBlank()) {
            return ALL_VARIANTS;
        }
        return raw.trim().toUpperCase(Locale.ROOT);
    }
}
