package com.poker.game.engine;

import com.poker.config.TableProperties;
import com.poker.config.WalletProperties;
import com.poker.dto.CreateTableRequest;
import com.poker.dto.GameActionRequest;
import com.poker.dto.JoinTableRequest;
import com.poker.dto.TableDetailResponse;
import com.poker.entity.PokerTable;
import com.poker.entity.User;
import com.poker.exception.ApiException;
import com.poker.game.model.Card;
import com.poker.game.variants.PineappleVariant;
import com.poker.game.variants.TexasHoldemVariant;
import com.poker.history.HandHistoryService;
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
import com.poker.tournament.service.TournamentGameplayService;
import com.poker.wallet.StakeEscrow;
import com.poker.wallet.StakeEscrowRepository;
import com.poker.wallet.StakeEscrowService;
import com.poker.wallet.WalletAccount;
import com.poker.wallet.WalletAccountRepository;
import com.poker.wallet.WalletService;
import com.poker.wallet.WalletTransaction;
import com.poker.wallet.WalletTransactionRepository;
import com.poker.websocket.GameBroadcaster;
import com.poker.websocket.GameSessionEventListener;
import com.poker.websocket.GameSessionRegistry;
import com.poker.websocket.GameSocketConnections;
import com.poker.websocket.GameWsController;
import com.poker.websocket.WsEventType;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;

