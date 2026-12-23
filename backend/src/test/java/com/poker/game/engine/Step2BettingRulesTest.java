package com.poker.game.engine;

import com.poker.game.model.Card;
import com.poker.game.model.Deck;
import com.poker.game.model.Rank;
import com.poker.game.model.Suit;
import com.poker.game.variants.RazzVariant;
import com.poker.game.variants.TexasHoldemVariant;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Step2BettingRulesTest {

    @Test
    void deadButton_fourHanded_bigBlindBusts_deadSmallBlindAndNoSkippedBB() {
        TableConfig cfg = new TableConfig(10, 20, 1000, 6);
        TexasHoldemEngine engine = new TexasHoldemEngine("db-4p", cfg, new TexasHoldemVariant());
        engine.sitPlayer("p0", "P0", 0, 1000);
        engine.sitPlayer("p1", "P1", 1, 1000);
        engine.sitPlayer("p2", "P2", 2, 1000);
        engine.sitPlayer("p3", "P3", 3, 1000);

        // Hand 1: 0=BTN, 1=SB, 2=BB
        engine.startHand();
        assertEquals(0, engine.state().getDealerSeat());
        assertEquals(1, engine.state().getSmallBlindSeat());
        assertEquals(2, engine.state().getBigBlindSeat());
        foldAllToEnd(engine);

        // Seat 2 (BB) busts/leaves
        engine.leaveSeat("p2");

        // Hand 2: BB advances to Seat 3, Dead SB (-1), BTN = Seat 1
        engine.startHand();
        assertEquals(3, engine.state().getBigBlindSeat());
        assertEquals(-1, engine.state().getSmallBlindSeat());
        assertEquals(1, engine.state().getDealerSeat());
        foldAllToEnd(engine);

        // Hand 3: BB advances to Seat 0, SB = Seat 3, BTN = Seat 1
        engine.startHand();
        assertEquals(0, engine.state().getBigBlindSeat());
        assertEquals(3, engine.state().getSmallBlindSeat());
        assertEquals(1, engine.state().getDealerSeat());
        foldAllToEnd(engine);

        // Hand 4: BB advances to Seat 1, SB = Seat 0, BTN = Seat 3
        engine.startHand();
        assertEquals(1, engine.state().getBigBlindSeat());
        assertEquals(0, engine.state().getSmallBlindSeat());
        assertEquals(3, engine.state().getDealerSeat());
    }

    @Test
    void deadButton_threeHandedToHeadsUp_sbLeaves_prevBBBecomesBtnSb() {
        TableConfig cfg = new TableConfig(10, 20, 1000, 6);
        TexasHoldemEngine engine = new TexasHoldemEngine("db-3to2-sb", cfg, new TexasHoldemVariant());
        engine.sitPlayer("p0", "P0", 0, 1000);
        engine.sitPlayer("p1", "P1", 1, 1000);
        engine.sitPlayer("p2", "P2", 2, 1000);

        engine.startHand();
        assertEquals(0, engine.state().getDealerSeat());
        assertEquals(1, engine.state().getSmallBlindSeat());
        assertEquals(2, engine.state().getBigBlindSeat());
        foldAllToEnd(engine);

        // Seat 1 (SB) leaves -> heads-up between Seat 0 and Seat 2
        engine.leaveSeat("p1");

        // Hand 2: BB advances from 2 -> 0; Seat 2 becomes BTN/SB (never pays BB twice in a row)
        engine.startHand();
        assertEquals(0, engine.state().getBigBlindSeat());
        assertEquals(2, engine.state().getSmallBlindSeat());
        assertEquals(2, engine.state().getDealerSeat());
    }

    @Test
    void deadButton_threeHandedToHeadsUp_bbLeaves_nextSeatGetsBB() {
        TableConfig cfg = new TableConfig(10, 20, 1000, 6);
        TexasHoldemEngine engine = new TexasHoldemEngine("db-3to2-bb", cfg, new TexasHoldemVariant());
        engine.sitPlayer("p0", "P0", 0, 1000);
        engine.sitPlayer("p1", "P1", 1, 1000);
        engine.sitPlayer("p2", "P2", 2, 1000);

        engine.startHand();
        assertEquals(2, engine.state().getBigBlindSeat());
        foldAllToEnd(engine);

        // Seat 2 (BB) leaves -> heads-up between Seat 0 and Seat 1
        engine.leaveSeat("p2");

        // Hand 2: BB advances from 2 -> 0; Seat 1 becomes BTN/SB
        engine.startHand();
        assertEquals(0, engine.state().getBigBlindSeat());
        assertEquals(1, engine.state().getSmallBlindSeat());
        assertEquals(1, engine.state().getDealerSeat());
    }

    @Test
    void deadButton_playerJoinsBetweenButtonAndBB_paysBBInRotation() {
        TableConfig cfg = new TableConfig(10, 20, 1000, 6);
        TexasHoldemEngine engine = new TexasHoldemEngine("db-join", cfg, new TexasHoldemVariant());
        engine.sitPlayer("p0", "P0", 0, 1000);
        engine.sitPlayer("p1", "P1", 1, 1000);
        engine.sitPlayer("p2", "P2", 2, 1000);

        engine.startHand();
        assertEquals(2, engine.state().getBigBlindSeat());
        foldAllToEnd(engine);

        // New player joins at Seat 3 (between Seat 2 and Seat 0)
        engine.sitPlayer("p3", "P3", 3, 1000);

        // Hand 2: BB advances from 2 -> 3 (new player), SB = 2, BTN = 1
        engine.startHand();
        assertEquals(3, engine.state().getBigBlindSeat());
        assertEquals(2, engine.state().getSmallBlindSeat());
        assertEquals(1, engine.state().getDealerSeat());
        foldAllToEnd(engine);

        // Hand 3: BB advances from 3 -> 0, SB = 3, BTN = 2
        engine.startHand();
        assertEquals(0, engine.state().getBigBlindSeat());
        assertEquals(3, engine.state().getSmallBlindSeat());
        assertEquals(2, engine.state().getDealerSeat());
    }

    @Test
    void cumulativeShortAllIns_aRaises100_bAllIn150_cAllIn190_reopensForA() {
        TableConfig cfg = new TableConfig(10, 20, 1000, 6);
        TexasHoldemEngine engine = new TexasHoldemEngine("short-allin-cum", cfg, new TexasHoldemVariant());
        // Seats: 0=A (BTN, 1000), 1=B (SB, 150), 2=C (BB, 190)
        engine.sitPlayer("a", "A", 0, 1000);
        engine.sitPlayer("b", "B", 1, 150);
        engine.sitPlayer("c", "C", 2, 190);
        engine.startHand();

        // Preflop: Seat 0 (A) acts first -> raises to 100 (minRaise = 80)
        assertEquals(0, engine.state().getCurrentTurnSeat());
        engine.apply(PlayerAction.raise("a", 100));

        // Seat 1 (B) goes all-in for 150 (short by 30)
        assertEquals(1, engine.state().getCurrentTurnSeat());
        engine.apply(PlayerAction.allIn("b"));

        // Seat 2 (C) hasn't acted yet -> C CAN raise, or goes all-in for 190 (short by 40)
        assertEquals(2, engine.state().getCurrentTurnSeat());
        assertTrue(engine.legalActions("c").allows(ActionType.ALL_IN));
        engine.apply(PlayerAction.allIn("c"));

        // Now it's Seat 0 (A)'s turn: cumulative increase 190 - 100 = 90 >= 80 -> A MAY raise, minTo = 270!
        assertEquals(0, engine.state().getCurrentTurnSeat());
        LegalActions aLegal = engine.legalActions("a");
        assertTrue(aLegal.allows(ActionType.CALL));
        assertTrue(aLegal.allows(ActionType.FOLD));
        assertTrue(aLegal.allows(ActionType.RAISE));
        assertEquals(270, aLegal.minBetOrRaiseTo());
    }

    @Test
    void cumulativeShortAllIns_trackedPerPlayer_callerAt150StaysClosedAt190WhileAReopens() {
        TableConfig cfg = new TableConfig(10, 20, 1000, 6);
        TexasHoldemEngine engine = new TexasHoldemEngine("short-allin-per-player", cfg, new TexasHoldemVariant());
        // Seats: 0=D (BTN, 1000), 1=SB (1000), 2=BB (1000), 3=A (UTG, 1000), 4=B (150), 5=C (190)
        engine.sitPlayer("d", "D", 0, 1000);
        engine.sitPlayer("sb", "SB", 1, 1000);
        engine.sitPlayer("bb", "BB", 2, 1000);
        engine.sitPlayer("a", "A", 3, 1000);
        engine.sitPlayer("b", "B", 4, 150);
        engine.sitPlayer("c", "C", 5, 190);
        engine.startHand();

        // Seat 3 (A) raises to 100
        engine.apply(PlayerAction.raise("a", 100));
        // Seat 4 (B) goes all-in to 150
        engine.apply(PlayerAction.allIn("b"));
        // Seat 5 (C) calls 150? No, let Seat 5 (C) fold, wait: we want D to call 150 BEFORE C goes all-in 190!
        // Order after Seat 4 (B) is Seat 5 (C), Seat 0 (D), Seat 1 (SB), Seat 2 (BB), Seat 3 (A).
        // Let's instead seat C at Seat 1 (after D at 0), and check D vs A:
        TexasHoldemEngine engine2 = new TexasHoldemEngine("short-allin-per-player-2", cfg, new TexasHoldemVariant());
        // 0=BTN(A, 1000), 1=SB(B, 150), 2=BB(D, 1000), 3=UTG(C, 190)
        engine2.sitPlayer("a", "A", 0, 1000);
        engine2.sitPlayer("b", "B", 1, 150);
        engine2.sitPlayer("d", "D", 2, 1000);
        engine2.sitPlayer("c", "C", 3, 190);
        engine2.startHand();

        // Seat 3 (C) calls 20, Seat 0 (A) raises to 100 (minRaise = 80)
        engine2.apply(PlayerAction.call("c"));
        engine2.apply(PlayerAction.raise("a", 100));
        // Seat 1 (B) goes all-in to 150 (short)
        engine2.apply(PlayerAction.allIn("b"));
        // Seat 2 (D) calls 150 (D's lastActionBet = 150)
        engine2.apply(PlayerAction.call("d"));
        // Seat 3 (C) goes all-in to 190 (cumulative for A: 190-100=90 >= 80; for D: 190-150=40 < 80)
        engine2.apply(PlayerAction.allIn("c"));

        // Seat 0 (A) gets to RAISE (to >= 270)
        assertEquals(0, engine2.state().getCurrentTurnSeat());
        LegalActions aLegal = engine2.legalActions("a");
        assertTrue(aLegal.allows(ActionType.RAISE));
        assertEquals(270, aLegal.minBetOrRaiseTo());

        // If A calls 190, then Seat 2 (D) faces 190 - 150 = 40 < 80 -> D may ONLY CALL or FOLD!
        engine2.apply(PlayerAction.call("a"));
        assertEquals(2, engine2.state().getCurrentTurnSeat());
        LegalActions dLegal = engine2.legalActions("d");
        assertTrue(dLegal.allows(ActionType.CALL));
        assertTrue(dLegal.allows(ActionType.FOLD));
        assertFalse(dLegal.allows(ActionType.RAISE));
    }

    @Test
    void razz_allInOfAtLeastHalfBetReopensRaising_lessThanHalfDoesNot() {
        TableConfig cfg = new TableConfig(10, 20, 1000, 7); // smallBet=20, bringIn=10, ante=4
        // Case 1: all-in of exactly half a bet (+10 on top of 20 = 30) reopens raising
        TexasHoldemEngine reopenEngine = new TexasHoldemEngine("razz-reopen", cfg, new RazzVariant());
        reopenEngine.sitPlayer("p0", "P0", 0, 1000);
        reopenEngine.sitPlayer("p1", "P1", 1, 32); // 2 ante (SB/5) + 30 remaining -> all-in to 30
        Deck deck1 = fixedRazzDeck(Rank.TWO, Suit.SPADES, Rank.KING, Suit.HEARTS);
        reopenEngine.startHand(deck1);

        // P1 has K hearts (highest up-card) -> bring-in already posted; P0 completes to small bet (20)
        reopenEngine.apply(PlayerAction.raise("p0", 20));
        // P1 goes all-in to 30 (+10 = half of 20)
        reopenEngine.apply(PlayerAction.allIn("p1"));

        // P0's raising is REOPENED -> P0 can RAISE to 50 (30 + 20)
        LegalActions p0Legal = reopenEngine.legalActions("p0");
        assertTrue(p0Legal.allows(ActionType.CALL));
        assertTrue(p0Legal.allows(ActionType.RAISE));
        assertEquals(50, p0Legal.minBetOrRaiseTo());

        // Case 2: all-in of less than half a bet (+9 on top of 20 = 29) does NOT reopen raising
        TexasHoldemEngine closedEngine = new TexasHoldemEngine("razz-closed", cfg, new RazzVariant());
        closedEngine.sitPlayer("p0", "P0", 0, 1000);
        closedEngine.sitPlayer("p1", "P1", 1, 31); // 2 ante (SB/5) + 29 remaining -> all-in to 29
        Deck deck2 = fixedRazzDeck(Rank.TWO, Suit.SPADES, Rank.KING, Suit.HEARTS);
        closedEngine.startHand(deck2);

        closedEngine.apply(PlayerAction.raise("p0", 20));
        closedEngine.apply(PlayerAction.allIn("p1")); // all-in to 29 (+9 < 10)

        LegalActions p0Closed = closedEngine.legalActions("p0");
        assertTrue(p0Closed.allows(ActionType.CALL));
        assertTrue(p0Closed.allows(ActionType.FOLD));
        assertFalse(p0Closed.allows(ActionType.RAISE));
    }

    @Test
    void partB1_lastActionBetResetsEachStreetAndHand_andSurvivesRollback() {
        TableConfig cfg = new TableConfig(10, 20, 1000, 6);
        TexasHoldemEngine engine = new TexasHoldemEngine("last-action-bet", cfg, new TexasHoldemVariant());
        engine.sitPlayer("p0", "P0", 0, 1000);
        engine.sitPlayer("p1", "P1", 1, 1000);
        engine.startHand();

        // Preflop: P0 raises to 60 -> lastActionBet == 60
        engine.apply(PlayerAction.raise("p0", 60));
        assertEquals(60, engine.state().player("p0").getLastActionBet());
        engine.apply(PlayerAction.call("p1"));

        // Flop: lastActionBet must reset to 0 for both players
        assertEquals(BettingRound.FLOP, engine.state().getBettingRound());
        assertEquals(0, engine.state().player("p0").getLastActionBet());
        assertEquals(0, engine.state().player("p1").getLastActionBet());

        // Flop: P1 bets 40 -> snapshot -> P0 raises to 100 -> rollback to snapshot
        engine.apply(PlayerAction.bet("p1", 40));
        assertEquals(40, engine.state().player("p1").getLastActionBet());
        TexasHoldemEngine.Snapshot snap = engine.snapshot();
        engine.apply(PlayerAction.raise("p0", 100));
        assertEquals(100, engine.state().player("p0").getLastActionBet());
        TexasHoldemEngine restored = TexasHoldemEngine.restore(snap);
        assertEquals(40, restored.state().player("p1").getLastActionBet());
        assertEquals(0, restored.state().player("p0").getLastActionBet());

        // Fold to end hand and start next hand -> lastActionBet resets to 0
        restored.apply(PlayerAction.fold("p0"));
        assertEquals(GameStatus.NEXT_HAND, restored.state().getStatus());
        restored.startHand();
        assertEquals(0, restored.state().player("p0").getLastActionBet());
        assertEquals(0, restored.state().player("p1").getLastActionBet());
    }

    @Test
    void partB3_newPlayerJoinedBetweenButtonAndBB_waitsUntilBBReachesSeat() {
        TableConfig cfg = new TableConfig(10, 20, 1000, 6);
        TexasHoldemEngine engine = new TexasHoldemEngine("new-player-wait-bb", cfg, new TexasHoldemVariant());
        engine.sitPlayer("p0", "P0", 0, 1000);
        engine.sitPlayer("p2", "P2", 2, 1000);
        engine.sitPlayer("p3", "P3", 3, 1000);

        // Hand 1: 0=BTN, 2=SB, 3=BB (lastBB = 3)
        engine.startHand();
        assertEquals(3, engine.state().getBigBlindSeat());
        foldAllToEnd(engine);

        // New player joins at Seat 1 (between BTN 0 and SB 2)
        engine.sitPlayer("p1", "P1", 1, 1000);
        assertTrue(engine.state().player("p1").isWaitingForBigBlind());

        // Hand 2: BB advances from 3 -> 0; Seat 1 is NOT BB yet, so Seat 1 waits (no hole cards dealt)
        engine.startHand();
        assertEquals(0, engine.state().getBigBlindSeat());
        assertEquals(0, engine.state().player("p1").getHoleCards().size());
        assertTrue(engine.state().player("p1").isWaitingForBigBlind());
        foldAllToEnd(engine);

        // Hand 3: BB advances from 0 -> 1; Seat 1 IS BB now, posts BB and is dealt in
        engine.startHand();
        assertEquals(1, engine.state().getBigBlindSeat());
        assertEquals(2, engine.state().player("p1").getHoleCards().size());
        assertFalse(engine.state().player("p1").isWaitingForBigBlind());
    }

    @Test
    void partB4_deadButton_previousSmallBlindBusts() {
        TableConfig cfg = new TableConfig(10, 20, 1000, 6);
        TexasHoldemEngine engine = new TexasHoldemEngine("db-sb-busts", cfg, new TexasHoldemVariant());
        engine.sitPlayer("p0", "P0", 0, 1000);
        engine.sitPlayer("p1", "P1", 1, 1000);
        engine.sitPlayer("p2", "P2", 2, 1000);
        engine.sitPlayer("p3", "P3", 3, 1000);

        // Hand 1: 0=BTN, 1=SB, 2=BB
        engine.startHand();
        assertEquals(0, engine.state().getDealerSeat());
        assertEquals(1, engine.state().getSmallBlindSeat());
        assertEquals(2, engine.state().getBigBlindSeat());
        foldAllToEnd(engine);

        // Seat 1 (previous SB) busts/leaves
        engine.leaveSeat("p1");

        // Hand 2: BB advances to Seat 3, SB = Seat 2 (prev BB), BTN stays dead on Seat 0
        engine.startHand();
        assertEquals(3, engine.state().getBigBlindSeat());
        assertEquals(2, engine.state().getSmallBlindSeat());
        assertEquals(0, engine.state().getDealerSeat());
        foldAllToEnd(engine);

        // Hand 3: BB advances to Seat 0, SB = Seat 3, BTN = Seat 2
        engine.startHand();
        assertEquals(0, engine.state().getBigBlindSeat());
        assertEquals(3, engine.state().getSmallBlindSeat());
        assertEquals(2, engine.state().getDealerSeat());
    }

    private static void foldAllToEnd(TexasHoldemEngine engine) {
        int guard = 0;
        while (engine.state().getStatus() != GameStatus.NEXT_HAND && guard++ < 20) {
            PlayerState current = engine.state().currentPlayer();
            if (current == null) {
                break;
            }
            engine.apply(PlayerAction.fold(current.getPlayerId()));
        }
        assertEquals(GameStatus.NEXT_HAND, engine.state().getStatus());
    }

    @Test
    void waitingForBigBlindPlayerWithNoCardsNeverReceivesTurnAndBoardRunsOutWhenContendersAllIn() {
        TableConfig cfg = new TableConfig(10, 20, 1000, 6);
        TexasHoldemEngine engine = new TexasHoldemEngine("wait-bb-no-turn", cfg, new TexasHoldemVariant());
        engine.sitPlayer("p0", "P0", 0, 1000);
        engine.sitPlayer("p2", "P2", 2, 1000);
        engine.sitPlayer("p3", "P3", 3, 1000);
        engine.startHand();
        foldAllToEnd(engine);

        // New player joins at seat 1 -> waitingForBigBlind = true for Hand 2
        engine.sitPlayer("p1", "P1", 1, 1000);
        engine.startHand();
        assertEquals(0, engine.state().player("p1").getHoleCards().size());
        assertTrue(engine.legalActions("p1").actions().isEmpty());
        assertThrows(GameActionException.class, () -> engine.apply(PlayerAction.fold("p1")));

        // Verify turn rotation skips p1 and all-ins between p0, p2, p3 run out board cleanly
        int guard = 0;
        while (engine.state().getStatus() != GameStatus.NEXT_HAND && guard++ < 20) {
            PlayerState actor = engine.state().currentPlayer();
            assertNotNull(actor);
            assertNotEquals("p1", actor.getPlayerId());
            if (engine.legalActions(actor.getPlayerId()).allows(ActionType.ALL_IN)) {
                engine.apply(PlayerAction.allIn(actor.getPlayerId()));
            } else if (engine.legalActions(actor.getPlayerId()).allows(ActionType.CALL)) {
                engine.apply(PlayerAction.call(actor.getPlayerId()));
            } else {
                engine.apply(PlayerAction.check(actor.getPlayerId()));
            }
        }
        assertEquals(GameStatus.NEXT_HAND, engine.state().getStatus());
        assertEquals(5, engine.state().getCommunityCards().size());
        assertEquals(1000, engine.state().player("p1").getChipStack());
    }

    private static Deck fixedRazzDeck(Rank p0Up, Suit p0Suit, Rank p1Up, Suit p1Suit) {
        List<Card> cards = new java.util.ArrayList<>();
        // 2 down cards each (4 cards)
        cards.add(new Card(Rank.THREE, Suit.CLUBS));
        cards.add(new Card(Rank.FOUR, Suit.CLUBS));
        cards.add(new Card(Rank.FIVE, Suit.DIAMONDS));
        cards.add(new Card(Rank.SIX, Suit.DIAMONDS));
        // 1 up card each (seat 1 dealt first, then seat 0)
        cards.add(new Card(p1Up, p1Suit));
        cards.add(new Card(p0Up, p0Suit));
        // Fill remaining deck with unused cards
        for (Suit s : Suit.values()) {
            for (Rank r : Rank.values()) {
                Card c = new Card(r, s);
                if (!cards.contains(c)) {
                    cards.add(c);
                }
            }
        }
        return Deck.ofCards(cards);
    }
}
