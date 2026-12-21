package com.poker.game.engine;

import com.poker.dto.MatchmakingRequest;
import com.poker.exception.InvalidGameActionException;
import com.poker.game.model.Card;
import com.poker.game.variants.FiveCardDrawVariant;
import com.poker.game.variants.TexasHoldemVariant;
import com.poker.matchmaking.MatchmakingService;
import com.poker.service.TableService;
import com.poker.tournament.dto.BlindLevelRequest;
import com.poker.tournament.dto.CreateTournamentRequest;
import com.poker.tournament.entity.TournamentStartMode;
import com.poker.tournament.entity.TournamentTableMode;
import com.poker.tournament.entity.TournamentVisibility;
import com.poker.tournament.repository.TournamentBlindScheduleRepository;
import com.poker.tournament.repository.TournamentRepository;
import com.poker.tournament.service.DefaultTournamentService;
import com.poker.wallet.StakeEscrowService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FiveCardDrawCorrectionTest {

    @Test
    void variantMaxPlayersIsSixForFiveCardDrawAndTenForHoldem() {
        assertEquals(6, new FiveCardDrawVariant().maxPlayers());
        assertEquals(10, new TexasHoldemVariant().maxPlayers());
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3, 4, 5, 6})
    void supportsTwoThroughSixPlayerTablesWithZeroAndFiveCardDraws(int playerCount) {
        TexasHoldemEngine engine = new TexasHoldemEngine(
                new TableConfig(10, 20, 1000, playerCount, 5),
                new FiveCardDrawVariant(),
                new SecureRandom()
        );
        for (int i = 0; i < playerCount; i++) {
            engine.sitPlayer("p" + i, "Player" + i, i, 1000);
        }
        engine.startHand();
        while (engine.state().getStatus() == GameStatus.PRE_FLOP) {
            String actor = EngineHands.currentId(engine);
            var legal = engine.legalActions(actor);
            engine.apply(legal.allows(ActionType.CALL) ? PlayerAction.call(actor) : PlayerAction.check(actor));
        }
        assertEquals(GameStatus.DRAW, engine.state().getStatus());

        Set<String> previousHands = new HashSet<>();
        for (int i = 0; i < playerCount; i++) {
            String actor = EngineHands.currentId(engine);
            List<Card> before = List.copyOf(engine.state().player(actor).getHoleCards());
            if (i == 0) {
                engine.apply(PlayerAction.draw(actor, List.of())); // 0-card stand pat
                assertEquals(before, engine.state().player(actor).getHoleCards());
            } else {
                Set<String> beforeCodes = new HashSet<>();
                before.forEach(c -> beforeCodes.add(c.code()));
                engine.apply(PlayerAction.draw(actor, List.of(0, 1, 2, 3, 4))); // 5-card draw
                for (Card drawn : engine.state().player(actor).getHoleCards()) {
                    assertFalse(beforeCodes.contains(drawn.code()),
                            "Player " + actor + " received own discarded card " + drawn.code());
                }
            }
            engine.state().player(actor).getHoleCards().forEach(c -> assertTrue(previousHands.add(c.code())));
        }
        assertEquals(GameStatus.SECOND_BET, engine.state().getStatus());
        assertEquals(playerCount * 5, previousHands.size());
    }

    @Test
    void legacyTenPlayerExtremeDeckExhaustionFailsAtomicallyWithoutReturningSelfDiscards() {
        TexasHoldemEngine engine = new TexasHoldemEngine(
                new TableConfig(10, 20, 1000, 10, 5),
                new FiveCardDrawVariant(),
                new SecureRandom()
        );
        for (int i = 0; i < 10; i++) {
            engine.sitPlayer("p" + i, "Player" + i, i, 1000);
        }
        engine.startHand();
        while (engine.state().getStatus() == GameStatus.PRE_FLOP) {
            String actor = EngineHands.currentId(engine);
            var legal = engine.legalActions(actor);
            engine.apply(legal.allows(ActionType.CALL) ? PlayerAction.call(actor) : PlayerAction.check(actor));
        }
        assertEquals(GameStatus.DRAW, engine.state().getStatus());

        String firstDrawer = EngineHands.currentId(engine);
        List<Card> originalHand = List.copyOf(engine.state().player(firstDrawer).getHoleCards());

        // 10 * 5 = 50 cards dealt -> only 2 left in deck and 0 in discardPile.
        // Requesting 5 replacements must fail atomically without mutating hand or returning own discards.
        assertThrows(GameActionException.class, () ->
                engine.apply(PlayerAction.draw(firstDrawer, List.of(0, 1, 2, 3, 4))));
        assertEquals(originalHand, engine.state().player(firstDrawer).getHoleCards());
        assertEquals(GameStatus.DRAW, engine.state().getStatus());
    }

    @Test
    void matchmakingAndTournamentCreationRejectSevenToTenPlayersForFiveCardDraw() {
        TableService tables = mock(TableService.class);
        StakeEscrowService escrows = mock(StakeEscrowService.class);
        UUID playerId = UUID.randomUUID();
        when(tables.seatedTableId(playerId)).thenReturn(Optional.empty());
        MatchmakingService matchmaking = new MatchmakingService(tables, escrows, 0, 30_000);

        for (int seats : List.of(7, 8, 9, 10)) {
            assertThrows(InvalidGameActionException.class, () -> matchmaking.enqueue(playerId, new MatchmakingRequest(
                    "FIVE_CARD_DRAW", 10, 20, seats, 1000, true
            )));
        }

        TournamentRepository repo = mock(TournamentRepository.class);
        TournamentBlindScheduleRepository blindRepo = mock(TournamentBlindScheduleRepository.class);
        DefaultTournamentService tournamentService = new DefaultTournamentService(repo, blindRepo);
        Instant now = Instant.now();
        for (int seats : List.of(7, 8, 9, 10)) {
            CreateTournamentRequest req = new CreateTournamentRequest(
                    "5CD Tourney", null, null,
                    TournamentStartMode.SCHEDULED, TournamentTableMode.SINGLE_TABLE, TournamentVisibility.PUBLIC,
                    seats, 2, seats, 1000,
                    now.plusSeconds(60), now.plusSeconds(120), now.plusSeconds(180), null,
                    List.of(new BlindLevelRequest(1, 10, 20, 0, 300, false)),
                    "FIVE_CARD_DRAW"
            );
            assertThrows(IllegalArgumentException.class, () -> tournamentService.create(playerId, req));
        }
    }

    @Test
    void snapshotAndRestorePreservesDrawProgressAndCardConservation() {
        TexasHoldemEngine engine = new TexasHoldemEngine(
                new TableConfig(10, 20, 1000, 6, 5),
                new FiveCardDrawVariant(),
                new SecureRandom()
        );
        for (int i = 0; i < 6; i++) {
            engine.sitPlayer("p" + i, "Player" + i, i, 1000);
        }
        engine.startHand();
        while (engine.state().getStatus() == GameStatus.PRE_FLOP) {
            String actor = EngineHands.currentId(engine);
            var legal = engine.legalActions(actor);
            engine.apply(legal.allows(ActionType.CALL) ? PlayerAction.call(actor) : PlayerAction.check(actor));
        }
        String first = EngineHands.currentId(engine);
        engine.apply(PlayerAction.draw(first, List.of(0, 1, 2)));

        TexasHoldemEngine.Snapshot snapshot = engine.snapshot();
        TexasHoldemEngine restored = TexasHoldemEngine.restore(snapshot);
        assertEquals(GameStatus.DRAW, restored.state().getStatus());
        assertTrue(restored.state().player(first).hasCompletedDraw());
        assertEquals(5, restored.state().player(first).getHoleCards().size());

        // Complete remaining draws after reconnect/restore
        for (int i = 0; i < 5; i++) {
            String next = EngineHands.currentId(restored);
            restored.apply(PlayerAction.draw(next, List.of(0, 1, 2, 3, 4)));
        }
        assertEquals(GameStatus.SECOND_BET, restored.state().getStatus());
    }
}
