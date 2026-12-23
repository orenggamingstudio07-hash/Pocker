package com.poker.game.engine;

import com.poker.bot.BotBrain;
import com.poker.entity.PokerTable;
import com.poker.entity.User;
import com.poker.game.evaluator.HandRank;
import com.poker.game.variants.RazzVariant;
import com.poker.mapper.TableMapper;
import com.poker.tournament.dto.BlindLevelRequest;
import com.poker.tournament.dto.CreateTournamentRequest;
import com.poker.tournament.entity.TournamentStartMode;
import com.poker.tournament.entity.TournamentTableMode;
import com.poker.tournament.entity.TournamentVisibility;
import com.poker.tournament.repository.TournamentBlindScheduleRepository;
import com.poker.tournament.repository.TournamentRepository;
import com.poker.tournament.service.DefaultTournamentService;
import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class RazzStandardComplianceTest {

    @Test
    void thirdStreetCollectsAntesDealsTwoDownOneUpAndSelectsBringInWithSuitTieBreak() {
        TexasHoldemEngine engine = new TexasHoldemEngine(
                new TableConfig(10, 20, 1000, 7, 5, 2),
                new RazzVariant(),
                new SecureRandom()
        );
        UUID idA = UUID.randomUUID();
        UUID idB = UUID.randomUUID();
        UUID idC = UUID.randomUUID();
        engine.sitPlayer(idA.toString(), "Alice", 0, 1000);
        engine.sitPlayer(idB.toString(), "Bob", 1, 1000);
        engine.sitPlayer(idC.toString(), "Carol", 2, 1000);

        // Seat 0 = dealer; deal order = 1 (Bob), 2 (Carol), 0 (Alice)
        // Up-cards (3rd card): Bob = KH, Carol = KS, Alice = AS
        // Both Bob and Carol have King; Spades > Hearts -> Carol posts bring-in (5)!
        engine.startHand(EngineHands.razzDeck(
                List.of(0, 1, 2),
                Map.of(
                        0, List.of("2C", "3D", "AS"),
                        1, List.of("4C", "5D", "KH"),
                        2, List.of("6C", "7D", "KS")
                ),
                List.of()
        ));

        assertEquals(GameStatus.THIRD_STREET, engine.state().getStatus());
        // Antes = 2 each (6 total), Bring-in = 5 by Carol -> pot = 11
        assertEquals(11, engine.state().getPot());
        assertEquals(998, EngineHands.chips(engine, idA.toString()));
        assertEquals(998, EngineHands.chips(engine, idB.toString()));
        assertEquals(993, EngineHands.chips(engine, idC.toString()));

        // Next to act after Carol (seat 2) is Alice (seat 0)
        assertEquals(0, engine.state().getCurrentTurnSeat());

        // Visibility check via TableMapper
        PokerTable table = new PokerTable("Razz", "RAZZ", 10, 20, 7, 1000, new User(idA, "Alice", "a@p.local", "h"));
        var viewForAlice = TableMapper.toSanitizedState(table, engine, idA);
        var aliceViewOfBob = viewForAlice.players().stream().filter(p -> p.playerId().equals(idB)).findFirst().orElseThrow();
        assertEquals(List.of("HIDDEN", "HIDDEN", "KH"), aliceViewOfBob.holeCards());

        var viewForSpectator = TableMapper.toSanitizedState(table, engine, UUID.randomUUID());
        var specViewOfAlice = viewForSpectator.players().stream().filter(p -> p.playerId().equals(idA)).findFirst().orElseThrow();
        assertEquals(List.of("HIDDEN", "HIDDEN", "AS"), specViewOfAlice.holeCards());

        // Alice folds -> folded private and up cards are protected (all HIDDEN to others)
        engine.apply(PlayerAction.fold(idA.toString()));
        var viewForBobAfterFold = TableMapper.toSanitizedState(table, engine, idB);
        var bobViewOfFoldedAlice = viewForBobAfterFold.players().stream().filter(p -> p.playerId().equals(idA)).findFirst().orElseThrow();
        assertEquals(List.of("HIDDEN", "HIDDEN", "HIDDEN"), bobViewOfFoldedAlice.holeCards());
    }

    @Test
    void fourthThroughSeventhStreetExposedOrderFixedLimitSmallAndBigBetsAndRaiseCap() {
        TexasHoldemEngine engine = new TexasHoldemEngine(
                new TableConfig(10, 20, 1000, 6, 5, 2),
                new RazzVariant(),
                new SecureRandom()
        );
        engine.sitPlayer("a", "Alice", 0, 1000);
        engine.sitPlayer("b", "Bob", 1, 1000);

        // 3rd up-cards: a = 9C, b = 3S -> a posts bring-in (5), b acts first!
        // 4th up-cards: b = 4D (exposed: 3S,4D), a = 2H (exposed: 9C,2H) -> b (4-high) < a (9-high) -> b acts first on 4th!
        // 5th up-cards: b = KH (K-4-3), a = AD (9-2-A) -> a (9-high) < b (K-high) -> a acts first on 5th!
        engine.startHand(EngineHands.razzDeck(
                List.of(0, 1),
                Map.of(
                        0, List.of("AS", "5H", "9C"),
                        1, List.of("7D", "8H", "3S")
                ),
                List.of(
                        "4D", "2H", // 4th
                        "KH", "AD", // 5th
                        "QC", "3C", // 6th
                        "JH", "4H"  // 7th (down)
                )
        ));

        // 3rd street: b acts first, can complete to 20 (smallBet)
        assertEquals("b", EngineHands.currentId(engine));
        LegalActions bLegal3 = engine.legalActions("b");
        assertTrue(bLegal3.allows(ActionType.RAISE));
        assertEquals(20, bLegal3.minBetOrRaiseTo());
        assertEquals(20, bLegal3.maxBetOrRaiseTo());
        // Non-fixed-limit amount rejected
        assertThrows(GameActionException.class, () -> engine.apply(PlayerAction.raise("b", 50)));
        engine.apply(PlayerAction.raise("b", 20)); // bet #1 (complete)
        engine.apply(PlayerAction.raise("a", 40)); // bet #2
        engine.apply(PlayerAction.raise("b", 60)); // bet #3
        engine.apply(PlayerAction.raise("a", 80)); // bet #4 (cap!)
        assertFalse(engine.legalActions("b").allows(ActionType.RAISE));
        engine.apply(PlayerAction.call("b"));

        // 4th street: smallBet = 20, b (3S,4D) acts first
        assertEquals(GameStatus.FOURTH_STREET, engine.state().getStatus());
        assertEquals("b", EngineHands.currentId(engine));
        assertEquals(20, engine.legalActions("b").minBetOrRaiseTo());
        engine.apply(PlayerAction.check("b"));
        engine.apply(PlayerAction.check("a"));

        // 5th street: bigBet = 40, a (9C,2H,AD) acts first
        assertEquals(GameStatus.FIFTH_STREET, engine.state().getStatus());
        assertEquals("a", EngineHands.currentId(engine));
        assertEquals(40, engine.legalActions("a").minBetOrRaiseTo());
        engine.apply(PlayerAction.bet("a", 40));
        engine.apply(PlayerAction.call("b"));

        // 6th street: bigBet = 40
        assertEquals(GameStatus.SIXTH_STREET, engine.state().getStatus());
        engine.apply(PlayerAction.check(EngineHands.currentId(engine)));
        engine.apply(PlayerAction.check(EngineHands.currentId(engine)));

        // 7th street: down card (not exposed!)
        assertEquals(GameStatus.SEVENTH_STREET, engine.state().getStatus());
        assertFalse(engine.state().player("a").isCardExposed(6));
        assertFalse(engine.state().player("b").isCardExposed(6));
        engine.apply(PlayerAction.check(EngineHands.currentId(engine)));
        engine.apply(PlayerAction.check(EngineHands.currentId(engine)));

        assertEquals(GameStatus.NEXT_HAND, engine.state().getStatus());
        assertEquals(HandRank.RAZZ_LOW, engine.state().getShowdown().getFirst().evaluation().getRank());
        assertEquals(2000, EngineHands.totalChips(engine));
    }

    @Test
    void sevenPlayerRazzConservesCardsAndChipsAndSupportsSnapshotRecoveryAndBotActions() {
        TexasHoldemEngine engine = new TexasHoldemEngine(
                new TableConfig(10, 20, 1000, 7, 5, 2),
                new RazzVariant(),
                new SecureRandom()
        );
        for (int i = 0; i < 7; i++) {
            engine.sitPlayer("p" + i, "Player" + i, i, 1000);
        }
        engine.startHand();
        assertEquals(GameStatus.THIRD_STREET, engine.state().getStatus());

        Set<String> seen = new HashSet<>();
        for (PlayerState p : engine.state().getPlayers()) {
            assertEquals(3, p.getHoleCards().size());
            assertFalse(p.isCardExposed(0));
            assertFalse(p.isCardExposed(1));
            assertTrue(p.isCardExposed(2));
            p.getHoleCards().forEach(c -> assertTrue(seen.add(c.code())));
        }
        assertEquals(21, seen.size());

        // Snapshot/restore mid-hand
        TexasHoldemEngine restored = TexasHoldemEngine.restore(engine.snapshot());
        BotBrain brain = new BotBrain();
        int guard = 0;
        while (restored.state().isBettingActive() && guard++ < 200) {
            String actorId = EngineHands.currentId(restored);
            PlayerState actor = restored.state().player(actorId);
            LegalActions legal = restored.legalActions(actorId);
            var req = brain.choose(actor, legal, restored.state().getStatus(),
                    restored.state().getCommunityCards(), restored.state().getPot(), restored.state().getVariant());
            ActionType type = ActionType.valueOf(req.action());
            PlayerAction action = switch (type) {
                case FOLD -> PlayerAction.fold(actorId);
                case CHECK -> PlayerAction.check(actorId);
                case CALL -> PlayerAction.call(actorId);
                case BET -> PlayerAction.bet(actorId, req.amount());
                case RAISE -> PlayerAction.raise(actorId, req.amount());
                case ALL_IN -> PlayerAction.allIn(actorId);
                case DISCARD -> throw new IllegalStateException("Unexpected DISCARD in Razz");
            };
            restored.apply(action);
        }
        assertEquals(GameStatus.NEXT_HAND, restored.state().getStatus());
        assertEquals(7000, EngineHands.totalChips(restored));
    }

    @Test
    void razzTournamentsAreExplicitlyDisabled() {
        DefaultTournamentService service = new DefaultTournamentService(
                mock(TournamentRepository.class),
                mock(TournamentBlindScheduleRepository.class)
        );
        Instant now = Instant.now();
        CreateTournamentRequest req = new CreateTournamentRequest(
                "Razz Tourney", null, null,
                TournamentStartMode.SCHEDULED, TournamentTableMode.SINGLE_TABLE, TournamentVisibility.PUBLIC,
                14, 2, 7, 1000,
                now.plusSeconds(60), now.plusSeconds(120), now.plusSeconds(180), null,
                List.of(new BlindLevelRequest(1, 10, 20, 2, 300, false)),
                "RAZZ"
        );
        assertThrows(IllegalArgumentException.class, () -> service.create(UUID.randomUUID(), req));
    }

    @Test
    void razzMidGameJoinAndSitIn_dealsImmediatelyWithoutWaitingForBigBlindOrChargingBlinds() {
        TexasHoldemEngine engine = new TexasHoldemEngine(
                new TableConfig(10, 20, 1000, 7, 5, 2),
                new RazzVariant(),
                new SecureRandom()
        );
        engine.sitPlayer("a", "Alice", 0, 1000);
        engine.sitPlayer("b", "Bob", 1, 1000);
        engine.startHand();

        // Complete Hand 1 by folding
        String first = engine.state().currentPlayer().getPlayerId();
        engine.apply(PlayerAction.fold(first));
        assertEquals(GameStatus.NEXT_HAND, engine.state().getStatus());

        // Mid-game joiner 'c' and sitting-out/sitting-in player 'a'
        engine.sitPlayer("c", "Carol", 2, 1000);
        engine.state().player("a").setSittingOut(true);
        engine.sitIn("a");
        assertFalse(engine.state().player("c").isWaitingForBigBlind());
        assertFalse(engine.state().player("a").isWaitingForBigBlind());

        engine.startHand();
        assertEquals(GameStatus.THIRD_STREET, engine.state().getStatus());
        // All 3 players dealt 3 cards immediately; no blinds charged (only 2 ante each + 5 bring-in = 11)
        assertEquals(3, engine.state().player("a").getHoleCards().size());
        assertEquals(3, engine.state().player("b").getHoleCards().size());
        assertEquals(3, engine.state().player("c").getHoleCards().size());
        assertEquals(11, engine.state().getPot());
    }
}
