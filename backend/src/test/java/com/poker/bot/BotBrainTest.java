package com.poker.bot;

import com.poker.game.engine.ActionType;
import com.poker.game.engine.GameStatus;
import com.poker.game.engine.LegalActions;
import com.poker.game.engine.PlayerState;
import com.poker.game.engine.PlayerStateFixtures;
import com.poker.game.model.Card;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BotBrainTest {

    private final BotBrain brain = new BotBrain();

    @Test
    void preflopPrefersPremiumPairs() {
        double aa = brain.preflopStrength(List.of(Card.parse("AS"), Card.parse("AH")));
        double sevenDeuce = brain.preflopStrength(List.of(Card.parse("7C"), Card.parse("2D")));
        assertTrue(aa > 0.7);
        assertTrue(aa > sevenDeuce + 0.25);
    }

    @Test
    void foldsTrashFacingLargeBet() {
        PlayerState self = PlayerStateFixtures.withHoles("bot-1", "bot_ace", 0, 1000, "7C", "2D");
        LegalActions legal = new LegalActions(
                EnumSet.of(ActionType.FOLD, ActionType.CALL, ActionType.RAISE),
                200,
                400,
                980
        );
        var action = brain.choose(self, legal, GameStatus.PRE_FLOP, List.of(), 40);
        assertEquals("FOLD", action.action());
    }

    @Test
    void betsOrChecksWithStrongMadeHand() {
        PlayerState self = PlayerStateFixtures.withHoles("bot-1", "bot_ace", 0, 1000, "AS", "AH");
        LegalActions legal = new LegalActions(
                EnumSet.of(ActionType.CHECK, ActionType.BET, ActionType.ALL_IN),
                0,
                20,
                980
        );
        var action = brain.choose(
                self,
                legal,
                GameStatus.FLOP,
                List.of(Card.parse("AD"), Card.parse("KH"), Card.parse("2C")),
                60
        );
        assertNotEquals("FOLD", action.action());
    }

    @Test
    void pineappleDiscardsWeakestSingleton() {
        PlayerState self = PlayerStateFixtures.withHoles("bot-1", "bot_ace", 0, 1000, "AS", "KH", "2C");
        LegalActions legal = new LegalActions(EnumSet.of(ActionType.DISCARD), 0, 0, 2);
        var action = brain.choose(self, legal, GameStatus.DISCARD, List.of(), 0);
        assertEquals("DISCARD", action.action());
        assertEquals(2, action.amount());
    }

    @Test
    void drawKeepsPairs() {
        List<Integer> discard = BotBrain.drawDiscardIndices(
                List.of(Card.parse("AS"), Card.parse("AH"), Card.parse("7C"), Card.parse("3D"), Card.parse("2H")),
                3
        );
        assertTrue(discard.stream().noneMatch(i -> i == 0 || i == 1));
        assertTrue(discard.size() <= 3);
    }

    @Test
    void sizesBetsByPotInsteadOfOverbettingStack() {
        PlayerState self = PlayerStateFixtures.withHoles("bot-1", "bot_ace", 0, 1000, "AS", "AH");
        LegalActions legal = new LegalActions(
                EnumSet.of(ActionType.CHECK, ActionType.BET, ActionType.ALL_IN),
                0,
                20,
                980
        );
        var action = brain.choose(
                self,
                legal,
                GameStatus.FLOP,
                List.of(Card.parse("AD"), Card.parse("KH"), Card.parse("2C")),
                100,
                "TEXAS_HOLDEM"
        );
        if ("BET".equals(action.action())) {
            assertTrue(action.amount() >= 20 && action.amount() <= 120,
                    "Expected pot-sized bet (20..120), got " + action.amount());
        }
    }

    @Test
    void evaluatesRazzLowballProperly() {
        double wheel = brain.razzStrength(List.of(
                Card.parse("AS"), Card.parse("2H"), Card.parse("3D"), Card.parse("4C"), Card.parse("5S")
        ));
        double eightLow = brain.razzStrength(List.of(
                Card.parse("8S"), Card.parse("6H"), Card.parse("4D"), Card.parse("3C"), Card.parse("2S")
        ));
        double paired = brain.razzStrength(List.of(
                Card.parse("2S"), Card.parse("2H"), Card.parse("4D"), Card.parse("6C"), Card.parse("7S")
        ));
        assertTrue(wheel > 0.9);
        assertTrue(wheel > eightLow);
        assertTrue(eightLow > paired + 0.4);
    }

    @Test
    void recognizesFlushDrawsOnFlop() {
        double flushDraw = brain.handStrength(
                List.of(Card.parse("AS"), Card.parse("9S")),
                List.of(Card.parse("KS"), Card.parse("7S"), Card.parse("2D")),
                GameStatus.FLOP
        );
        double air = brain.handStrength(
                List.of(Card.parse("AC"), Card.parse("9D")),
                List.of(Card.parse("KS"), Card.parse("7H"), Card.parse("2C")),
                GameStatus.FLOP
        );
        assertTrue(flushDraw > air + 0.12);
    }

    @Test
    void goesAllInInsteadOfFoldingStrongHandWhenCallUnavailable() {
        PlayerState self = PlayerStateFixtures.withHoles("bot-1", "bot_ace", 0, 500, "AS", "AH");
        LegalActions legal = new LegalActions(
                EnumSet.of(ActionType.FOLD, ActionType.ALL_IN),
                500,
                500,
                500
        );
        var action = brain.choose(
                self,
                legal,
                GameStatus.FLOP,
                List.of(Card.parse("AD"), Card.parse("KH"), Card.parse("2C")),
                500,
                "TEXAS_HOLDEM",
                true
        );
        assertEquals("ALL_IN", action.action());
    }

    @Test
    void evaluatesFiveCardDrawMadeHandsAndTopPairAboveBoardPair() {
        double flush = brain.handStrength(
                List.of(Card.parse("AS"), Card.parse("QS"), Card.parse("9S"), Card.parse("5S"), Card.parse("2S")),
                List.of(),
                GameStatus.SECOND_BET
        );
        assertTrue(flush >= 0.85, "Expected 5-Card Draw flush >= 0.85, got " + flush);

        double topPair = brain.handStrength(
                List.of(Card.parse("AS"), Card.parse("KH")),
                List.of(Card.parse("KD"), Card.parse("7C"), Card.parse("2S")),
                GameStatus.FLOP
        );
        double boardPairOnly = brain.handStrength(
                List.of(Card.parse("6C"), Card.parse("4D")),
                List.of(Card.parse("KD"), Card.parse("KC"), Card.parse("2S")),
                GameStatus.FLOP
        );
        assertTrue(topPair > boardPairOnly + 0.12);
    }
}
