package com.poker.service;

import com.poker.entity.PlatformFeatureFlags;
import com.poker.exception.ApiException;
import com.poker.repository.PlatformFeatureFlagsRepository;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FeatureFlagServiceTest {

    @Test
    void defaultsToEnabledWhenNoDocumentExists() {
        PlatformFeatureFlagsRepository repo = mock(PlatformFeatureFlagsRepository.class);
        when(repo.findById(PlatformFeatureFlags.GLOBAL_ID)).thenReturn(Optional.empty());
        FeatureFlagService service = new FeatureFlagService(repo);

        assertTrue(service.isTournamentsEnabled());
        assertTrue(service.isCreateRoomEnabled());
        assertDoesNotThrow(service::assertTournamentsEnabled);
        assertDoesNotThrow(service::assertCreateRoomEnabled);
    }

    @Test
    void blocksDisabledFeaturesWithFeatureDisabledError() {
        PlatformFeatureFlagsRepository repo = mock(PlatformFeatureFlagsRepository.class);
        PlatformFeatureFlags flags = new PlatformFeatureFlags();
        flags.setTournamentsEnabled(false);
        flags.setCreateRoomEnabled(false);
        when(repo.findById(PlatformFeatureFlags.GLOBAL_ID)).thenReturn(Optional.of(flags));
        FeatureFlagService service = new FeatureFlagService(repo);

        assertFalse(service.isTournamentsEnabled());
        assertFalse(service.isCreateRoomEnabled());

        ApiException tEx = assertThrows(ApiException.class, service::assertTournamentsEnabled);
        assertEquals("FEATURE_DISABLED", tEx.getCode());

        ApiException rEx = assertThrows(ApiException.class, service::assertCreateRoomEnabled);
        assertEquals("FEATURE_DISABLED", rEx.getCode());
    }
}
