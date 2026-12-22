package com.poker.websocket;

import com.poker.exception.ApiException;
import com.poker.service.TableService;
import com.poker.tournament.service.TournamentGameplayService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;

import java.security.Principal;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class GameSessionEventListener {

    private static final Pattern GAME_QUEUE = Pattern.compile("(?:/user)?/queue/game/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})");

    private final GameSessionRegistry sessionRegistry;
    private final TableService tableService;
    private final GameBroadcaster broadcaster;
    private final ApplicationEventPublisher events;
    private final TournamentGameplayService tournamentGameplayService;
    private final GameSocketConnections socketConnections;

    public GameSessionEventListener(
            GameSessionRegistry sessionRegistry,
            TableService tableService,
            GameBroadcaster broadcaster,
            ApplicationEventPublisher events
    ) {
        this(sessionRegistry, tableService, broadcaster, events, null, null);
    }

    @Autowired
    public GameSessionEventListener(
            GameSessionRegistry sessionRegistry,
            TableService tableService,
            GameBroadcaster broadcaster,
            ApplicationEventPublisher events,
            TournamentGameplayService tournamentGameplayService,
            GameSocketConnections socketConnections
    ) {
        this.sessionRegistry = sessionRegistry;
        this.tableService = tableService;
        this.broadcaster = broadcaster;
        this.events = events;
        this.tournamentGameplayService = tournamentGameplayService;
        this.socketConnections = socketConnections;
    }

    @EventListener
    public void onSubscribe(SessionSubscribeEvent event) {
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
        Principal principal = accessor.getUser();
        UUID tableId = tableIdFrom(accessor.getDestination());
        if (principal == null || tableId == null || accessor.getSessionId() == null) {
            return;
        }
        UUID userId = UUID.fromString(principal.getName());
        try {
            if (tableService.isTournamentTable(tableId)) {
                if (tournamentGameplayService != null && !tournamentGameplayService.canSubscribe(tableId, userId)) {
                    broadcaster.sendError(tableId, userId, "VARIANT_NOT_SUPPORTED", "Tournament table is not available on this instance.");
                    return;
                }
                String replaced = sessionRegistry.subscribe(accessor.getSessionId(), userId, tableId);
                if (replaced != null && socketConnections != null) {
                    socketConnections.closeSession(replaced);
                }
                broadcaster.sendTournamentToUser(tableId, userId, WsEventType.GAME_STATE);
                return;
            }
            tableService.assertCashTableSupported(tableId);
            String deviceId = accessor.getFirstNativeHeader("X-Device-Id");
            if (deviceId != null && !deviceId.isBlank()) {
                tableService.claimDevice(tableId, userId, deviceId);
            }
            String replaced = sessionRegistry.subscribe(accessor.getSessionId(), userId, tableId);
            if (replaced != null && socketConnections != null) {
                socketConnections.closeSession(replaced);
            }
            boolean reconnected = tableService.markConnected(tableId, userId, true);
            broadcaster.sendToUser(tableId, userId, WsEventType.GAME_STATE);
            if (reconnected) {
                events.publishEvent(new TableUpdatedEvent(tableId, WsEventType.PLAYER_RECONNECTED));
            }
        } catch (ApiException ex) {
            broadcaster.sendError(tableId, userId, ex.getCode(), ex.getMessage());
        }
    }

    @EventListener
    public void onDisconnect(SessionDisconnectEvent event) {
        GameSessionRegistry.SessionBinding binding = sessionRegistry.removeSession(event.getSessionId());
        if (binding == null) {
            return;
        }
        if (sessionRegistry.hasRemainingSessions(binding.userId(), binding.tableId())) {
            return;
        }
        if (tableService.isTournamentTable(binding.tableId())) return;
        tableService.markConnected(binding.tableId(), binding.userId(), false);
        events.publishEvent(new TableUpdatedEvent(binding.tableId(), WsEventType.PLAYER_DISCONNECTED));
    }

    static UUID tableIdFrom(String destination) {
        if (destination == null) {
            return null;
        }
        Matcher matcher = GAME_QUEUE.matcher(destination);
        if (!matcher.matches()) {
            return null;
        }
        return UUID.fromString(matcher.group(1));
    }
}
