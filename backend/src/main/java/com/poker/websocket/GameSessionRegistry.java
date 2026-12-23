package com.poker.websocket;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class GameSessionRegistry {

    private final Map<String, SessionBinding> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, Set<UUID>> subscribersByTable = new ConcurrentHashMap<>();
    private final Map<String, Integer> seatsByUserTable = new ConcurrentHashMap<>();
    private final Map<String, String> activeSessionByUserTable = new ConcurrentHashMap<>();

    public synchronized String subscribe(String sessionId, UUID userId, UUID tableId) {
        return subscribe(sessionId, userId, tableId, null);
    }

    public synchronized String subscribe(String sessionId, UUID userId, UUID tableId, String deviceId) {
        var binding = new SessionBinding(userId, tableId, deviceId);
        if (binding.equals(sessions.get(sessionId))) {
            activeSessionByUserTable.put(key(userId, tableId), sessionId);
            return null;
        }
        removeSession(sessionId);
        String k = key(userId, tableId);
        String previousSession = activeSessionByUserTable.put(k, sessionId);
        if (previousSession != null && !previousSession.equals(sessionId)) {
            removeSessionInternal(previousSession);
        } else {
            previousSession = null;
        }
        sessions.put(sessionId, binding);
        subscribersByTable.computeIfAbsent(tableId, id -> ConcurrentHashMap.newKeySet()).add(userId);
        seatsByUserTable.merge(k, 1, Integer::sum);
        return previousSession;
    }

    public String activeDeviceId(String sessionId, UUID userId, UUID tableId) {
        if (!isActiveSession(sessionId, userId, tableId)) {
            return null;
        }
        SessionBinding binding = sessions.get(sessionId);
        return binding == null ? null : binding.deviceId();
    }

    public boolean isActiveSession(String sessionId, UUID userId, UUID tableId) {
        if (sessionId == null || userId == null || tableId == null) {
            return false;
        }
        return sessionId.equals(activeSessionByUserTable.get(key(userId, tableId)));
    }

    public synchronized SessionBinding removeSession(String sessionId) {
        SessionBinding binding = removeSessionInternal(sessionId);
        if (binding != null) {
            activeSessionByUserTable.remove(key(binding.userId(), binding.tableId()), sessionId);
        }
        return binding;
    }

    private SessionBinding removeSessionInternal(String sessionId) {
        SessionBinding binding = sessions.remove(sessionId);
        if (binding == null) {
            return null;
        }
        String key = key(binding.userId(), binding.tableId());
        seatsByUserTable.compute(key, (ignored, count) -> {
            if (count == null || count <= 1) {
                Set<UUID> subscribers = subscribersByTable.get(binding.tableId());
                if (subscribers != null) {
                    subscribers.remove(binding.userId());
                    if (subscribers.isEmpty()) subscribersByTable.remove(binding.tableId());
                }
                return null;
            }
            return count - 1;
        });
        return binding;
    }

    public boolean hasRemainingSessions(UUID userId, UUID tableId) {
        return seatsByUserTable.getOrDefault(key(userId, tableId), 0) > 0;
    }

    public Set<UUID> subscribers(UUID tableId) {
        return Set.copyOf(subscribersByTable.getOrDefault(tableId, Set.of()));
    }

    public synchronized void releaseTable(UUID tableId) {
        var bound = sessions.entrySet().stream().filter(entry -> tableId.equals(entry.getValue().tableId())).map(Map.Entry::getKey).toList();
        bound.forEach(this::removeSession);
    }

    private static String key(UUID userId, UUID tableId) {
        return userId + ":" + tableId;
    }

    public record SessionBinding(UUID userId, UUID tableId, String deviceId) {
        public SessionBinding(UUID userId, UUID tableId) {
            this(userId, tableId, null);
        }
    }
}
