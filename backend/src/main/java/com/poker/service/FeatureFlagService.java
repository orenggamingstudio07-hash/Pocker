package com.poker.service;

import com.poker.entity.PlatformFeatureFlags;
import com.poker.exception.ApiException;
import com.poker.repository.PlatformFeatureFlagsRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.Map;

@Service
public class FeatureFlagService {

    private final PlatformFeatureFlagsRepository repository;

    public FeatureFlagService() {
        this(null);
    }

    @Autowired
    public FeatureFlagService(@Autowired(required = false) PlatformFeatureFlagsRepository repository) {
        this.repository = repository;
    }

    public boolean isTournamentsEnabled() {
        if (repository == null) {
            return true;
        }
        return repository.findById(PlatformFeatureFlags.GLOBAL_ID)
                .map(PlatformFeatureFlags::isTournamentsEnabled)
                .orElse(true);
    }

    public boolean isCreateRoomEnabled() {
        if (repository == null) {
            return true;
        }
        return repository.findById(PlatformFeatureFlags.GLOBAL_ID)
                .map(PlatformFeatureFlags::isCreateRoomEnabled)
                .orElse(true);
    }

    public void assertTournamentsEnabled() {
        if (!isTournamentsEnabled()) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "FEATURE_DISABLED",
                    "Tournaments are currently disabled by administrator."
            );
        }
    }

    public void assertCreateRoomEnabled() {
        if (!isCreateRoomEnabled()) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    "FEATURE_DISABLED",
                    "Create Room is currently disabled by administrator."
            );
        }
    }

    public Map<String, Boolean> snapshot() {
        return Map.of(
                "tournamentsEnabled", isTournamentsEnabled(),
                "createRoomEnabled", isCreateRoomEnabled()
        );
    }
}
