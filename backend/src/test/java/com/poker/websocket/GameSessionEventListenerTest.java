package com.poker.websocket;

import com.poker.service.TableService;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GameSessionEventListenerTest {

    @Test
    void parsesUserQueueDestination() {
        UUID tableId = UUID.fromString("11111111-1111-1111-1111-111111111111");
        assertEquals(tableId, GameSessionEventListener.tableIdFrom("/user/queue/game/" + tableId));
        assertEquals(tableId, GameSessionEventListener.tableIdFrom("/queue/game/" + tableId));
        assertNull(GameSessionEventListener.tableIdFrom("/user/queue/errors"));
        assertNull(GameSessionEventListener.tableIdFrom(null));
    }

    @Test
    void disconnectAfterMissedHeartbeats_marksPlayerDisconnectedAndPublishesEvent() {
        GameSessionRegistry registry = new GameSessionRegistry();
        TableService tableService = mock(TableService.class);
        GameBroadcaster broadcaster = mock(GameBroadcaster.class);
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        GameSessionEventListener listener = new GameSessionEventListener(registry, tableService, broadcaster, events);

        UUID userId = UUID.randomUUID();
        UUID tableId = UUID.randomUUID();
        registry.subscribe("ws-hb-1", userId, tableId);
        when(tableService.markConnected(tableId, userId, false)).thenReturn(true);

        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.DISCONNECT);
        accessor.setSessionId("ws-hb-1");
        Message<byte[]> msg = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
        listener.onDisconnect(new SessionDisconnectEvent(this, msg, "ws-hb-1", CloseStatus.SESSION_NOT_RELIABLE));

        verify(tableService).markConnected(tableId, userId, false);
        verify(events).publishEvent(new TableUpdatedEvent(tableId, WsEventType.PLAYER_DISCONNECTED));
    }
}