import java.math.BigDecimal;
import java.security.Principal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class Step3TimeoutAndReconnectTest {

    @Test
    void checkA_oneSeatedPlayerAndOneWaitingNewJoiner_tableStillStarts() {
        TableConfig cfg = new TableConfig(10, 20, 1000, 6);
        TexasHoldemEngine engine = new TexasHoldemEngine("check-a", cfg, new TexasHoldemVariant());
        engine.sitPlayer("p0", "P0", 0, 1000);
        engine.sitPlayer("p1", "P1", 1, 1000);
        engine.startHand();
        engine.apply(PlayerAction.fold(engine.state().currentPlayer().getPlayerId()));
        engine.leaveSeat("p1");

        // Now 1 seated player (p0) and 1 new joiner (p2, waitingForBigBlind=true)
        engine.sitPlayer("p2", "P2", 2, 1000);
        assertTrue(engine.state().player("p2").isWaitingForBigBlind());

        // Table must still start and deal both in instead of getting stuck
        engine.startHand();
        assertEquals(2, engine.state().player("p0").getHoleCards().size());
        assertEquals(2, engine.state().player("p2").getHoleCards().size());
        assertFalse(engine.state().player("p2").isWaitingForBigBlind());
    }

    @Test
    void checkB_tournamentRestoredLateOrMovedPlayer_neverWaitsForBigBlind() {
        TableConfig cfg = new TableConfig(10, 20, 1500, 6);
        TexasHoldemEngine engine = new TexasHoldemEngine("check-b-tourn", cfg, new TexasHoldemVariant());
        engine.restoreSeat("p0", "P0", 0, 1500);
        engine.restoreSeat("p2", "P2", 2, 1500);
        engine.restoreSeat("p3", "P3", 3, 1500);
        engine.restoreHandBoundary(1, 0, 3);

        // Moved/late-entered tournament player placed at seat 1 via restoreSeat
        engine.restoreSeat("p1", "P1", 1, 1500);
        assertFalse(engine.state().player("p1").isWaitingForBigBlind());
        engine.startHand();
        assertEquals(2, engine.state().player("p1").getHoleCards().size());
    }

    @Test
    void oneExtra30sPerHandForDisconnectedPlayer_thenCheckOrFold() throws Exception {
        var harness = new TableHarness();
        TableDetailResponse created = harness.tableService.createTable(
                harness.p1.getId(),
                new CreateTableRequest("Disconnect Grace", "TEXAS_HOLDEM", 10, 20, 6, 1000, false));
        UUID tableId = created.id();
        harness.tableService.joinTable(tableId, harness.p1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(tableId, harness.p2.getId(), new JoinTableRequest(1));
        harness.tableService.startTable(tableId, harness.p1.getId());

        var snap = harness.tableService.engineSnapshot(tableId);
        UUID actorId = UUID.fromString(snap.state().currentPlayer().getPlayerId());
        Instant baseDeadline = harness.tableService.turnDeadline(tableId).orElseThrow();

        // Disconnecting during turn grants +30s once for this hand
        harness.tableService.markConnected(tableId, actorId, false);
        Instant graceDeadline = harness.tableService.turnDeadline(tableId).orElseThrow();
        long deltaMs = graceDeadline.toEpochMilli() - baseDeadline.toEpochMilli();
        assertTrue(deltaMs >= 29_500L && deltaMs <= 30_500L, "Expected +30s grace, got " + deltaMs);
        assertTrue(snap.state().player(actorId.toString()).isDisconnectGraceUsedThisHand());

        // Calling on preflop advances to flop; same disconnected player must NOT get another +30s on flop
        harness.tableService.applyAction(tableId, actorId, new GameActionRequest("CALL", null, null, "c1"));
        UUID otherId = actorId.equals(harness.p1.getId()) ? harness.p2.getId() : harness.p1.getId();
        harness.tableService.applyAction(tableId, otherId, new GameActionRequest("CHECK", null, null, "chk1"));
        // On flop, if actorId acts first, disconnectGraceUsedThisHand is already true so no second +30s
        if (harness.tableService.engineSnapshot(tableId).state().currentPlayer().getPlayerId().equals(actorId.toString())) {
            Instant flopDeadline = harness.tableService.turnDeadline(tableId).orElseThrow();
            long remainingMs = flopDeadline.toEpochMilli() - Instant.now().toEpochMilli();
            assertTrue(remainingMs <= 35_000L, "Must not grant a second +30s grace in the same hand");
        }
    }

    @Test
    void pineappleTimeoutDiscardsLastCardDealt() {
        var harness = new TableHarness();
        TableDetailResponse created = harness.tableService.createTable(
                harness.p1.getId(),
                new CreateTableRequest("Pineapple Timeout", "PINEAPPLE", 10, 20, 6, 1000, false));
        UUID tableId = created.id();
        harness.tableService.joinTable(tableId, harness.p1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(tableId, harness.p2.getId(), new JoinTableRequest(1));
        harness.tableService.startTable(tableId, harness.p1.getId());

        var engine = harness.tableService.engineSnapshot(tableId);
        assertEquals(GameStatus.DISCARD, engine.state().getStatus());
        String actorId = engine.state().currentPlayer().getPlayerId();
        List<Card> beforeCards = List.copyOf(engine.state().player(actorId).getHoleCards());
        assertEquals(3, beforeCards.size());

        // Expire turn timer and enforce timeout
        forceTurnExpired(harness.tableService, tableId);
        assertTrue(harness.tableService.enforceTurnTimeout(tableId));

        List<Card> afterCards = engine.state().player(actorId).getHoleCards();
        assertEquals(2, afterCards.size());
        // Last card dealt (index 2) was discarded; indices 0 and 1 remain
        assertEquals(beforeCards.get(0), afterCards.get(0));
        assertEquals(beforeCards.get(1), afterCards.get(1));
    }

    @Test
    void newestDeviceBecomesActive_oldDeviceCannotActOrSeeCards() {
        GameSessionRegistry registry = new GameSessionRegistry();
        TableService mockTableService = mock(TableService.class);
        GameBroadcaster mockBroadcaster = mock(GameBroadcaster.class);
        TournamentGameplayService mockTournament = mock(TournamentGameplayService.class);
        GameSocketConnections connections = mock(GameSocketConnections.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);

        UUID tableId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        GameSessionEventListener listener = new GameSessionEventListener(
                registry, mockTableService, mockBroadcaster, publisher, mockTournament, connections);
        GameWsController wsController = new GameWsController(
                mockTableService, mockBroadcaster, mockTournament, registry);

        // Device 1 subscribes
        String oldReplaced = registry.subscribe("sess-1", userId, tableId);
        assertEquals(null, oldReplaced);
        assertTrue(registry.isActiveSession("sess-1", userId, tableId));

        // Device 2 subscribes -> sess-1 is replaced
        String replaced = registry.subscribe("sess-2", userId, tableId);
        assertEquals("sess-1", replaced);
        assertFalse(registry.isActiveSession("sess-1", userId, tableId));
        assertTrue(registry.isActiveSession("sess-2", userId, tableId));

        // Old session trying to act via WS is rejected with DEVICE_REPLACED
        StompHeaderAccessor oldAccessor = StompHeaderAccessor.create(org.springframework.messaging.simp.stomp.StompCommand.SEND);
        oldAccessor.setSessionId("sess-1");
        Principal principal = () -> userId.toString();
        wsController.action(tableId, new GameActionRequest("FOLD", null, null, "r1"), principal, oldAccessor);
        verify(mockTableService, never()).applyAction(any(), any(), any());
        verify(mockBroadcaster).sendError(eq(tableId), eq(userId), eq("DEVICE_REPLACED"), anyString());

        // REST state & action check with X-Device-Id: dev-2 claims over dev-1;
        // missing, old, or invented X-Device-Id must be rejected with DEVICE_REPLACED
        var harness = new TableHarness();
        UUID realTable = harness.tableService.createTable(
                harness.p1.getId(), new CreateTableRequest("Device Check", "TEXAS_HOLDEM", 10, 20, 6, 1000, false)).id();
        harness.tableService.joinTable(realTable, harness.p1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(realTable, harness.p2.getId(), new JoinTableRequest(1));
        harness.tableService.startTable(realTable, harness.p1.getId());

        harness.tableService.claimDevice(realTable, harness.p1.getId(), "dev-1");
        assertNotNull(harness.tableService.getState(realTable, harness.p1.getId(), "dev-1"));

        harness.tableService.claimDevice(realTable, harness.p1.getId(), "dev-2");
        assertNotNull(harness.tableService.getState(realTable, harness.p1.getId(), "dev-2"));

        for (String badDevice : new String[]{null, "", "dev-1", "invented-device-999"}) {
            ApiException stateEx = assertThrows(ApiException.class,
                    () -> harness.tableService.getState(realTable, harness.p1.getId(), badDevice));
            assertEquals("DEVICE_REPLACED", stateEx.getCode());

            ApiException actEx = assertThrows(ApiException.class,
                    () -> harness.tableService.applyAction(realTable, harness.p1.getId(),
                            new GameActionRequest("FOLD", null, null, "bad-" + badDevice), badDevice));
            assertEquals("DEVICE_REPLACED", actEx.getCode());
        }

        // Auto-reconnect / refresh on Device A (dev-1) must NOT steal control back from Device B (dev-2)
        assertThrows(ApiException.class, () -> harness.tableService.assertActiveDevice(realTable, harness.p1.getId(), "dev-1"));
        assertNotNull(harness.tableService.getState(realTable, harness.p1.getId(), "dev-2"));

        // Server restart: activeDevices persisted on PokerTable -> missing, old, or invented X-Device-Id STILL rejected
        PokerTable persisted = harness.tables.get(realTable);
        persisted.setOwnerLeaseUntil(Instant.now().minusSeconds(5));
        TableService restarted = harness.newServiceInstance();
        for (String badDevice : new String[]{null, "", "dev-1", "invented-after-restart"}) {
            ApiException stateEx = assertThrows(ApiException.class,
                    () -> restarted.getState(realTable, harness.p1.getId(), badDevice));
            assertEquals("DEVICE_REPLACED", stateEx.getCode());

            ApiException actEx = assertThrows(ApiException.class,
                    () -> restarted.applyAction(realTable, harness.p1.getId(),
                            new GameActionRequest("FOLD", null, null, "restart-bad-" + badDevice), badDevice));
            assertEquals("DEVICE_REPLACED", actEx.getCode());
        }
        assertNotNull(restarted.getState(realTable, harness.p1.getId(), "dev-2"));
    }

    @Test
    void checkA_firstDeviceClaimsOnFirstAccess_checkB_reopenedTabReclaimsMidHand() {
        var harness = new TableHarness();
        UUID tableId = harness.tableService.createTable(
                harness.p1.getId(), new CreateTableRequest("First Claim", "TEXAS_HOLDEM", 10, 20, 6, 1000, false)).id();
        harness.tableService.joinTable(tableId, harness.p1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(tableId, harness.p2.getId(), new JoinTableRequest(1));
        harness.tableService.startTable(tableId, harness.p1.getId());

        // Check A: First device reading state claims ownership immediately; a second device cannot read or act
        assertNotNull(harness.tableService.getState(tableId, harness.p1.getId(), "tab-1"));
        assertEquals("DEVICE_REPLACED", assertThrows(ApiException.class,
                () -> harness.tableService.getState(tableId, harness.p1.getId(), "tab-2")).getCode());
        assertEquals("DEVICE_REPLACED", assertThrows(ApiException.class,
                () -> harness.tableService.applyAction(tableId, harness.p1.getId(),
                        new GameActionRequest("FOLD", null, null, "f-tab2"), "tab-2")).getCode());

        // Check B: User closes tab-1 and reopens tab-2 mid-hand, clicks "Play on this device" (claimDevice),
        // and immediately gets full state and can act
        harness.tableService.claimDevice(tableId, harness.p1.getId(), "tab-2");
        var state = harness.tableService.getState(tableId, harness.p1.getId(), "tab-2");
        assertNotNull(state);
        assertEquals(GameStatus.PRE_FLOP.name(), state.status());
        // tab-1 is now locked out
        assertEquals("DEVICE_REPLACED", assertThrows(ApiException.class,
                () -> harness.tableService.getState(tableId, harness.p1.getId(), "tab-1")).getCode());
    }

    @Test
    void twoConsecutiveTimeoutsSitOut_after5MinutesEvictedAndCashedOutOnce_sitInWaitsForBB() {
        var harness = new TableHarness();
        UUID tableId = harness.tableService.createTable(
                harness.p1.getId(), new CreateTableRequest("SitOut Evict", "TEXAS_HOLDEM", 10, 20, 6, 1000, false)).id();
        harness.tableService.joinTable(tableId, harness.p1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(tableId, harness.p2.getId(), new JoinTableRequest(1));
        harness.tableService.joinTable(tableId, harness.p3.getId(), new JoinTableRequest(2));
        harness.tableService.startTable(tableId, harness.p1.getId());

        // Timeout 1 on first actor
        UUID timedOutUser = UUID.fromString(harness.tableService.engineSnapshot(tableId).state().currentPlayer().getPlayerId());
        forceTurnExpired(harness.tableService, tableId);
        assertTrue(harness.tableService.enforceTurnTimeout(tableId));
        assertFalse(harness.tableService.engineSnapshot(tableId).state().player(timedOutUser.toString()).isSittingOut());

        // Finish hand 1 and start hand 2
        while (harness.tableService.engineSnapshot(tableId).state().getStatus() != GameStatus.NEXT_HAND) {
            var st = harness.tableService.engineSnapshot(tableId).state();
            harness.tableService.applyAction(tableId, UUID.fromString(st.currentPlayer().getPlayerId()),
                    new GameActionRequest("FOLD", null, null, UUID.randomUUID().toString()));
        }
        assertTrue(harness.tableService.maybeStartNextHand(tableId));

        // Force timeout 2 on the same player in hand 2
        while (!harness.tableService.engineSnapshot(tableId).state().currentPlayer().getPlayerId().equals(timedOutUser.toString())) {
            var st = harness.tableService.engineSnapshot(tableId).state();
            harness.tableService.applyAction(tableId, UUID.fromString(st.currentPlayer().getPlayerId()),
                    new GameActionRequest("CALL", null, null, UUID.randomUUID().toString()));
        }
        forceTurnExpired(harness.tableService, tableId);
        assertTrue(harness.tableService.enforceTurnTimeout(tableId));
        assertTrue(harness.tableService.engineSnapshot(tableId).state().player(timedOutUser.toString()).isSittingOut());

        // sitIn sets waitingForBigBlind so returning player posts BB or waits
        harness.tableService.sitIn(tableId, timedOutUser);
        assertFalse(harness.tableService.engineSnapshot(tableId).state().player(timedOutUser.toString()).isSittingOut());
        assertTrue(harness.tableService.engineSnapshot(tableId).state().player(timedOutUser.toString()).isWaitingForBigBlind());

        // Re-mark sittingOut 6 minutes ago and run 5-minute eviction -> removed & cashed out once
        PlayerState ps = harness.tableService.engineSnapshot(tableId).state().player(timedOutUser.toString());
        ps.setSittingOut(true);
        ps.setSitOutSince(Instant.now().minusSeconds(360));
        harness.tableService.evictTimedOutSitOutPlayers(Instant.now());

        assertTrue(harness.tables.get(tableId).getPlayers().stream().noneMatch(p -> timedOutUser.equals(p.getUserId())));
        long cashOuts = harness.opTransfers.values().stream()
                .filter(t -> timedOutUser.toString().equals(t.getPlayerId()) && "win".equals(t.getGameType()))
                .count();
        assertEquals(1, cashOuts);
    }

    @Test
    void allInPlayerWhoDisconnectsStaysInUntilShowdown_andRestartDoesNotFoldPlayers() {
        var harness = new TableHarness();
        UUID tableId = harness.tableService.createTable(
                harness.p1.getId(), new CreateTableRequest("AllIn Disconnect", "TEXAS_HOLDEM", 10, 20, 6, 1000, false)).id();
        harness.tableService.joinTable(tableId, harness.p1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(tableId, harness.p2.getId(), new JoinTableRequest(1));
        harness.tableService.startTable(tableId, harness.p1.getId());

        String first = harness.tableService.engineSnapshot(tableId).state().currentPlayer().getPlayerId();
        if (first.equals(harness.p2.getId().toString())) {
            harness.tableService.applyAction(tableId, harness.p2.getId(), new GameActionRequest("CALL", null, null, "c1"));
        }
        harness.tableService.applyAction(tableId, harness.p1.getId(), new GameActionRequest("ALL_IN", null, null, "a1"));
        harness.tableService.markConnected(tableId, harness.p1.getId(), false);
        assertFalse(harness.tableService.engineSnapshot(tableId).state().player(harness.p1.getId().toString()).isFolded());

        harness.tableService.applyAction(tableId, harness.p2.getId(), new GameActionRequest("CALL", null, null, "c2"));
        var done = harness.tableService.engineSnapshot(tableId).state();
        assertEquals(GameStatus.NEXT_HAND, done.getStatus());
        assertFalse(done.player(harness.p1.getId().toString()).isFolded());

        // Server restart before anyone reconnects: players remain seated and not folded
        PokerTable persisted = harness.tables.get(tableId);
        persisted.setOwnerLeaseUntil(Instant.now().minusSeconds(5));
        TableService restarted = harness.newServiceInstance();
        var afterRestart = restarted.engineSnapshot(tableId).state();
        assertEquals(2, afterRestart.getPlayers().size());
        assertFalse(afterRestart.player(harness.p1.getId().toString()).isFolded());
        assertFalse(afterRestart.player(harness.p2.getId().toString()).isFolded());
    }

    private static void forceTurnExpired(TableService tableService, UUID tableId) {
        try {
            var field = TableService.class.getDeclaredField("turnTimers");
            field.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<UUID, Object> map = (Map<UUID, Object>) field.get(tableService);
            Object current = map.get(tableId);
            if (current != null) {
                var sigField = current.getClass().getDeclaredMethod("signature");
                var handField = current.getClass().getDeclaredMethod("handNumber");
                sigField.setAccessible(true);
                handField.setAccessible(true);
                String sig = (String) sigField.invoke(current);
                int hand = (int) handField.invoke(current);
                var ctor = current.getClass().getDeclaredConstructors()[0];
                ctor.setAccessible(true);
                map.put(tableId, ctor.newInstance(sig, hand, Instant.now().minusSeconds(5)));
            }
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    private static final class TableHarness {
        final Map<UUID, PokerTable> tables = new ConcurrentHashMap<>();
        final Map<UUID, User> users = new ConcurrentHashMap<>();
        final Map<String, WalletAccount> accounts = new ConcurrentHashMap<>();
        final Map<String, WalletTransaction> walletTxs = new ConcurrentHashMap<>();
        final Map<String, StakeEscrow> escrows = new ConcurrentHashMap<>();
        final Map<String, OperatorSession> sessions = new ConcurrentHashMap<>();
        final Map<String, OperatorTransfer> opTransfers = new ConcurrentHashMap<>();
        final PokerTableRepository tableRepo = mock(PokerTableRepository.class);
        final UserRepository userRepo = mock(UserRepository.class);
        final HandHistoryService handHistoryService;
        final WalletService walletService;
        final StakeEscrowService stakeEscrowService;
        final TableService tableService;
        final User p1 = new User(UUID.randomUUID(), "alice_op", "alice@poker.local", "hash");
        final User p2 = new User(UUID.randomUUID(), "bob_op", "bob@poker.local", "hash");
        final User p3 = new User(UUID.randomUUID(), "carol_op", "carol@poker.local", "hash");

        TableHarness() {
            users.put(p1.getId(), p1);
            users.put(p2.getId(), p2);
            users.put(p3.getId(), p3);
            sessions.put(p1.getId().toString(), new OperatorSession(p1.getId().toString(), "tok-1", "PARTNER", "1001", "INR"));
            sessions.put(p2.getId().toString(), new OperatorSession(p2.getId().toString(), "tok-2", "PARTNER", "1001", "INR"));
            sessions.put(p3.getId().toString(), new OperatorSession(p3.getId().toString(), "tok-3", "PARTNER", "1001", "INR"));

            when(tableRepo.save(any(PokerTable.class))).thenAnswer(inv -> {
                PokerTable t = inv.getArgument(0);
                t.ensureId();
                tables.put(t.getId(), t);
                return t;
            });
            when(tableRepo.findById(any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(tables.get(inv.<UUID>getArgument(0))));
            when(tableRepo.findAllByOrderByCreatedAtDesc()).thenAnswer(inv -> new ArrayList<>(tables.values()));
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
                BigDecimal bet = inv.getArgument(3);
                BigDecimal win = inv.getArgument(4);
                return BigDecimal.valueOf(bal.addAndGet(win.intValue() - bet.intValue()));
            });

            this.handHistoryService = new HandHistoryService(mock(PlayerHandHistoryRepository.class));
            OperatorTransferService transferService = new OperatorTransferService(transferRepo, client, sessionRepo);
            this.walletService = new WalletService(accountRepo, txRepo, new WalletProperties(), sessionRepo, client, transferService);
            this.stakeEscrowService = new StakeEscrowService(escrowRepo, walletService);
            this.tableService = newServiceInstance();
        }

        TableService newServiceInstance() {
            return new TableService(
                    tableRepo, userRepo, new TableProperties(), mock(ApplicationEventPublisher.class),
                    walletService, stakeEscrowService, handHistoryService);
        }
    }
}
