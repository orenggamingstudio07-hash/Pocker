package com.poker.operations;

import org.springframework.data.mongodb.repository.MongoRepository;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface OperatorSessionRepository extends MongoRepository<OperatorSession, String> {
    Optional<OperatorSession> findByPlayerId(String playerId);

    List<OperatorSession> findByPartnerCodeAndUserId(String partnerCode, String userId);

    List<OperatorSession> findByPartnerCodeAndUsername(String partnerCode, String username);

    default Collection<String> resolvePlayerIds(String playerId) {
        if (playerId == null || playerId.isBlank()) {
            return List.of();
        }
        OperatorSession current = findByPlayerId(playerId).orElse(null);
        if (current == null || current.getPartnerCode() == null || current.getPartnerCode().isBlank()) {
            return List.of(playerId);
        }
        Set<String> ids = new LinkedHashSet<>();
        ids.add(playerId);
        if (current.getUserId() != null && !current.getUserId().isBlank()) {
            findByPartnerCodeAndUserId(current.getPartnerCode(), current.getUserId())
                    .forEach(s -> {
                        if (s.getPlayerId() != null && !s.getPlayerId().isBlank()) {
                            ids.add(s.getPlayerId());
                        }
                    });
        } else if (current.getUsername() != null && !current.getUsername().isBlank()) {
            findByPartnerCodeAndUsername(current.getPartnerCode(), current.getUsername())
                    .forEach(s -> {
                        if (s.getPlayerId() != null && !s.getPlayerId().isBlank()) {
                            ids.add(s.getPlayerId());
                        }
                    });
        }
        return List.copyOf(ids);
    }
}
