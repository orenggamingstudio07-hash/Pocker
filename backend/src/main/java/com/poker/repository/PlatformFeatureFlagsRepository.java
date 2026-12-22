package com.poker.repository;

import com.poker.entity.PlatformFeatureFlags;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface PlatformFeatureFlagsRepository extends MongoRepository<PlatformFeatureFlags, String> {
}
