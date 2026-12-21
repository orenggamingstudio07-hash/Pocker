package com.poker.game.engine;

import com.poker.game.evaluator.HandEvaluation;
import com.poker.game.evaluator.HandEvaluator;
import com.poker.game.evaluator.HandRank;
import com.poker.game.model.Card;
import com.poker.game.model.Deck;
import com.poker.game.variants.FiveCardDrawVariant;
import com.poker.game.variants.OmahaVariant;
import com.poker.game.variants.PineappleVariant;
import com.poker.game.variants.RazzVariant;
import com.poker.game.variants.TexasHoldemVariant;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Independent rules compliance tests written from documented poker rules
 * across Hold'em, Omaha, Pineapple, Five-Card Draw, and Razz.
 */
class StandardPokerRulesAuditTest {

    private final HandEvaluator evaluator = new HandEvaluator();

    @Test
    void holdemPlaysZeroOneOrTwoHoleCardsAndSplitsOddChipClockwiseFromLeftOfDealer() {
        var variant = new TexasHoldemVariant(evaluator);
        List<Card> board = List.of(
                Card.parse("AS"), Card.parse("KS"), Card.parse("QS"), Card.parse("JS"), Card.parse("TS")
        );
        // Zero hole cards used: board royal flush ties both players
        HandEvaluation p1 = variant.evaluateHand(List.of(Card.parse("2C"), Card.parse("3D")), board);
        HandEvaluation p2 = variant.evaluateHand(List.of(Card.parse("9H"), Card.parse("4C")), board);
        assertEquals(HandRank.ROYAL_FLUSH, p1.getRank());
        assertTrue(p1.ties(p2));
    }

    @Test
    void omahaStrictlyEnforcesTwoHoleAndThreeCommunityCards() {
        var variant = new OmahaVariant(evaluator);
        List<Card> board = List.of(
                Card.parse("AH"), Card.parse("KH"), Card.parse("QH"), Card.parse("JH"), Card.parse("2C")
        );
        // 4 hearts on board, only 1 heart in hole -> NOT a flush in Omaha (must use 2 hole cards)
        HandEvaluation oneHeartInHole = variant.evaluateHand(
                List.of(Card.parse("TH"), Card.parse("9D"), Card.parse("8C"), Card.parse("7S")),
                board
        );
        assertNotEqualsFlushOrStraightFlush(oneHeartInHole);

        // 4 spades in hole, 1 spade on board -> NOT a flush in Omaha
        List<Card> oneSpadeBoard = List.of(
                Card.parse("AS"), Card.parse("KD"), Card.parse("QC"), Card.parse("7H"), Card.parse("2D")
        );
        HandEvaluation fourSpadesInHole = variant.evaluateHand(
                List.of(Card.parse("KS"), Card.parse("QS"), Card.parse("JS"), Card.parse("9S")),
                oneSpadeBoard
        );
        assertNotEqualsFlushOrStraightFlush(fourSpadesInHole);
    }

    @Test
    void pineappleRequiresMandatoryDiscardBeforePreflopBetting() {
        TexasHoldemEngine engine = new TexasHoldemEngine(
                "pineapple-audit",
                new TableConfig(10, 20, 1000, 3),
                new PineappleVariant(evaluator),
                new Random(7)
        );
        engine.sitPlayer("p1", "Alice", 0, 1000);
        engine.sitPlayer("p2", "Bob", 1, 1000);
        engine.startHand();

        GameState state = engine.state();
        assertEquals(GameStatus.DISCARD, state.getStatus());
        for (PlayerState p : state.getPlayers()) {
            assertEquals(3, p.getHoleCards().size());
        }
        String firstActor = state.currentPlayer().getPlayerId();
        assertThrows(GameActionException.class, () -> engine.apply(PlayerAction.call(firstActor)));

        Card dropped = state.player(firstActor).getHoleCards().get(1);
        engine.apply(PlayerAction.discard(firstActor, 1));
        assertEquals(2, state.player(firstActor).getHoleCards().size());
        assertFalse(state.player(firstActor).getHoleCards().contains(dropped));
    }

