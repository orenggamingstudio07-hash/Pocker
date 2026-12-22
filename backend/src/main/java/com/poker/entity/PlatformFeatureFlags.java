package com.poker.entity;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Document(collection = "platform_feature_flags")
public class PlatformFeatureFlags {

    public static final String GLOBAL_ID = "global";

    @Id
    private String id = GLOBAL_ID;
    private boolean tournamentsEnabled = true;
    private boolean createRoomEnabled = true;
    private Instant updatedAt;
    private String updatedBy;

    public PlatformFeatureFlags() {
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public boolean isTournamentsEnabled() {
        return tournamentsEnabled;
    }

    public void setTournamentsEnabled(boolean tournamentsEnabled) {
        this.tournamentsEnabled = tournamentsEnabled;
    }

    public boolean isCreateRoomEnabled() {
        return createRoomEnabled;
    }

    public void setCreateRoomEnabled(boolean createRoomEnabled) {
        this.createRoomEnabled = createRoomEnabled;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    public String getUpdatedBy() {
        return updatedBy;
    }

    public void setUpdatedBy(String updatedBy) {
        this.updatedBy = updatedBy;
    }
}
