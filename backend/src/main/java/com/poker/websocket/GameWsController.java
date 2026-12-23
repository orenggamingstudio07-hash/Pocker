package com.poker.websocket;

import com.mongodb.MongoException;
import com.poker.dto.GameActionRequest;
import com.poker.exception.ApiException;
import com.poker.exception.ErrorCodes;
import com.poker.game.engine.GameActionException;
import com.poker.service.TableService;
import com.poker.tournament.service.TournamentGameplayService;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageExceptionHandler;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Controller;

import java.security.Principal;
import java.util.UUID;

@Controller
public class GameWsController {

    private final TableService tableService;
    private final GameBroadcaster broadcaster;
    private final TournamentGameplayService tournament;
    private final GameSessionRegistry sessionRegistry;

    public GameWsController(TableService tableService, GameBroadcaster broadcaster, TournamentGameplayService tournament) {
        this(tableService, broadcaster, tournament, null);
    }

    @Autowired
    public GameWsController(TableService tableService, GameBroadcaster broadcaster, TournamentGameplayService tournament, GameSessionRegistry sessionRegistry) {
        this.tableService = tableService;
        this.broadcaster = broadcaster;
        this.tournament = tournament;
        this.sessionRegistry = sessionRegistry;
    }

    @MessageMapping("/game/{gameId}/action")
    public void action(
            @DestinationVariable UUID gameId,
            @Valid GameActionRequest request,
            Principal principal,
            StompHeaderAccessor accessor
    ) {
        UUID userId = UUID.fromString(principal.getName());
        if (sessionRegistry != null && accessor != null && accessor.getSessionId() != null
                && !sessionRegistry.isActiveSession(accessor.getSessionId(), userId, gameId)) {
            broadcaster.sendError(gameId, userId, "DEVICE_REPLACED", "A newer device is active for this table.");
            return;
        }
        String deviceId = accessor != null ? accessor.getFirstNativeHeader("X-Device-Id") : null;
        if ((deviceId == null || deviceId.isBlank()) && sessionRegistry != null && accessor != null) {
            deviceId = sessionRegistry.activeDeviceId(accessor.getSessionId(), userId, gameId);
        }
        try {
            if (tableService.isTournamentTable(gameId)) tournament.act(gameId, userId, request);
            else tableService.applyAction(gameId, userId, request, deviceId);
        } catch (ApiException ex) {
            broadcaster.sendError(gameId, userId, ex.getCode(), ex.getMessage());
        } catch (GameActionException ex) {
            broadcaster.sendError(gameId, userId, ex.getCode(), ex.getMessage());
        } catch (DataAccessException | MongoException ex) {
            broadcaster.sendError(gameId, userId, "GAME_UNAVAILABLE", "The game service is temporarily unavailable. Wait for the current table state.");
        } catch (IllegalArgumentException ex) {
            broadcaster.sendError(gameId, userId, ErrorCodes.INVALID_GAME_ACTION, ex.getMessage());
        }
    }

    @MessageExceptionHandler
    public void handle(Exception ex, Principal principal) {
        if (principal == null) {
            return;
        }
        UUID userId = UUID.fromString(principal.getName());
        String code = ex instanceof ApiException api ? api.getCode() : ErrorCodes.INVALID_GAME_ACTION;
        String message = ex.getMessage() == null ? "Invalid game action." : ex.getMessage();
        broadcaster.sendError(null, userId, code, message);
    }
}