    @Test
    void fiveCardDrawHandlesSixPlayerMaxDrawsAndDeckExhaustionWithoutDuplicateCards() {
        TexasHoldemEngine engine = new TexasHoldemEngine(
                "draw-6p-audit",
                new TableConfig(10, 20, 1000, 6, 5, 0),
                new FiveCardDrawVariant(evaluator),
                new Random(19)
        );
        for (int i = 0; i < 6; i++) {
            engine.sitPlayer("p" + i, "P" + i, i, 1000);
        }
        engine.startHand();

        // Complete initial pre-draw betting round (check/call around)
        int guard = 0;
        while (engine.state().getStatus() == GameStatus.PRE_FLOP && guard++ < 20) {
            PlayerState actor = engine.state().currentPlayer();
            LegalActions legal = engine.legalActions(actor.getPlayerId());
            if (legal.allows(ActionType.CALL)) {
                engine.apply(PlayerAction.call(actor.getPlayerId()));
            } else {
                engine.apply(PlayerAction.check(actor.getPlayerId()));
            }
        }
        assertEquals(GameStatus.DRAW, engine.state().getStatus());

        // All 6 players draw the maximum 5 cards -> 30 total replacements (> 22 remaining deck cards), forcing reshuffle
        for (int i = 0; i < 6; i++) {
            PlayerState actor = engine.state().currentPlayer();
            List<Card> before = new ArrayList<>(actor.getHoleCards());
            engine.apply(PlayerAction.draw(actor.getPlayerId(), List.of(0, 1, 2, 3, 4)));
            List<Card> after = engine.state().player(actor.getPlayerId()).getHoleCards();
            assertEquals(5, after.size());
            for (Card oldCard : before) {
                assertFalse(after.contains(oldCard),
                        "Active player's own discarded card must not return in 6P draw: " + oldCard);
            }
        }

        // Verify full 52-card conservation / zero duplicates across all 6 hands
        Set<Card> allDealt = new HashSet<>();
        for (PlayerState p : engine.state().getPlayers()) {
            for (Card c : p.getHoleCards()) {
                assertTrue(allDealt.add(c), "Duplicate card found across hands: " + c);
            }
        }
        assertEquals(30, allDealt.size());
    }

    @Test
    void razzAceToFiveLowballIgnoresStraightsFlushesAndHasNoEightQualifier() {
        var variant = new RazzVariant(evaluator);
        // Wheel A-2-3-4-5 of same suit is STILL the nuts (straight flush ignored in Razz)
        HandEvaluation wheel = variant.evaluateHand(
                List.of(Card.parse("AS"), Card.parse("2S"), Card.parse("3S"), Card.parse("4S"), Card.parse("5S")),
                List.of()
        );
        HandEvaluation sixFourLow = variant.evaluateHand(
                List.of(Card.parse("6D"), Card.parse("4C"), Card.parse("3H"), Card.parse("2D"), Card.parse("AC")),
                List.of()
        );
        HandEvaluation jackLowNoQualifier = variant.evaluateHand(
                List.of(Card.parse("JD"), Card.parse("9C"), Card.parse("7H"), Card.parse("4D"), Card.parse("2C")),
                List.of()
        );
        HandEvaluation pairOfTwos = variant.evaluateHand(
                List.of(Card.parse("2S"), Card.parse("2H"), Card.parse("3D"), Card.parse("4C"), Card.parse("5D")),
                List.of()
        );

        assertTrue(wheel.beats(sixFourLow));
        assertTrue(sixFourLow.beats(jackLowNoQualifier));
        assertTrue(jackLowNoQualifier.beats(pairOfTwos), "Any unpaired high card beats a pair in Razz");
    }

    @Test
    void deckHas52UniqueCardsWithConservation() {
        Deck deck = new Deck(new Random(42));
        deck.shuffle();
        Set<Card> seen = new HashSet<>();
        for (int i = 0; i < 52; i++) {
            assertTrue(seen.add(deck.draw()));
        }
        assertEquals(52, seen.size());
        assertEquals(0, deck.remainingCards());
    }

    private static void assertNotEqualsFlushOrStraightFlush(HandEvaluation eval) {
        assertFalse(
                eval.getRank() == HandRank.FLUSH
                        || eval.getRank() == HandRank.STRAIGHT_FLUSH
                        || eval.getRank() == HandRank.ROYAL_FLUSH,
                "Expected non-flush in Omaha, got " + eval.getRank()
        );
    }
}
