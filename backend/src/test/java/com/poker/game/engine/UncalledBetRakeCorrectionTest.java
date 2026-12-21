package com.poker.game.engine;

import com.poker.game.variants.TexasHoldemVariant;
import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UncalledBetRakeCorrectionTest {

    @Test
    void exampleRegressionScenarioWhenLargerContributorWinsShowdown() {
        TexasHoldemEngine engine = EngineHands.seated(
                new EngineHands.Seat("a", "Alice", 0, 1000),
                new EngineHands.Seat("b", "Bob", 1, 400)
        );
        engine.setRakeRate(0.15);
        engine.startHand(EngineHands.firstHandDeck(
                List.of(0, 1),
                Map.of(
                        0, List.of("AS", "AH"),
                        1, List.of("KS", "KH")
                ),
                List.of("2C", "7D", "9H", "TC", "3D")
        ));

        engine.apply(PlayerAction.allIn("a"));
        engine.apply(PlayerAction.call("b"));

        assertEquals(GameStatus.NEXT_HAND, engine.state().getStatus());
        assertEquals(120, engine.state().getRakeAmount());
        assertEquals(1, engine.state().getSidePots().size());
        assertEquals(800, engine.state().getSidePots().getFirst().amount());
        assertEquals(1280, EngineHands.chips(engine, "a"));
        assertEquals(0, EngineHands.chips(engine, "b"));
        assertEquals(1400, EngineHands.totalChips(engine) + engine.state().getRakeAmount());
        assertTrue(engine.state().getEvents().stream().anyMatch(e ->
                "UNCALLED_BET_REFUND".equals(e.type()) && e.detail().contains("600")));
    }

    @Test
    void exampleRegressionScenarioWhenSmallerContributorWinsShowdown() {
        TexasHoldemEngine engine = EngineHands.seated(
                new EngineHands.Seat("a", "Alice", 0, 1000),
                new EngineHands.Seat("b", "Bob", 1, 400)
        );
        engine.setRakeRate(0.15);
        engine.startHand(EngineHands.firstHandDeck(
                List.of(0, 1),
                Map.of(
                        0, List.of("KS", "KH"),
                        1, List.of("AS", "AH")
                ),
                List.of("2C", "7D", "9H", "TC", "3D")
        ));

        engine.apply(PlayerAction.allIn("a"));
        engine.apply(PlayerAction.call("b"));

        assertEquals(GameStatus.NEXT_HAND, engine.state().getStatus());
        assertEquals(120, engine.state().getRakeAmount());
        assertEquals(600, EngineHands.chips(engine, "a"));
        assertEquals(680, EngineHands.chips(engine, "b"));
        assertEquals(1400, EngineHands.totalChips(engine) + engine.state().getRakeAmount());
    }

    @Test
    void singleEligibleSidePotWithTwoMatchedContributorsIsStillRaked() {
        // Alice (1000), Bob (1000, folds after matching 600), Carol (400 all-in)
        TexasHoldemEngine engine = EngineHands.seated(
                new EngineHands.Seat("a", "Alice", 0, 1000),
                new EngineHands.Seat("b", "Bob", 1, 1000),
                new EngineHands.Seat("c", "Carol", 2, 400)
        );
        engine.setRakeRate(0.15);
        engine.startHand(EngineHands.firstHandDeck(
                List.of(0, 1, 2),
                Map.of(
                        0, List.of("2C", "7D"),
                        1, List.of("3C", "8D"),
                        2, List.of("AS", "AH")
                ),
                List.of("9H", "TS", "JC", "4D", "5H")
        ));

        // Seat 0 = dealer, Seat 1 = SB (10), Seat 2 = BB (20)
        // Preflop: Alice calls 20, Bob calls 20, Carol checks
        engine.apply(PlayerAction.call("a"));
        engine.apply(PlayerAction.call("b"));
        engine.apply(PlayerAction.check("c"));

        // Flop: Bob bets 100, Carol all-in 380, Alice calls 380, Bob calls 380
        engine.apply(PlayerAction.bet("b", 100));
        engine.apply(PlayerAction.allIn("c"));
        engine.apply(PlayerAction.call("a"));
        engine.apply(PlayerAction.call("b"));

        // Turn: Bob bets 200, Alice raises to 400, Bob folds -> Alice has 200 uncalled, 200 matched by Bob!
        engine.apply(PlayerAction.bet("b", 200));
        engine.apply(PlayerAction.raise("a", 400));
        engine.apply(PlayerAction.fold("b"));

        // Contested main pot = 400 * 3 = 1200 (eligible: a, c)
        // Contested side pot = 200 * 2 = 400 (eligible: a only, because b matched 200 before folding!)
        // Uncalled refund = 200 (returned to Alice unraked)
        // Total contested = 1600 -> 15% rake = 240
        assertEquals(GameStatus.NEXT_HAND, engine.state().getStatus());
        assertEquals(240, engine.state().getRakeAmount());
        assertEquals(2, engine.state().getSidePots().size());
        assertEquals(1200, engine.state().getSidePots().get(0).amount());
        assertEquals(400, engine.state().getSidePots().get(1).amount());
        assertEquals(2400, EngineHands.totalChips(engine) + engine.state().getRakeAmount());
    }

    @Test
    void uncalledExcessFollowingFoldExcludesUncalledPortionFromRake() {
        TexasHoldemEngine engine = EngineHands.seated(
                new EngineHands.Seat("a", "Alice", 0, 1000),
                new EngineHands.Seat("b", "Bob", 1, 1000)
        );
        engine.setRakeRate(0.15);
        engine.startHand();
        // HU: Alice = dealer/SB (10), Bob = BB (20)
        engine.apply(PlayerAction.raise("a", 200));
        engine.apply(PlayerAction.call("b"));
        // Flop: Bob checks, Alice bets 300, Bob folds
        engine.apply(PlayerAction.check("b"));
        engine.apply(PlayerAction.bet("a", 300));
        engine.apply(PlayerAction.fold("b"));

        // Alice contributed 500, Bob contributed 200 -> uncalled = 300, contested = 400, rake = 60, payout = 340
        assertEquals(GameStatus.NEXT_HAND, engine.state().getStatus());
        assertEquals(60, engine.state().getRakeAmount());
        assertEquals(1140, EngineHands.chips(engine, "a"));
        assertEquals(800, EngineHands.chips(engine, "b"));
        assertEquals(2000, EngineHands.totalChips(engine) + engine.state().getRakeAmount());
    }

    @Test
    void splitPotWithUncalledExcessAndZeroRakeConfiguration() {
        TexasHoldemEngine engine = new TexasHoldemEngine(
                new TableConfig(10, 20, 1000, 6),
                new TexasHoldemVariant(),
                new SecureRandom()
        );
        engine.sitPlayer("a", "Alice", 0, 1000);
        engine.sitPlayer("b", "Bob", 1, 400);
        engine.sitPlayer("c", "Carol", 2, 400);
        engine.setRakeRate(0.0);
        engine.startHand(EngineHands.firstHandDeck(
                List.of(0, 1, 2),
                Map.of(
                        0, List.of("2C", "7D"),
                        1, List.of("AS", "KH"),
                        2, List.of("AD", "KD")
                ),
                List.of("3C", "8D", "9H", "TC", "4S")
        ));

        engine.apply(PlayerAction.allIn("a"));
        engine.apply(PlayerAction.call("b"));
        engine.apply(PlayerAction.call("c"));

        assertEquals(GameStatus.NEXT_HAND, engine.state().getStatus());
        assertEquals(0, engine.state().getRakeAmount());
        // Alice uncalled = 600; Bob & Carol split 1200 -> 600 each
        assertEquals(600, EngineHands.chips(engine, "a"));
        assertEquals(600, EngineHands.chips(engine, "b"));
        assertEquals(600, EngineHands.chips(engine, "c"));
        assertEquals(1800, EngineHands.totalChips(engine));
    }
}
