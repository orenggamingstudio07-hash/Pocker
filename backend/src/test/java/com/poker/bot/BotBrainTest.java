package com.poker.bot;

import com.poker.dto.GameActionRequest;
import com.poker.game.engine.ActionType;
import com.poker.game.engine.GameState;
import com.poker.game.engine.GameStatus;
import com.poker.game.engine.LegalActions;
import com.poker.game.engine.PlayerAction;
import com.poker.game.engine.PlayerState;
import com.poker.game.engine.PlayerStateFixtures;
import com.poker.game.engine.TableConfig;
import com.poker.game.engine.TexasHoldemEngine;
import com.poker.game.model.Card;
import com.poker.game.variants.Variants;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.List;
import java.util.Random;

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

    @Test
    void headsUpBotFoldsMarginalHandToFullStackAllInShove() {
        // K-4 offsuit in heads-up facing a 980-chip shove into a 40-chip pot must FOLD instead of calling
        PlayerState self = PlayerStateFixtures.withHoles("bot-1", "bot_ace", 0, 980, "KS", "4D");
        LegalActions legal = new LegalActions(
                EnumSet.of(ActionType.FOLD, ActionType.CALL),
                980,
                980,
                980
        );
        var preflopFold = brain.choose(self, legal, GameStatus.PRE_FLOP, List.of(), 40, "TEXAS_HOLDEM", true);
        assertEquals("FOLD", preflopFold.action());

        // Bottom pair on a 4-flush board facing a 700-chip river shove into 120 pot must FOLD
        PlayerState riverSelf = PlayerStateFixtures.withHoles("bot-1", "bot_ace", 0, 700, "2H", "6D");
        var riverFold = brain.choose(
                riverSelf,
                new LegalActions(EnumSet.of(ActionType.FOLD, ActionType.CALL), 700, 700, 700),
                GameStatus.RIVER,
                List.of(Card.parse("AS"), Card.parse("KS"), Card.parse("9S"), Card.parse("4S"), Card.parse("2C")),
                120,
                "TEXAS_HOLDEM",
                true
        );
        assertEquals("FOLD", riverFold.action());
    }

    @Test
    void headsUpOmahaUsesExactTwoHolePlusThreeBoardAndPineappleKeepsPair() {
        // Omaha: 4 spades on board + only 1 spade in hand is NOT a flush -> folds big river bet
        PlayerState omahaBot = PlayerStateFixtures.withHoles("bot-1", "bot_ace", 0, 800, "AS", "KH", "QD", "3C");
        double strength = brain.handStrength(
                omahaBot.getHoleCards(),
                List.of(Card.parse("KS"), Card.parse("9S"), Card.parse("7S"), Card.parse("4S"), Card.parse("2D")),
                GameStatus.RIVER,
                "OMAHA"
        );
        assertTrue(strength < 0.65, "Omaha 1-spade with 4 board spades must not score as flush: " + strength);

        // Pineapple: given [7S, 7H, AD], discard index 2 (AD) to keep pocket pair 77
        PlayerState pinBot = PlayerStateFixtures.withHoles("bot-1", "bot_ace", 0, 1000, "7S", "7H", "AD");
        var discard = brain.choose(pinBot, new LegalActions(EnumSet.of(ActionType.DISCARD), 0, 0, 2), GameStatus.DISCARD, List.of(), 0, "PINEAPPLE", true);
        assertEquals("DISCARD", discard.action());
        assertEquals(2, discard.amount());
    }

    @Test
    void drawBotRecognizesFourToFlushAndMadeStraight() {
        // 4 hearts + 1 offsuit club -> discards the 1 club (index 4)
        List<Integer> oneOff = BotBrain.drawDiscardIndices(
                List.of(Card.parse("AH"), Card.parse("KH"), Card.parse("9H"), Card.parse("4H"), Card.parse("2C")),
                5
        );
        assertEquals(List.of(4), oneOff);

        // Made straight -> stands pat (empty discard list)
        List<Integer> pat = BotBrain.drawDiscardIndices(
                List.of(Card.parse("5S"), Card.parse("6H"), Card.parse("7D"), Card.parse("8C"), Card.parse("9S")),
                5
        );
        assertEquals(List.of(), pat);
    }

    @Test
    void upgradedBotBeatsLooseShovingStationInSeededHeadsUpMatch() {
        long botNetChips = 0;
        int hands = 40;
        for (int h = 0; h < hands; h++) {
            TexasHoldemEngine engine = new TexasHoldemEngine(
                    TableConfig.developmentDefaults(),
                    Variants.create("TEXAS_HOLDEM"),
                    new Random(20261223L + h)
            );
            // Alternate button each hand
            if (h % 2 == 0) {
                engine.sitPlayer("bot", "bot_ace", 0, 1000);
                engine.sitPlayer("fish", "LooseFish", 1, 1000);
            } else {
                engine.sitPlayer("fish", "LooseFish", 0, 1000);
                engine.sitPlayer("bot", "bot_ace", 1, 1000);
            }
            engine.startHand();
            int steps = 0;
            while (engine.state().isBettingActive() && steps++ < 40) {
                GameState state = engine.state();
                PlayerState actor = state.currentPlayer();
                LegalActions legal = engine.legalActions(actor.getPlayerId());
                if ("bot".equals(actor.getPlayerId())) {
                    GameActionRequest req = brain.choose(
                            actor, legal, state.getStatus(), state.getCommunityCards(), state.getPot(), "TEXAS_HOLDEM", true
                    );
                    engine.apply(toPlayerAction(actor.getPlayerId(), req));
                } else {
                    // Loose maniac/calling-station opponent: shoves any high card / pair preflop or calls down
                    if (legal.allows(ActionType.ALL_IN) && actor.getChipStack() > 0 && state.getStatus() == GameStatus.PRE_FLOP && legal.callAmount() <= 40) {
                        engine.apply(PlayerAction.allIn("fish"));
                    } else if (legal.allows(ActionType.CALL)) {
                        engine.apply(PlayerAction.call("fish"));
                    } else if (legal.allows(ActionType.CHECK)) {
                        engine.apply(PlayerAction.check("fish"));
                    } else {
                        engine.apply(PlayerAction.fold("fish"));
                    }
                }
            }
            int botChips = engine.state().player("bot").getChipStack();
            int fishChips = engine.state().player("fish").getChipStack();
            assertEquals(2000, botChips + fishChips, "Total chips conserved on hand " + h);
            botNetChips += (botChips - 1000);
        }
        assertTrue(botNetChips > 0, "Expected BotBrain to profit over loose shoving station in heads-up, net=" + botNetChips);
    }

    @Test
    void botProducesLegalActionsAcrossAllFiveVariantsInHeadsUpPlay() {
        List<String> variants = List.of("TEXAS_HOLDEM", "OMAHA", "PINEAPPLE", "FIVE_CARD_DRAW", "RAZZ");
        TableConfig cfg = new TableConfig(10, 20, 1000, 6, 5, 2);
        for (String variant : variants) {
            for (int h = 0; h < 6; h++) {
                TexasHoldemEngine engine = new TexasHoldemEngine(
                        cfg,
                        Variants.create(variant),
                        new Random(9000L + variant.hashCode() + h)
                );
                engine.sitPlayer("b1", "bot_alpha", 0, 1000);
                engine.sitPlayer("b2", "bot_beta", 1, 1000);
                engine.startHand();
                int steps = 0;
                while ((engine.state().isBettingActive() || engine.state().isDiscardActive() || engine.state().isDrawActive())
                        && steps++ < 80) {
                    GameState state = engine.state();
                    PlayerState actor = state.currentPlayer();
                    LegalActions legal = engine.legalActions(actor.getPlayerId());
                    GameActionRequest req = brain.choose(
                            actor, legal, state.getStatus(), state.getCommunityCards(), state.getPot(), variant, true
                    );
                    engine.apply(toPlayerAction(actor.getPlayerId(), req));
                }
                assertTrue(
                        engine.state().getStatus() == GameStatus.SHOWDOWN || engine.state().getStatus() == GameStatus.NEXT_HAND,
                        "Expected completed hand for " + variant + " hand " + h + " but got " + engine.state().getStatus()
                );
                int total = engine.state().player("b1").getChipStack() + engine.state().player("b2").getChipStack();
                assertEquals(2000, total, "Chip conservation failed for " + variant);
            }
        }
    }

    private static PlayerAction toPlayerAction(String playerId, GameActionRequest req) {
        ActionType type = ActionType.valueOf(req.action());
        int amount = req.amount() == null ? 0 : req.amount();
        return new PlayerAction(playerId, type, amount, req.indices());
    }
}
