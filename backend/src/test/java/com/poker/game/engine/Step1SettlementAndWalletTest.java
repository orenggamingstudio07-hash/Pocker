package com.poker.game.engine;

import com.poker.config.TableProperties;
import com.poker.config.WalletProperties;
import com.poker.dto.CreateTableRequest;
import com.poker.dto.GameActionRequest;
import com.poker.dto.JoinTableRequest;
import com.poker.dto.TableDetailResponse;
import com.poker.entity.PokerTable;
import com.poker.entity.TableStatus;
import com.poker.entity.User;
import com.poker.game.variants.TexasHoldemVariant;
import com.poker.history.HandHistoryService;
import com.poker.history.PlayerHandHistory;
import com.poker.history.PlayerHandHistoryRepository;
import com.poker.operations.OperationsWalletClient;
import com.poker.operations.OperatorSession;
import com.poker.operations.OperatorSessionRepository;
import com.poker.operations.OperatorTransfer;
import com.poker.operations.OperatorTransferRepository;
import com.poker.operations.OperatorTransferService;
import com.poker.repository.PokerTableRepository;
import com.poker.repository.UserRepository;
import com.poker.service.TableService;
import com.poker.wallet.StakeEscrow;
import com.poker.wallet.StakeEscrowRepository;
import com.poker.wallet.StakeEscrowService;
import com.poker.wallet.WalletAccount;
import com.poker.wallet.WalletAccountRepository;
import com.poker.wallet.WalletService;
import com.poker.wallet.WalletTransaction;
import com.poker.wallet.WalletTransactionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class Step1SettlementAndWalletTest {

    @Test
    void a100B300C500RefundsC200AndRakesMain300By15AndSide400By20AtFivePercent() {
        TexasHoldemEngine engine = EngineHands.seated(
                new EngineHands.Seat("a", "Alice", 0, 100),
                new EngineHands.Seat("b", "Bob", 1, 300),
                new EngineHands.Seat("c", "Carol", 2, 500)
        );
        engine.setRakeRate(0.05);
        engine.setRakeCap(1000); // high cap
        engine.startHand(EngineHands.firstHandDeck(
                List.of(0, 1, 2),
                Map.of(
                        0, List.of("AS", "AH"),
                        1, List.of("KS", "KH"),
                        2, List.of("2C", "7D")
                ),
                List.of("3C", "8D", "9H", "TC", "4S")
        ));

        engine.apply(PlayerAction.allIn("a"));
        engine.apply(PlayerAction.allIn("b"));
        engine.apply(PlayerAction.call("c")); // puts in 300? wait: c goes all-in 500 to test C=500!
        // Reset and run with C all-in 500:
        TexasHoldemEngine e2 = EngineHands.seated(
                new EngineHands.Seat("a", "Alice", 0, 100),
                new EngineHands.Seat("b", "Bob", 1, 300),
                new EngineHands.Seat("c", "Carol", 2, 500)
        );
        e2.setRakeRate(0.05);
        e2.setRakeCap(1000);
        e2.startHand(EngineHands.firstHandDeck(
                List.of(0, 1, 2),
                Map.of(
                        0, List.of("AS", "AH"),
                        1, List.of("KS", "KH"),
                        2, List.of("2C", "7D")
                ),
                List.of("3C", "8D", "9H", "TC", "4S")
        ));
        e2.apply(PlayerAction.allIn("a")); // 100
        e2.apply(PlayerAction.allIn("b")); // 300
        e2.apply(PlayerAction.allIn("c")); // 500 -> 200 uncalled

        assertEquals(GameStatus.NEXT_HAND, e2.state().getStatus());
        assertEquals(2, e2.state().getSidePots().size());
        assertEquals(300, e2.state().getSidePots().get(0).amount()); // main 300 -> 5% rake = 15
        assertEquals(400, e2.state().getSidePots().get(1).amount()); // side 400 -> 5% rake = 20
        assertEquals(35, e2.state().getRakeAmount());
        assertEquals(285, EngineHands.chips(e2, "a"));
        assertEquals(380, EngineHands.chips(e2, "b"));
        assertEquals(200, EngineHands.chips(e2, "c"));
        assertEquals(900, EngineHands.totalChips(e2) + e2.state().getRakeAmount());
    }

    @Test
    void sb10FoldsToBb20ChargesNoRakeAndBbReceives30() {
        TexasHoldemEngine engine = EngineHands.seated(
                new EngineHands.Seat("a", "Alice", 0, 1000),
                new EngineHands.Seat("b", "Bob", 1, 1000)
        );
        engine.setRakeRate(0.05);
        engine.setRakeCap(60);
        engine.startHand();
        // HU: a = dealer/SB (10), b = BB (20)
        engine.apply(PlayerAction.fold("a"));

        assertEquals(GameStatus.NEXT_HAND, engine.state().getStatus());
        assertEquals(0, engine.state().getRakeAmount());
        assertEquals(990, EngineHands.chips(engine, "a"));
        assertEquals(1010, EngineHands.chips(engine, "b"));
        assertEquals(1, engine.state().getPayouts().size());
        assertEquals(30, engine.state().getPayouts().getFirst().amount());
    }

    @Test
    void afterFlopA25B25TieCFolded10GivesRake3AndSplit29And28() {
        TexasHoldemEngine engine = new TexasHoldemEngine(
                new TableConfig(1, 2, 1000, 6),
                new TexasHoldemVariant(),
                new SecureRandom()
        );
        engine.sitPlayer("a", "Alice", 0, 25);
        engine.sitPlayer("b", "Bob", 1, 25);
        engine.sitPlayer("c", "Carol", 2, 100);
        engine.setRakeRate(0.05);
        engine.setRakeCap(1000);
        engine.startHand(EngineHands.firstHandDeck(
                List.of(0, 1, 2),
                Map.of(
                        0, List.of("AS", "KH"),
                        1, List.of("AD", "KD"),
                        2, List.of("2C", "7D")
                ),
                List.of("3C", "8D", "9H", "TC", "4S")
        ));
        // Seat 0 = dealer, Seat 1 = SB (1), Seat 2 = BB (2)
        // Preflop: a raises to 10, b calls 10, c calls 10
        engine.apply(PlayerAction.raise("a", 10));
        engine.apply(PlayerAction.call("b"));
        engine.apply(PlayerAction.call("c"));
        // Flop: b all-in 15 (total 25), c folds (contributed 10), a calls 15 (total 25)
        engine.apply(PlayerAction.allIn("b"));
        engine.apply(PlayerAction.fold("c"));
        engine.apply(PlayerAction.call("a"));

        // Total pot = 25 + 25 + 10 = 60. 5% rake = 3. Remaining = 57.
        // Odd chip goes clockwise from left of dealer (seat 0): seat 1 (b) gets 29, seat 0 (a) gets 28!
        assertEquals(GameStatus.NEXT_HAND, engine.state().getStatus());
        assertEquals(3, engine.state().getRakeAmount());
        assertEquals(29, EngineHands.chips(engine, "b"));
        assertEquals(28, EngineHands.chips(engine, "a"));
        assertEquals(90, EngineHands.chips(engine, "c"));
        assertEquals(150, EngineHands.totalChips(engine) + engine.state().getRakeAmount());
    }

    @Test
    void emptyEligiblePotLayerMergesIntoPotBelowWithoutLosingChips() {
        // Prove empty-eligible layer occurs when A=500 (folded), B=500 (folded), C=100 (active):
        // Layer 1 (0..100): 300 eligible=[c]; Layer 2 (100..500): 800 involved=[a,b], eligible=[]!
        PlayerState a = new PlayerState("a", "Alice", 0, 1000);
        PlayerState b = new PlayerState("b", "Bob", 1, 1000);
        PlayerState c = new PlayerState("c", "Carol", 2, 1000);
        a.collect(500);
        b.collect(500);
        c.collect(100);
        a.fold();
        b.fold();

        PotManager pm = new PotManager();
        PotManager.PotBreakdown breakdown = pm.analyzePots(List.of(a, b, c));
        assertEquals(1100, breakdown.contestedTotal());
        assertEquals(1, breakdown.contestedPots().size());
        assertEquals(1100, breakdown.contestedPots().getFirst().amount());
        assertEquals(List.of("c"), breakdown.contestedPots().getFirst().eligiblePlayerIds());
    }

    @Test
    void allInPlayerLeavingTableKeepsPotEquityAndCashesOutShowdownWinnings() {
        var harness = new TableHarness();
        TableDetailResponse created = harness.tableService.createTable(
                harness.p1.getId(),
                new CreateTableRequest("AllIn Leave Table", "TEXAS_HOLDEM", 10, 20, 6, 1000, false));
        UUID tableId = created.id();
        harness.tableService.joinTable(tableId, harness.p1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(tableId, harness.p2.getId(), new JoinTableRequest(1));
        harness.tableService.startTable(tableId, harness.p1.getId());

        // Advance to flop or preflop all-in by p1
        String first = harness.tableService.getState(tableId, harness.p1.getId()).currentTurnSeat() == 0
                ? harness.p1.getId().toString() : harness.p2.getId().toString();
        if (first.equals(harness.p2.getId().toString())) {
            harness.tableService.applyAction(tableId, harness.p2.getId(), new GameActionRequest("CALL", null, null, "r1"));
        }
        harness.tableService.applyAction(tableId, harness.p1.getId(), new GameActionRequest("ALL_IN", null, null, "p1-allin"));

        // p1 clicks Leave Table while all-in -> stays in hand (!folded), no cashout yet
        harness.tableService.leaveTable(tableId, harness.p1.getId());
        var liveEngine = harness.tableService.engineSnapshot(tableId);
        assertFalse(liveEngine.state().player(harness.p1.getId().toString()).isFolded());
        assertTrue(liveEngine.state().player(harness.p1.getId().toString()).isAllIn());

        // p2 calls -> hand finishes, p1 is automatically cashed out if seated with leaveAfterHand
        harness.tableService.applyAction(tableId, harness.p2.getId(), new GameActionRequest("CALL", null, null, "p2-call"));
        assertTrue(harness.tables.get(tableId).getPlayers().stream()
                .noneMatch(p -> harness.p1.getId().equals(p.getUserId())));
        // Total chips conserved across p1 + p2 wallets + rake
        int p1CashOut = harness.opTransfers.values().stream()
                .filter(t -> harness.p1.getId().toString().equals(t.getPlayerId()) && "win".equals(t.getGameType()))
                .mapToInt(t -> t.getWin().intValue())
                .sum();
        int p2Stack = harness.tables.get(tableId).getPlayers().getFirst().getChipStack();
        int rake = harness.walletTxs.values().stream()
                .filter(tx -> WalletService.TX_PLATFORM_RAKE.equals(tx.getTransactionType()))
                .mapToInt(tx -> tx.getAmount().intValue())
                .sum();
        assertEquals(2000, p1CashOut + p2Stack + rake);
    }

    @Test
    void serverCrashMidHandVoidsHandAndRestoresStartingStacks() {
        var harness = new TableHarness();
        TableDetailResponse created = harness.tableService.createTable(
                harness.p1.getId(),
                new CreateTableRequest("Crash Recovery Table", "TEXAS_HOLDEM", 10, 20, 6, 1000, false));
        UUID tableId = created.id();
        harness.tableService.joinTable(tableId, harness.p1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(tableId, harness.p2.getId(), new JoinTableRequest(1));
        harness.tableService.startTable(tableId, harness.p1.getId());

        // Simulate crash mid-hand (blinds deducted, table status PLAYING, activeHandStartStacks saved)
        PokerTable crashed = harness.tables.get(tableId);
        assertEquals(TableStatus.PLAYING, crashed.getStatus());
        crashed.setOwnerLeaseUntil(java.time.Instant.now().minusSeconds(5));

        TableService recovered = harness.newServiceInstance();
        var restoredEngine = recovered.engineSnapshot(tableId);
        assertEquals(GameStatus.WAITING, restoredEngine.state().getStatus());
        assertEquals(1000, restoredEngine.state().player(harness.p1.getId().toString()).getChipStack());
        assertEquals(1000, restoredEngine.state().player(harness.p2.getId().toString()).getChipStack());
    }

    @Test
    void twoRebuysGetDifferentTranIdsAndRetryReusesTranId() {
        var harness = new TableHarness();
        UUID tableId = UUID.randomUUID();
        String pid = harness.p1.getId().toString();

        String tx1 = harness.stakeEscrowService.reserveRebuy(pid, 1000, tableId.toString(), "REBUY_" + tableId + "_" + pid + "_1");
        String tx2 = harness.stakeEscrowService.reserveRebuy(pid, 1000, tableId.toString(), "REBUY_" + tableId + "_" + pid + "_2");
        assertNotEquals(tx1, tx2);
        assertTrue(harness.opTransfers.containsKey(tx1));
        assertTrue(harness.opTransfers.containsKey(tx2));

        // Retry of tx1 reuses tx1 idempotently without creating a duplicate transfer
        String tx1Retry = harness.stakeEscrowService.reserveRebuy(pid, 1000, tableId.toString(), tx1);
        assertEquals(tx1, tx1Retry);
        assertEquals(2, harness.opTransfers.values().stream()
                .filter(t -> t.getId().startsWith("REBUY_"))
                .count());
    }

    @Test
    void crashAfterSettlementClearsActiveHandStartStacksInSameSaveAndDoesNotVoid() {
        var harness = new TableHarness();
        TableDetailResponse created = harness.tableService.createTable(
                harness.p1.getId(),
                new CreateTableRequest("Settled Crash Table", "TEXAS_HOLDEM", 10, 20, 6, 1000, false));
        UUID tableId = created.id();
        harness.tableService.joinTable(tableId, harness.p1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(tableId, harness.p2.getId(), new JoinTableRequest(1));
        harness.tableService.startTable(tableId, harness.p1.getId());

        // Fold ends hand -> syncStatusAndStacks clears activeHandStartStacks in the SAME save as settlement
        String first = harness.tableService.getState(tableId, harness.p1.getId()).currentTurnSeat() == 0
                ? harness.p1.getId().toString() : harness.p2.getId().toString();
        UUID folder = UUID.fromString(first);
        harness.tableService.applyAction(tableId, folder, new GameActionRequest("FOLD", null, null, "f1"));

        PokerTable persisted = harness.tables.get(tableId);
        assertEquals(TableStatus.WAITING, persisted.getStatus());
        assertEquals(null, persisted.getActiveHandStartStacks());
        int savedFolderStack = persisted.getPlayers().stream()
                .filter(p -> folder.equals(p.getUserId())).findFirst().orElseThrow().getChipStack();
        assertEquals(990, savedFolderStack);

        persisted.setOwnerLeaseUntil(java.time.Instant.now().minusSeconds(5));
        TableService recovered = harness.newServiceInstance();
        assertEquals(990, recovered.engineSnapshot(tableId).state().player(folder.toString()).getChipStack());
    }

    @Test
    void crashDuringLeaversCashOutAndRetryPaysOnce() {
        var harness = new TableHarness();
        TableDetailResponse created = harness.tableService.createTable(
                harness.p1.getId(),
                new CreateTableRequest("Leaver CashOut Crash", "TEXAS_HOLDEM", 10, 20, 6, 1000, false));
        UUID tableId = created.id();
        harness.tableService.joinTable(tableId, harness.p1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(tableId, harness.p2.getId(), new JoinTableRequest(1));
        harness.tableService.startTable(tableId, harness.p1.getId());

        String first = harness.tableService.getState(tableId, harness.p1.getId()).currentTurnSeat() == 0
                ? harness.p1.getId().toString() : harness.p2.getId().toString();
        if (first.equals(harness.p2.getId().toString())) {
            harness.tableService.applyAction(tableId, harness.p2.getId(), new GameActionRequest("CALL", null, null, "c1"));
        }
        harness.tableService.applyAction(tableId, harness.p1.getId(), new GameActionRequest("ALL_IN", null, null, "a1"));
        harness.tableService.leaveTable(tableId, harness.p1.getId());

        // Fail cashout during settlement -> p1 remains seated with leaveAfterHand=true and settled stack
        harness.failCashOut.set(true);
        try {
            harness.tableService.applyAction(tableId, harness.p2.getId(), new GameActionRequest("CALL", null, null, "c2"));
        } catch (RuntimeException ignored) {
        }

        PokerTable persisted = harness.tables.get(tableId);
        // Recovery after crash/retry: allow cashout and recover -> pays p1 ONCE
        harness.failCashOut.set(false);
        persisted.setOwnerLeaseUntil(java.time.Instant.now().minusSeconds(5));
        TableService recovered = harness.newServiceInstance();
        recovered.engineSnapshot(tableId);

        long p1WinCount = harness.opTransfers.values().stream()
                .filter(t -> harness.p1.getId().toString().equals(t.getPlayerId()) && "win".equals(t.getGameType()))
                .count();
        assertEquals(1, p1WinCount);
        assertTrue(persisted.getPlayers().stream().noneMatch(p -> harness.p1.getId().equals(p.getUserId())));
    }

    @Test
    void allInLeaverCrashBeforeShowdownVoidsRestoresAndCashesOutOnce() {
        var harness = new TableHarness();
        TableDetailResponse created = harness.tableService.createTable(
                harness.p1.getId(),
                new CreateTableRequest("AllIn Crash Before Showdown", "TEXAS_HOLDEM", 10, 20, 6, 1000, false));
        UUID tableId = created.id();
        harness.tableService.joinTable(tableId, harness.p1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(tableId, harness.p2.getId(), new JoinTableRequest(1));
        harness.tableService.startTable(tableId, harness.p1.getId());

        String first = harness.tableService.getState(tableId, harness.p1.getId()).currentTurnSeat() == 0
                ? harness.p1.getId().toString() : harness.p2.getId().toString();
        if (first.equals(harness.p2.getId().toString())) {
            harness.tableService.applyAction(tableId, harness.p2.getId(), new GameActionRequest("CALL", null, null, "c1"));
        }
        harness.tableService.applyAction(tableId, harness.p1.getId(), new GameActionRequest("ALL_IN", null, null, "a1"));
        harness.tableService.leaveTable(tableId, harness.p1.getId());

        // Crash BEFORE showdown (p2 hasn't called yet)
        PokerTable crashed = harness.tables.get(tableId);
        crashed.setOwnerLeaseUntil(java.time.Instant.now().minusSeconds(5));
        TableService recovered = harness.newServiceInstance();
        var restored = recovered.engineSnapshot(tableId);

        assertEquals(GameStatus.WAITING, restored.state().getStatus());
        assertEquals(1000, restored.state().player(harness.p2.getId().toString()).getChipStack());
        // p1 was restored to 1000 and cashed out ONCE for 1000
        var p1Wins = harness.opTransfers.values().stream()
                .filter(t -> harness.p1.getId().toString().equals(t.getPlayerId()) && "win".equals(t.getGameType()))
                .toList();
        assertEquals(1, p1Wins.size());
        assertEquals(1000, p1Wins.getFirst().getWin().intValue());
    }

    @Test
    void allInLeaverRejoinBeforeHandEndsCancelsLeaveWithoutDoubleDebitAndSkipsAutoRebuy() {
        var harness = new TableHarness();
        TableDetailResponse created = harness.tableService.createTable(
                harness.p1.getId(),
                new CreateTableRequest("AllIn Rejoin Table", "TEXAS_HOLDEM", 10, 20, 6, 1000, false));
        UUID tableId = created.id();
        harness.tableService.joinTable(tableId, harness.p1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(tableId, harness.p2.getId(), new JoinTableRequest(1));
        harness.tableService.startTable(tableId, harness.p1.getId());

        String first = harness.tableService.getState(tableId, harness.p1.getId()).currentTurnSeat() == 0
                ? harness.p1.getId().toString() : harness.p2.getId().toString();
        if (first.equals(harness.p2.getId().toString())) {
            harness.tableService.applyAction(tableId, harness.p2.getId(), new GameActionRequest("CALL", null, null, "c1"));
        }
        harness.tableService.applyAction(tableId, harness.p1.getId(), new GameActionRequest("ALL_IN", null, null, "a1"));
        harness.tableService.leaveTable(tableId, harness.p1.getId());
        assertTrue(harness.tables.get(tableId).getPlayers().stream()
                .filter(p -> harness.p1.getId().equals(p.getUserId())).findFirst().orElseThrow().isLeaveAfterHand());

        // Rejoin before hand ends -> cancels leaveAfterHand, zero extra buy-in debit
        harness.tableService.joinTable(tableId, harness.p1.getId(), new JoinTableRequest(0));
        assertFalse(harness.tables.get(tableId).getPlayers().stream()
                .filter(p -> harness.p1.getId().equals(p.getUserId())).findFirst().orElseThrow().isLeaveAfterHand());
        long p1StakeCount = harness.opTransfers.values().stream()
                .filter(t -> harness.p1.getId().toString().equals(t.getPlayerId()) && "bet".equals(t.getGameType()))
                .count();
        assertEquals(1, p1StakeCount);
    }

    private enum CrashPoint {
        BEFORE_TABLE_SAVE,
        BEFORE_RAKE,
        BETWEEN_RAKE_AND_BOT_HOUSE,
        BETWEEN_BOT_HOUSE_AND_HISTORY,
        BETWEEN_HISTORY_AND_CASHOUT,
        AFTER_CASHOUT_BEFORE_CLEAR_OUTBOX
    }

    @Test
    void partA1_crashBetweenEverySettlementWrite_neverLosesOrDoublePosts() {
        for (CrashPoint crashPoint : CrashPoint.values()) {
            var harness = new TableHarness();
            TableDetailResponse created = harness.tableService.createTable(
                    harness.p1.getId(),
                    new CreateTableRequest("Crash " + crashPoint, "TEXAS_HOLDEM", 10, 20, 6, 1000, false));
            UUID tableId = created.id();
            harness.tableService.joinTable(tableId, harness.p1.getId(), new JoinTableRequest(0));
            harness.tableService.joinTable(tableId, harness.bot.getId(), new JoinTableRequest(1));
            harness.tableService.startTable(tableId, harness.p1.getId());

            String first = harness.tableService.getState(tableId, harness.p1.getId()).currentTurnSeat() == 0
                    ? harness.p1.getId().toString() : harness.bot.getId().toString();
            if (first.equals(harness.bot.getId().toString())) {
                harness.tableService.applyAction(tableId, harness.bot.getId(), new GameActionRequest("CALL", null, null, "c1"));
            }
            harness.tableService.applyAction(tableId, harness.p1.getId(), new GameActionRequest("ALL_IN", null, null, "a1"));
            harness.tableService.leaveTable(tableId, harness.p1.getId());

            harness.armCrash(crashPoint);
            try {
                harness.tableService.applyAction(tableId, harness.bot.getId(), new GameActionRequest("CALL", null, null, "c2"));
            } catch (RuntimeException expected) {
                // Simulated crash between persistence/settlement steps
            }
            harness.clearCrash();

            // Simulate JVM restart
            PokerTable persisted = harness.tables.get(tableId);
            persisted.setOwnerLeaseUntil(java.time.Instant.now().minusSeconds(5));
            TableService recovered = harness.newServiceInstance();
            recovered.engineSnapshot(tableId);

            long rakeCount = harness.walletTxs.values().stream()
                    .filter(tx -> tx.getIdempotencyKey().startsWith("RAKE_" + tableId + "_"))
                    .count();
            long botHouseCount = harness.walletTxs.values().stream()
                    .filter(tx -> tx.getIdempotencyKey().startsWith("BOT_HOUSE_" + tableId + "_"))
                    .count();
            long historyCount = harness.handHistories.size();
            long cashOutCount = harness.opTransfers.values().stream()
                    .filter(t -> harness.p1.getId().toString().equals(t.getPlayerId()) && "win".equals(t.getGameType()))
                    .count();

            if (crashPoint == CrashPoint.BEFORE_TABLE_SAVE) {
                assertEquals(0, rakeCount, "Voided hand must not post RAKE");
                assertEquals(0, botHouseCount, "Voided hand must not post BOT_HOUSE");
                assertEquals(0, historyCount, "Voided hand must not record completed history");
                assertEquals(1, cashOutCount, "All-in leaver still cashes out restored starting stack once");
            } else {
                assertEquals(1, rakeCount, "RAKE must be posted exactly once for " + crashPoint);
                assertEquals(1, botHouseCount, "BOT_HOUSE must be posted exactly once for " + crashPoint);
                assertEquals(1, historyCount, "HandHistory must be recorded exactly once for " + crashPoint);
                assertEquals(1, cashOutCount, "All-in leaver cashout must be posted exactly once for " + crashPoint);
                assertEquals(null, harness.tables.get(tableId).getPendingSettlement(),
                        "Outbox must be cleared after recovery for " + crashPoint);
            }
        }
    }

    @Test
    void partA2_restartWhenSavedStatusIsNextHandWithLeaveAfterHandPlayer() {
        var harness = new TableHarness();
        TableDetailResponse created = harness.tableService.createTable(
                harness.p1.getId(),
                new CreateTableRequest("NextHand Leaver Restart", "TEXAS_HOLDEM", 10, 20, 6, 1000, false));
        UUID tableId = created.id();
        harness.tableService.joinTable(tableId, harness.p1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(tableId, harness.p2.getId(), new JoinTableRequest(1));

        PokerTable persisted = harness.tables.get(tableId);
        // Saved status reflects NEXT_HAND (mapped to TableStatus.WAITING) with a leaveAfterHand player
        persisted.setStatus(TableStatus.WAITING);
        persisted.setActiveHandStartStacks(null);
        persisted.setPendingSettlement(null);
        persisted.getPlayers().stream()
                .filter(p -> harness.p1.getId().equals(p.getUserId()))
                .findFirst().orElseThrow()
                .setLeaveAfterHand(true);
        persisted.getPlayers().stream()
                .filter(p -> harness.p1.getId().equals(p.getUserId()))
                .findFirst().orElseThrow()
                .setChipStack(1350);
        persisted.setOwnerLeaseUntil(java.time.Instant.now().minusSeconds(5));

        TableService recovered = harness.newServiceInstance();
        recovered.engineSnapshot(tableId);

        assertTrue(persisted.getPlayers().stream().noneMatch(p -> harness.p1.getId().equals(p.getUserId())));
        assertEquals(1, persisted.getPlayers().size());
        var p1Wins = harness.opTransfers.values().stream()
                .filter(t -> harness.p1.getId().toString().equals(t.getPlayerId()) && "win".equals(t.getGameType()))
                .toList();
        assertEquals(1, p1Wins.size());
        assertEquals(1350, p1Wins.getFirst().getWin().intValue());
    }

    @Test
    void partA3_leaveTableWhileOtherPlayerIsAllInForLess_exactChipDistribution() {
        var harness = new TableHarness();
        TableDetailResponse created = harness.tableService.createTable(
                harness.p1.getId(),
                new CreateTableRequest("LeaveTable AllInForLess", "TEXAS_HOLDEM", 10, 20, 6, 1000, false));
        UUID tableId = created.id();
        harness.tableService.joinTable(tableId, harness.p1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(tableId, harness.p2.getId(), new JoinTableRequest(1));
        harness.tableService.joinTable(tableId, harness.p3.getId(), new JoinTableRequest(2));

        // Set p2 short-stacked (400) before starting the hand so total chips = 1000 + 400 + 1000 = 2400
        PokerTable table = harness.tables.get(tableId);
        table.getPlayers().stream().filter(p -> harness.p2.getId().equals(p.getUserId()))
                .findFirst().orElseThrow().setChipStack(400);
        table.setOwnerLeaseUntil(java.time.Instant.now().minusSeconds(5));
        TableService svc = harness.newServiceInstance();
        svc.startTable(tableId, harness.p1.getId());

        // Play preflop: p2 goes all-in for 400, p1 and p3 match 700
        for (int step = 0; step < 12; step++) {
            var st = svc.engineSnapshot(tableId).state();
            if (!st.isBettingActive() || st.getBettingRound() != BettingRound.PRE_FLOP) {
                break;
            }
            String actorId = st.currentPlayer().getPlayerId();
            if (actorId.equals(harness.p2.getId().toString())) {
                svc.applyAction(tableId, harness.p2.getId(), new GameActionRequest("ALL_IN", null, null, "p2a-" + step));
            } else if (st.getCurrentBet() < 700) {
                svc.applyAction(tableId, UUID.fromString(actorId), new GameActionRequest("RAISE", 700, null, "r-" + step));
            } else {
                svc.applyAction(tableId, UUID.fromString(actorId), new GameActionRequest("CALL", null, null, "c-" + step));
            }
        }

        // On the flop (or if still betting), p3 uses Leave Table (not normal fold) while p2 is all-in for 400
        var beforeLeave = svc.engineSnapshot(tableId).state();
        assertTrue(beforeLeave.player(harness.p2.getId().toString()).isAllIn());
        assertEquals(700, beforeLeave.player(harness.p3.getId().toString()).getHandContribution());

        svc.leaveTable(tableId, harness.p3.getId());

        var after = svc.engineSnapshot(tableId).state();
        assertEquals(GameStatus.NEXT_HAND, after.getStatus());

        int p1Stack = after.player(harness.p1.getId().toString()).getChipStack();
        int p2Stack = after.player(harness.p2.getId().toString()).getChipStack();
        int p3CashOut = harness.opTransfers.values().stream()
                .filter(t -> harness.p3.getId().toString().equals(t.getPlayerId()) && "win".equals(t.getGameType()))
                .mapToInt(t -> t.getWin().intValue())
                .sum();
        int rake = after.getRakeAmount();

        // p3 left with 300 unbet chips; p3's 700 stayed in the pot.
        assertEquals(300, p3CashOut);
        // Contested pot = 400*3 (main=1200) + 300*2 (side=600) = 1800; 5% = 90, capped at 3*BB = 60.
        assertEquals(60, rake);
        // Exact chip conservation across all 2400 starting chips:
        assertEquals(2400, p1Stack + p2Stack + p3CashOut + rake);
        // p1 was the only remaining eligible player in the 600 side pot, so p1 must receive at least the side pot share.
        assertTrue(p1Stack >= 560);
    }

    @Test
    void check1_failedSettlementWithoutRestart_blocksNewHandUntilRetrySucceeds() {
        var harness = new TableHarness();
        TableDetailResponse created = harness.tableService.createTable(
                harness.p1.getId(),
                new CreateTableRequest("Retry Without Restart", "TEXAS_HOLDEM", 10, 20, 6, 1000, false));
        UUID tableId = created.id();
        harness.tableService.joinTable(tableId, harness.p1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(tableId, harness.bot.getId(), new JoinTableRequest(1));
        harness.tableService.startTable(tableId, harness.p1.getId());

        String first = harness.tableService.getState(tableId, harness.p1.getId()).currentTurnSeat() == 0
                ? harness.p1.getId().toString() : harness.bot.getId().toString();
        UUID firstId = UUID.fromString(first);
        UUID secondId = firstId.equals(harness.p1.getId()) ? harness.bot.getId() : harness.p1.getId();

        harness.tableService.applyAction(tableId, firstId, new GameActionRequest("ALL_IN", null, null, "a1"));
        harness.armCrash(CrashPoint.BETWEEN_RAKE_AND_BOT_HOUSE);
        try {
            harness.tableService.applyAction(tableId, secondId, new GameActionRequest("CALL", null, null, "c2"));
        } catch (RuntimeException expected) {
            // Settlement failed mid-way without server restart
        }

        // Same TableService instance (no restart): pendingSettlement must block new hands
        assertFalse(harness.tableService.maybeStartNextHand(tableId));
        assertEquals(1, harness.tableService.engineSnapshot(tableId).state().getHandNumber());
        org.junit.jupiter.api.Assertions.assertNotNull(harness.tables.get(tableId).getPendingSettlement());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> harness.tableService.startTable(tableId, harness.p1.getId()));
        assertEquals(1, harness.tableService.engineSnapshot(tableId).state().getHandNumber());

        // Clear transient failure and retry on same TableService -> flushes outbox once and starts hand 2
        harness.clearCrash();
        assertTrue(harness.tableService.maybeStartNextHand(tableId));
        assertEquals(null, harness.tables.get(tableId).getPendingSettlement());
        assertEquals(2, harness.tableService.engineSnapshot(tableId).state().getHandNumber());
        assertEquals(1, harness.walletTxs.values().stream()
                .filter(tx -> tx.getIdempotencyKey().startsWith("RAKE_" + tableId + "_1"))
                .count());
        assertEquals(1, harness.walletTxs.values().stream()
                .filter(tx -> tx.getIdempotencyKey().startsWith("BOT_HOUSE_" + tableId + "_1"))
                .count());
        assertEquals(1, harness.handHistories.size());
    }

    @Test
    void check2_unmatchedAllInAfterOtherPlayerLeaves_playerStillGetsToCallOrFold() {
        var harness = new TableHarness();
        TableDetailResponse created = harness.tableService.createTable(
                harness.p1.getId(),
                new CreateTableRequest("Unmatched AllIn", "TEXAS_HOLDEM", 10, 20, 6, 1000, false));
        UUID tableId = created.id();
        harness.tableService.joinTable(tableId, harness.p1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(tableId, harness.p2.getId(), new JoinTableRequest(1));
        harness.tableService.joinTable(tableId, harness.p3.getId(), new JoinTableRequest(2));

        PokerTable table = harness.tables.get(tableId);
        table.getPlayers().stream().filter(p -> harness.p2.getId().equals(p.getUserId()))
                .findFirst().orElseThrow().setChipStack(400);
        table.setOwnerLeaseUntil(java.time.Instant.now().minusSeconds(5));
        TableService svc = harness.newServiceInstance();
        svc.startTable(tableId, harness.p1.getId());

        // Seat 0 = button (p1), Seat 1 = SB (p2, 400), Seat 2 = BB (p3, 1000).
        // Preflop first to act is Seat 0 (p1): p1 calls 20, p2 goes ALL_IN for 400, then Seat 2 (p3) leaves!
        svc.applyAction(tableId, harness.p1.getId(), new GameActionRequest("CALL", null, null, "p1-call"));
        svc.applyAction(tableId, harness.p2.getId(), new GameActionRequest("ALL_IN", null, null, "p2-allin"));
        svc.leaveTable(tableId, harness.p3.getId());

        // p1 still faces an unmatched all-in (20 < 400), so board must NOT run out early
        var mid = svc.engineSnapshot(tableId);
        assertEquals(GameStatus.PRE_FLOP, mid.state().getStatus());
        assertEquals(BettingRound.PRE_FLOP, mid.state().getBettingRound());
        assertEquals(0, mid.state().getCurrentTurnSeat());
        LegalActions legal = mid.legalActions(harness.p1.getId().toString());
        assertTrue(legal.allows(ActionType.CALL));
        assertTrue(legal.allows(ActionType.FOLD));

        // Now p1 calls 400 -> showdown completes
        svc.applyAction(tableId, harness.p1.getId(), new GameActionRequest("CALL", null, null, "p1-call-400"));
        assertEquals(GameStatus.NEXT_HAND, svc.engineSnapshot(tableId).state().getStatus());
    }

    @Test
    void partB2_lastBigBlindSeatSurvivesRestartAndVoidedHand() {
        var harness = new TableHarness();
        TableDetailResponse created = harness.tableService.createTable(
                harness.p1.getId(),
                new CreateTableRequest("LastBB Restart", "TEXAS_HOLDEM", 10, 20, 6, 1000, false));
        UUID tableId = created.id();
        harness.tableService.joinTable(tableId, harness.p1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(tableId, harness.p2.getId(), new JoinTableRequest(1));
        harness.tableService.joinTable(tableId, harness.p3.getId(), new JoinTableRequest(2));
        harness.tableService.startTable(tableId, harness.p1.getId());

        // Hand 1: 0=BTN, 1=SB, 2=BB -> complete hand 1 by folding to end
        while (harness.tableService.engineSnapshot(tableId).state().getStatus() != GameStatus.NEXT_HAND) {
            var st = harness.tableService.engineSnapshot(tableId).state();
            harness.tableService.applyAction(tableId, UUID.fromString(st.currentPlayer().getPlayerId()),
                    new GameActionRequest("FOLD", null, null, UUID.randomUUID().toString()));
        }
        assertEquals(2, harness.tables.get(tableId).getLastBigBlindSeat());

        // Start Hand 2 (BB = Seat 0) and simulate server crash mid-hand (Hand 2 voided)
        harness.tableService.maybeStartNextHand(tableId);
        assertEquals(0, harness.tableService.engineSnapshot(tableId).state().getBigBlindSeat());
        PokerTable persisted = harness.tables.get(tableId);
        persisted.setOwnerLeaseUntil(java.time.Instant.now().minusSeconds(5));

        // Restart: Hand 2 is voided, lastBigBlindSeat must still be 2 (from Hand 1)
        TableService recovered = harness.newServiceInstance();
        recovered.engineSnapshot(tableId);
        assertEquals(2, harness.tables.get(tableId).getLastBigBlindSeat());

        // Next hand after recovery: BB advances from 2 -> 0 (not skipped or doubled)
        assertTrue(recovered.maybeStartNextHand(tableId));
        assertEquals(0, recovered.engineSnapshot(tableId).state().getBigBlindSeat());
    }

    @Test
    void partB5_retryPendingSettlements_retriesAutomaticallyWhenNobodyActs() {
        var harness = new TableHarness();
        TableDetailResponse created = harness.tableService.createTable(
                harness.p1.getId(),
                new CreateTableRequest("AutoRetry Settlement", "TEXAS_HOLDEM", 10, 20, 6, 1000, false));
        UUID tableId = created.id();
        harness.tableService.joinTable(tableId, harness.p1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(tableId, harness.bot.getId(), new JoinTableRequest(1));
        harness.tableService.startTable(tableId, harness.p1.getId());

        String first = harness.tableService.getState(tableId, harness.p1.getId()).currentTurnSeat() == 0
                ? harness.p1.getId().toString() : harness.bot.getId().toString();
        UUID firstId = UUID.fromString(first);
        UUID secondId = firstId.equals(harness.p1.getId()) ? harness.bot.getId() : harness.p1.getId();

        harness.tableService.applyAction(tableId, firstId, new GameActionRequest("ALL_IN", null, null, "a1"));
        harness.armCrash(CrashPoint.BETWEEN_RAKE_AND_BOT_HOUSE);
        try {
            harness.tableService.applyAction(tableId, secondId, new GameActionRequest("CALL", null, null, "c2"));
        } catch (RuntimeException expected) {
        }
        org.junit.jupiter.api.Assertions.assertNotNull(harness.tables.get(tableId).getPendingSettlement());

        // Nobody acts again; scheduled retryPendingSettlements() clears transient failure
        harness.clearCrash();
        harness.tableService.retryPendingSettlements();
        assertEquals(null, harness.tables.get(tableId).getPendingSettlement());
        assertEquals(1, harness.walletTxs.values().stream()
                .filter(tx -> tx.getIdempotencyKey().startsWith("BOT_HOUSE_" + tableId + "_1"))
                .count());
        assertEquals(1, harness.handHistories.size());
    }

    private static final class TableHarness {
        final Map<UUID, PokerTable> tables = new ConcurrentHashMap<>();
        final Map<UUID, User> users = new ConcurrentHashMap<>();
        final Map<String, WalletAccount> accounts = new ConcurrentHashMap<>();
        final Map<String, WalletTransaction> walletTxs = new ConcurrentHashMap<>();
        final Map<String, StakeEscrow> escrows = new ConcurrentHashMap<>();
        final Map<String, OperatorSession> sessions = new ConcurrentHashMap<>();
        final Map<String, OperatorTransfer> opTransfers = new ConcurrentHashMap<>();
        final Map<String, PlayerHandHistory> handHistories = new ConcurrentHashMap<>();
        final PokerTableRepository tableRepo = mock(PokerTableRepository.class);
        final UserRepository userRepo = mock(UserRepository.class);
        final HandHistoryService handHistoryService;
        final WalletService walletService;
        final StakeEscrowService stakeEscrowService;
        final TableService tableService;
        final java.util.concurrent.atomic.AtomicBoolean failCashOut = new java.util.concurrent.atomic.AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicReference<CrashPoint> armedCrash = new java.util.concurrent.atomic.AtomicReference<>(null);
        final java.util.concurrent.atomic.AtomicBoolean sawCashOutInRun = new java.util.concurrent.atomic.AtomicBoolean(false);
        final User p1 = new User(UUID.randomUUID(), "alice_op", "alice@poker.local", "hash");
        final User p2 = new User(UUID.randomUUID(), "bob_op", "bob@poker.local", "hash");
        final User p3 = new User(UUID.randomUUID(), "carol_op", "carol@poker.local", "hash");
        final User bot = new User(UUID.randomUUID(), "bot_house_1", "bot_house_1@bot.local", "hash");

        TableHarness() {
            users.put(p1.getId(), p1);
            users.put(p2.getId(), p2);
            users.put(p3.getId(), p3);
            users.put(bot.getId(), bot);
            sessions.put(p1.getId().toString(), new OperatorSession(p1.getId().toString(), "tok-1", "PARTNER", "1001", "INR"));
            sessions.put(p2.getId().toString(), new OperatorSession(p2.getId().toString(), "tok-2", "PARTNER", "1001", "INR"));
            sessions.put(p3.getId().toString(), new OperatorSession(p3.getId().toString(), "tok-3", "PARTNER", "1001", "INR"));

            when(tableRepo.save(any(PokerTable.class))).thenAnswer(inv -> {
                PokerTable t = inv.getArgument(0);
                t.ensureId();
                CrashPoint cp = armedCrash.get();
                if (cp == CrashPoint.BEFORE_TABLE_SAVE && t.getPendingSettlement() != null) {
                    throw new IllegalStateException("Simulated crash BEFORE_TABLE_SAVE");
                }
                if (cp == CrashPoint.AFTER_CASHOUT_BEFORE_CLEAR_OUTBOX && sawCashOutInRun.get() && t.getPendingSettlement() == null) {
                    throw new IllegalStateException("Simulated crash AFTER_CASHOUT_BEFORE_CLEAR_OUTBOX");
                }
                tables.put(t.getId(), t);
                return t;
            });
            when(tableRepo.findById(any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(tables.get(inv.<UUID>getArgument(0))));
            when(tableRepo.findAllByOrderByCreatedAtDesc()).thenAnswer(inv -> new ArrayList<>(tables.values()));
            when(tableRepo.findByPendingSettlementIsNotNull()).thenAnswer(inv -> tables.values().stream()
                    .filter(t -> t.getPendingSettlement() != null).toList());
            when(userRepo.findById(any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(users.get(inv.<UUID>getArgument(0))));

            WalletAccountRepository accountRepo = mock(WalletAccountRepository.class);
            when(accountRepo.findByPlayerId(anyString())).thenAnswer(inv -> Optional.ofNullable(accounts.get(inv.<String>getArgument(0))));
            when(accountRepo.insert(any(WalletAccount.class))).thenAnswer(inv -> {
                WalletAccount a = inv.getArgument(0);
                accounts.put(a.getPlayerId(), a);
                return a;
            });
            when(accountRepo.save(any(WalletAccount.class))).thenAnswer(inv -> {
                WalletAccount a = inv.getArgument(0);
                accounts.put(a.getPlayerId(), a);
                return a;
            });

            WalletTransactionRepository txRepo = mock(WalletTransactionRepository.class);
            when(txRepo.findByIdempotencyKey(anyString())).thenAnswer(inv -> Optional.ofNullable(walletTxs.get(inv.<String>getArgument(0))));
            when(txRepo.existsByIdempotencyKey(anyString())).thenAnswer(inv -> walletTxs.containsKey(inv.<String>getArgument(0)));
            when(txRepo.insert(any(WalletTransaction.class))).thenAnswer(inv -> {
                WalletTransaction tx = inv.getArgument(0);
                CrashPoint cp = armedCrash.get();
                if (cp == CrashPoint.BEFORE_RAKE && tx.getIdempotencyKey().startsWith("RAKE_")) {
                    throw new IllegalStateException("Simulated crash BEFORE_RAKE");
                }
                if (cp == CrashPoint.BETWEEN_RAKE_AND_BOT_HOUSE && tx.getIdempotencyKey().startsWith("BOT_HOUSE_")) {
                    throw new IllegalStateException("Simulated crash BETWEEN_RAKE_AND_BOT_HOUSE");
                }
                walletTxs.put(tx.getIdempotencyKey(), tx);
                return tx;
            });

            StakeEscrowRepository escrowRepo = mock(StakeEscrowRepository.class);
            when(escrowRepo.insert(any(StakeEscrow.class))).thenAnswer(inv -> {
                StakeEscrow e = inv.getArgument(0);
                escrows.put(e.getId(), e);
                return e;
            });
            when(escrowRepo.save(any(StakeEscrow.class))).thenAnswer(inv -> {
                StakeEscrow e = inv.getArgument(0);
                escrows.put(e.getId(), e);
                return e;
            });
            when(escrowRepo.findById(anyString())).thenAnswer(inv -> Optional.ofNullable(escrows.get(inv.<String>getArgument(0))));
            when(escrowRepo.findByPlayerIdAndStatus(anyString(), anyString())).thenAnswer(inv ->
                    escrows.values().stream()
                            .filter(e -> inv.<String>getArgument(0).equals(e.getPlayerId()) && inv.<String>getArgument(1).equals(e.getStatus()))
                            .toList());

            OperatorSessionRepository sessionRepo = mock(OperatorSessionRepository.class);
            when(sessionRepo.findByPlayerId(anyString())).thenAnswer(inv -> Optional.ofNullable(sessions.get(inv.<String>getArgument(0))));

            OperatorTransferRepository transferRepo = mock(OperatorTransferRepository.class);
            when(transferRepo.findById(anyString())).thenAnswer(inv -> Optional.ofNullable(opTransfers.get(inv.<String>getArgument(0))));
            when(transferRepo.insert(any(OperatorTransfer.class))).thenAnswer(inv -> {
                OperatorTransfer t = inv.getArgument(0);
                opTransfers.put(t.getId(), t);
                return t;
            });
            when(transferRepo.save(any(OperatorTransfer.class))).thenAnswer(inv -> {
                OperatorTransfer t = inv.getArgument(0);
                opTransfers.put(t.getId(), t);
                return t;
            });

            OperationsWalletClient client = mock(OperationsWalletClient.class);
            AtomicInteger bal = new AtomicInteger(10_000);
            when(client.transfer(anyString(), anyString(), anyString(), any(BigDecimal.class), any(BigDecimal.class),
                    anyString(), anyString(), anyInt(), anyString())).thenAnswer(inv -> {
                String tranId = inv.getArgument(6);
                if (failCashOut.get() && tranId.startsWith("CASHOUT_")) {
                    throw new com.poker.exception.ApiException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "WALLET_UNAVAILABLE", "Simulated cashout failure");
                }
                if (armedCrash.get() == CrashPoint.BETWEEN_HISTORY_AND_CASHOUT && tranId.startsWith("CASHOUT_")) {
                    throw new IllegalStateException("Simulated crash BETWEEN_HISTORY_AND_CASHOUT");
                }
                if (tranId.startsWith("CASHOUT_")) {
                    sawCashOutInRun.set(true);
                }
                BigDecimal bet = inv.getArgument(3);
                BigDecimal win = inv.getArgument(4);
                return BigDecimal.valueOf(bal.addAndGet(win.intValue() - bet.intValue()));
            });

            PlayerHandHistoryRepository historyRepo = mock(PlayerHandHistoryRepository.class);
            when(historyRepo.save(any(PlayerHandHistory.class))).thenAnswer(inv -> {
                if (armedCrash.get() == CrashPoint.BETWEEN_BOT_HOUSE_AND_HISTORY) {
                    throw new IllegalStateException("Simulated crash BETWEEN_BOT_HOUSE_AND_HISTORY");
                }
                PlayerHandHistory doc = inv.getArgument(0);
                handHistories.put(doc.getId(), doc);
                return doc;
            });
            this.handHistoryService = new HandHistoryService(historyRepo);

            OperatorTransferService transferService = new OperatorTransferService(transferRepo, client, sessionRepo);
            this.walletService = new WalletService(accountRepo, txRepo, new WalletProperties(), sessionRepo, client, transferService);
            this.stakeEscrowService = new StakeEscrowService(escrowRepo, walletService);
            this.tableService = newServiceInstance();
        }

        void armCrash(CrashPoint cp) {
            sawCashOutInRun.set(false);
            armedCrash.set(cp);
        }

        void clearCrash() {
            armedCrash.set(null);
            sawCashOutInRun.set(false);
        }

        TableService newServiceInstance() {
            return new TableService(
                    tableRepo, userRepo, new TableProperties(), mock(ApplicationEventPublisher.class),
                    walletService, stakeEscrowService, handHistoryService);
        }
    }
}
