package com.poker.dto;

import java.util.UUID;

public record RoomPreviewResponse(
        UUID id,
        String name,
        String variant,
        int smallBlind,
        int bigBlind,
        int startingChips,
        int maxPlayers,
        int playerCount,
        String status,
        boolean handInProgress,
        String roomCode
) {
}
