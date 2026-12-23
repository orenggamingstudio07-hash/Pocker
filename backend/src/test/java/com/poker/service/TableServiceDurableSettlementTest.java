package com.poker.service;

import com.poker.config.TableProperties;
import com.poker.config.WalletProperties;
import com.poker.dto.CreateTableRequest;
import com.poker.dto.GameActionRequest;
import com.poker.dto.JoinTableRequest;
import com.poker.dto.RoomPreviewResponse;
import com.poker.dto.TableDetailResponse;
import com.poker.dto.TableStateResponse;
import com.poker.dto.TableSummaryResponse;
import com.poker.entity.PokerTable;
import com.poker.entity.TableStatus;
import com.poker.entity.User;
import com.poker.exception.ApiException;
import com.poker.exception.ErrorCodes;
import com.poker.exception.InvalidGameActionException;
import com.poker.game.engine.GameStatus;
import com.poker.game.engine.PlayerState;
import com.poker.game.engine.TexasHoldemEngine;
import com.poker.operations.OperationsWalletClient;
import com.poker.operations.OperatorSession;
import com.poker.operations.OperatorSessionRepository;
import com.poker.operations.OperatorTransfer;
import com.poker.operations.OperatorTransferRepository;
import com.poker.operations.OperatorTransferService;
import com.poker.repository.PokerTableRepository;
import com.poker.repository.UserRepository;
import com.poker.wallet.StakeEscrow;
import com.poker.wallet.StakeEscrowRepository;
import com.poker.wallet.StakeEscrowService;
import com.poker.wallet.WalletAccount;
import com.poker.wallet.WalletAccountRepository;
import com.poker.wallet.WalletService;
import com.poker.wallet.WalletTransaction;
import com.poker.wallet.WalletTransactionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TableServiceDurableSettlementTest {

    private final Map<UUID, PokerTable> tables = new ConcurrentHashMap<>();
    private final Map<UUID, User> users = new ConcurrentHashMap<>();
    private final Map<String, WalletAccount> accounts = new ConcurrentHashMap<>();
    private final Map<String, WalletTransaction> walletTxs = new ConcurrentHashMap<>();
    private final Map<String, StakeEscrow> escrows = new ConcurrentHashMap<>();
    private final Map<String, OperatorSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, OperatorTransfer> opTransfers = new ConcurrentHashMap<>();

    private OperationsWalletClient operationsWalletClient;
    private OperatorTransferService operatorTransferService;
    private WalletService walletService;
    private StakeEscrowService stakeEscrowService;
    private TableService tableService;

    private User player1;
    private User player2;

    @BeforeEach
    void setUp() {
        tables.clear();
        users.clear();
        accounts.clear();
        walletTxs.clear();
        escrows.clear();
        sessions.clear();
        opTransfers.clear();

        PokerTableRepository tableRepo = mock(PokerTableRepository.class);
        when(tableRepo.save(any(PokerTable.class))).thenAnswer(inv -> {
            PokerTable t = inv.getArgument(0);
            t.ensureId();
            tables.put(t.getId(), t);
            return t;
        });
        doAnswer(inv -> {
            PokerTable t = inv.getArgument(0);
            tables.remove(t.getId());
            return null;
        }).when(tableRepo).delete(any(PokerTable.class));
        when(tableRepo.findById(any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(tables.get(inv.<UUID>getArgument(0))));
        when(tableRepo.findAllByOrderByCreatedAtDesc()).thenAnswer(inv -> new ArrayList<>(tables.values()));
        when(tableRepo.findCashTablesByPlayersUserId(any(UUID.class))).thenAnswer(inv -> {
            UUID uid = inv.getArgument(0);
            return tables.values().stream()
                    .filter(t -> !t.isTournament() && t.getPlayers().stream().anyMatch(p -> uid.equals(p.getUserId())))
                    .toList();
        });
        when(tableRepo.findByRoomCodeIgnoreCase(anyString())).thenAnswer(inv -> {
            String code = inv.getArgument(0);
            return tables.values().stream().filter(t -> code.equalsIgnoreCase(t.getRoomCode())).findFirst();
        });
        when(tableRepo.existsByRoomCodeIgnoreCase(anyString())).thenReturn(false);

        UserRepository userRepo = mock(UserRepository.class);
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
        when(txRepo.save(any(WalletTransaction.class))).thenAnswer(inv -> {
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
        when(escrowRepo.findByIdAndStatus(anyString(), anyString())).thenAnswer(inv -> {
            StakeEscrow e = escrows.get(inv.<String>getArgument(0));
            return (e != null && inv.<String>getArgument(1).equals(e.getStatus())) ? Optional.of(e) : Optional.empty();
        });
        when(escrowRepo.findByPlayerIdAndStatus(anyString(), anyString())).thenAnswer(inv -> {
            String pid = inv.getArgument(0);
            String st = inv.getArgument(1);
            return escrows.values().stream().filter(e -> pid.equals(e.getPlayerId()) && st.equals(e.getStatus())).toList();
        });
        when(escrowRepo.findByTableIdAndStatus(anyString(), anyString())).thenAnswer(inv -> {
            String tid = inv.getArgument(0);
            String st = inv.getArgument(1);
            return escrows.values().stream().filter(e -> tid.equals(e.getTableId()) && st.equals(e.getStatus())).toList();
        });
        when(escrowRepo.findByStatus(anyString())).thenAnswer(inv -> {
            String st = inv.getArgument(0);
            return escrows.values().stream().filter(e -> st.equals(e.getStatus())).toList();
        });

        OperatorSessionRepository sessionRepo = mock(OperatorSessionRepository.class);
        when(sessionRepo.findByPlayerId(anyString())).thenAnswer(inv -> Optional.ofNullable(sessions.get(inv.<String>getArgument(0))));
        when(sessionRepo.save(any(OperatorSession.class))).thenAnswer(inv -> {
            OperatorSession s = inv.getArgument(0);
            sessions.put(s.getPlayerId(), s);
            return s;
        });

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
        when(transferRepo.findByPlayerIdAndStateOrderByCreatedAtAsc(anyString(), any(), any(Pageable.class)))
                .thenAnswer(inv -> {
                    String pid = inv.getArgument(0);
                    OperatorTransfer.State st = inv.getArgument(1);
                    return opTransfers.values().stream()
                            .filter(t -> pid.equals(t.getPlayerId()) && t.getState() == st)
                            .toList();
                });

        operationsWalletClient = mock(OperationsWalletClient.class);
        operatorTransferService = new OperatorTransferService(transferRepo, operationsWalletClient, sessionRepo);
        walletService = new WalletService(accountRepo, txRepo, new WalletProperties(), sessionRepo, operationsWalletClient, operatorTransferService);
        stakeEscrowService = new StakeEscrowService(escrowRepo, walletService);

        TableProperties tableProps = new TableProperties();
        tableProps.setSmallBlind(10);
        tableProps.setBigBlind(20);
        tableProps.setStartingChips(200);
        tableProps.setMaxPlayers(6);
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        tableService = new TableService(tableRepo, userRepo, tableProps, events, walletService, stakeEscrowService);

        player1 = new User(UUID.randomUUID(), "alice", "alice@operator.local", "hash");
        player2 = new User(UUID.randomUUID(), "bob", "bob@operator.local", "hash");
        users.put(player1.getId(), player1);
        users.put(player2.getId(), player2);

        sessions.put(player1.getId().toString(), new OperatorSession(
                player1.getId().toString(), "tok-alice", "DPBOSS", "42", "POKER_HOLDEM",
                "alice", "ext-alice", "INR", "en", null, null));
        sessions.put(player2.getId().toString(), new OperatorSession(
                player2.getId().toString(), "tok-bob", "DPBOSS", "42", "POKER_HOLDEM",
                "bob", "ext-bob", "INR", "en", null, null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"TEXAS_HOLDEM", "OMAHA", "PINEAPPLE", "FIVE_CARD_DRAW", "RAZZ"})
    void holdsFoldWinAndSeatExitUntilWalletConfirmsThenRetriesSameCashOutTranId(String variant) {
        AtomicBoolean failCashout = new AtomicBoolean(true);
        List<String> cashoutTranIds = new ArrayList<>();
        when(operationsWalletClient.transfer(
                anyString(), anyString(), anyString(), any(), any(), anyString(), anyString(), anyInt(), anyString()))
                .thenAnswer(inv -> {
                    String tranId = inv.getArgument(6);
                    if (tranId.startsWith("CASHOUT_")) {
                        cashoutTranIds.add(tranId);
                        if (failCashout.get()) {
                            throw new ApiException(HttpStatus.BAD_GATEWAY, ErrorCodes.WALLET_UNAVAILABLE, "gateway down");
                        }
                    }
                    return new BigDecimal("1000");
                });

        TableDetailResponse created = tableService.createTable(
                player1.getId(),
                new CreateTableRequest("Table " + variant, variant, 10, 20, 6, 200, false));
        UUID tableId = created.id();

        tableService.joinTable(tableId, player1.getId(), new JoinTableRequest(0));
        tableService.joinTable(tableId, player2.getId(), new JoinTableRequest(1));
        tableService.startTable(tableId, player1.getId());

        TexasHoldemEngine beforeLeave = tableService.engineSnapshot(tableId);
        GameStatus activeStatus = beforeLeave.state().getStatus();
        assertNotEquals(GameStatus.WAITING, activeStatus);
        assertNotEquals(GameStatus.PLAYER_WON_BY_FOLD, activeStatus);

        UUID seatId = tables.get(tableId).getPlayers().stream()
                .filter(p -> player1.getId().equals(p.getUserId()))
                .findFirst().orElseThrow().getId();
        String expectedCashoutTranId = "CASHOUT_" + tableId + "_" + seatId;

        ApiException leaveError = assertThrows(ApiException.class, () -> tableService.leaveTable(tableId, player1.getId()));
        assertEquals(ErrorCodes.WALLET_UNAVAILABLE, leaveError.getCode());

        // Seat removal and fold-win state transition must be rolled back until wallet confirmation arrives
        assertEquals(2, tables.get(tableId).getPlayers().size());
        assertEquals(activeStatus, tableService.engineSnapshot(tableId).state().getStatus());
        assertEquals(OperatorTransfer.State.PENDING, opTransfers.get(expectedCashoutTranId).getState());

        // Now allow wallet confirmation and retry leaving -> must reuse exact same CASHOUT tranid
        failCashout.set(false);
        TableDetailResponse left = tableService.leaveTable(tableId, player1.getId());
        assertEquals(1, left.players().size());
        assertEquals(1, tables.get(tableId).getPlayers().size());
        assertEquals(OperatorTransfer.State.CONFIRMED, opTransfers.get(expectedCashoutTranId).getState());
        assertEquals(List.of(expectedCashoutTranId, expectedCashoutTranId), cashoutTranIds);
    }

    @ParameterizedTest
    @ValueSource(strings = {"TEXAS_HOLDEM", "OMAHA", "PINEAPPLE", "FIVE_CARD_DRAW", "RAZZ"})
    void blocksBettingActionsOnExpiredOperatorSessionWhileAllowingFold(String variant) {
        when(operationsWalletClient.transfer(
                anyString(), anyString(), anyString(), any(), any(), anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(new BigDecimal("1000"));

        UUID tableId = tableService.createTable(
                player1.getId(),
                new CreateTableRequest("Blocked " + variant, variant, 10, 20, 6, 200, false)).id();
        tableService.joinTable(tableId, player1.getId(), new JoinTableRequest(0));
        tableService.joinTable(tableId, player2.getId(), new JoinTableRequest(1));
        TableStateResponse started = tableService.startTable(tableId, player1.getId());
        int discSeq = 0;
        while (tableService.engineSnapshot(tableId).state().isDiscardActive()) {
            var st = tableService.engineSnapshot(tableId).state();
            PlayerState discardActor = st.currentPlayer();
            started = tableService.applyAction(
                    tableId,
                    UUID.fromString(discardActor.getPlayerId()),
                    new GameActionRequest("DISCARD", null, List.of(0), "disc-" + (++discSeq), st.getActionVersion()));
        }

        PlayerState current = tableService.engineSnapshot(tableId).state().currentPlayer();
        UUID actingUserId = UUID.fromString(current.getPlayerId());
        int actingBeforeChips = current.getChipStack();

        sessions.get(actingUserId.toString()).blockWagering();

        // Any wagering action (CALL/BET/RAISE/ALL_IN) must be rejected with OPERATOR_SESSION_EXPIRED and leave state intact
        var legal = started.legalActions().actions();
        String attemptedAction = legal.contains("CALL") ? "CALL"
                : legal.contains("RAISE") ? "RAISE"
                : legal.contains("BET") ? "BET" : "ALL_IN";
        Integer attemptedAmount = ("RAISE".equals(attemptedAction) || "BET".equals(attemptedAction))
                ? started.legalActions().minBetOrRaiseTo()
                : null;

        long v1 = tableService.engineSnapshot(tableId).state().getActionVersion();
        ApiException blocked = assertThrows(ApiException.class, () -> tableService.applyAction(
                tableId,
                actingUserId,
                new GameActionRequest(attemptedAction, attemptedAmount, null, "req-1", v1)));
        assertEquals(HttpStatus.UNAUTHORIZED, blocked.getStatus());
        assertEquals("OPERATOR_SESSION_EXPIRED", blocked.getCode());
        assertEquals(actingBeforeChips, tableService.engineSnapshot(tableId).state().player(actingUserId.toString()).getChipStack());

        // Folding remains allowed so an expired seat cannot stall or deadlock the table
        long v2 = tableService.engineSnapshot(tableId).state().getActionVersion();
        TableStateResponse folded = tableService.applyAction(
                tableId, actingUserId, new GameActionRequest("FOLD", null, null, "req-fold", v2));
        assertTrue(folded.players().stream().anyMatch(p -> p.playerId().equals(actingUserId) && p.folded()));
    }

    @Test
    void holdsNextHandUntilRebuyWalletConfirmsAndRetriesSameRebuyTranId() {
        AtomicBoolean failRebuy = new AtomicBoolean(true);
        List<String> rebuyTranIds = new ArrayList<>();
        when(operationsWalletClient.transfer(
                anyString(), anyString(), anyString(), any(), any(), anyString(), anyString(), anyInt(), anyString()))
                .thenAnswer(inv -> {
                    String tranId = inv.getArgument(6);
                    if (tranId.startsWith("REBUY_")) {
                        rebuyTranIds.add(tranId);
                        if (failRebuy.get()) {
                            throw new ApiException(HttpStatus.BAD_GATEWAY, ErrorCodes.WALLET_UNAVAILABLE, "rebuy pending");
                        }
                    }
                    return new BigDecimal("1000");
                });

        UUID tableId = tableService.createTable(
                player1.getId(),
                new CreateTableRequest("Rebuy Holdem", "TEXAS_HOLDEM", 10, 20, 6, 200, false)).id();
        tableService.joinTable(tableId, player1.getId(), new JoinTableRequest(0));
        tableService.joinTable(tableId, player2.getId(), new JoinTableRequest(1));
        tableService.startTable(tableId, player1.getId());

        // Drive an all-in showdown until one player reaches 0 chips (max 5 hands in case of exact split pot)
        for (int attempt = 0; attempt < 5; attempt++) {
            TexasHoldemEngine eng = tableService.engineSnapshot(tableId);
            if (eng.state().getStatus() == GameStatus.NEXT_HAND) {
                if (eng.state().getPlayers().stream().anyMatch(p -> p.getChipStack() == 0)) {
                    break;
                }
                assertTrue(tableService.maybeStartNextHand(tableId));
                eng = tableService.engineSnapshot(tableId);
            }
            UUID firstActor = UUID.fromString(eng.state().currentPlayer().getPlayerId());
            tableService.applyAction(tableId, firstActor, new GameActionRequest("ALL_IN", null, null, "allin-" + attempt, eng.state().getActionVersion()));
            eng = tableService.engineSnapshot(tableId);
            if (eng.state().isBettingActive()) {
                UUID secondActor = UUID.fromString(eng.state().currentPlayer().getPlayerId());
                tableService.applyAction(tableId, secondActor, new GameActionRequest("CALL", null, null, "call-" + attempt, eng.state().getActionVersion()));
            }
            if (tableService.engineSnapshot(tableId).state().getPlayers().stream().anyMatch(p -> p.getChipStack() == 0)) {
                break;
            }
        }

        TexasHoldemEngine settled = tableService.engineSnapshot(tableId);
        PlayerState busted = settled.state().getPlayers().stream()
                .filter(p -> p.getChipStack() == 0)
                .findFirst().orElseThrow();
        int settledHandNumber = settled.state().getHandNumber();
        int targetNextHand = settledHandNumber + 1;
        String expectedRebuyTranId = "REBUY_" + tableId + "_" + busted.getPlayerId() + "_" + settledHandNumber;

        // First attempt to start next hand fails rebuy transfer -> must NOT advance handNumber or start PLAYING hand
        assertFalse(tableService.maybeStartNextHand(tableId));
        TexasHoldemEngine stillHeld = tableService.engineSnapshot(tableId);
        assertEquals(settledHandNumber, stillHeld.state().getHandNumber());
        assertEquals(GameStatus.NEXT_HAND, stillHeld.state().getStatus());
        assertEquals(OperatorTransfer.State.PENDING, opTransfers.get(expectedRebuyTranId).getState());

        // Second attempt after wallet recovers must reuse exact same REBUY tranid and start hand cleanly
        failRebuy.set(false);
        assertTrue(tableService.maybeStartNextHand(tableId));
        TexasHoldemEngine nextHand = tableService.engineSnapshot(tableId);
        assertEquals(targetNextHand, nextHand.state().getHandNumber());
        assertEquals(GameStatus.PRE_FLOP, nextHand.state().getStatus());
        PlayerState rebought = nextHand.state().player(busted.getPlayerId());
        assertEquals(200, rebought.getChipStack() + rebought.getBetThisRound());
        assertEquals(OperatorTransfer.State.CONFIRMED, opTransfers.get(expectedRebuyTranId).getState());
        assertEquals(List.of(expectedRebuyTranId, expectedRebuyTranId), rebuyTranIds);
    }

    @Test
    void blocksJoinTableWhenOperatorSessionWageringIsBlocked() {
        UUID tableId = tableService.createTable(
                player1.getId(),
                new CreateTableRequest("Blocked Join", "TEXAS_HOLDEM", 10, 20, 6, 200, false)).id();
        sessions.get(player1.getId().toString()).blockWagering();

        ApiException ex = assertThrows(ApiException.class, () ->
                tableService.joinTable(tableId, player1.getId(), new JoinTableRequest(0)));
        assertEquals(HttpStatus.UNAUTHORIZED, ex.getStatus());
        assertEquals("OPERATOR_SESSION_EXPIRED", ex.getCode());
        assertEquals(0, tables.get(tableId).getPlayers().size());
    }

    @Test
    void createPrivateRoomIsAtomicAndHidesPrivateRoomsFromPublicListing() {
        AtomicBoolean failDebit = new AtomicBoolean(true);
        when(operationsWalletClient.transfer(
                anyString(), anyString(), anyString(), any(), any(), anyString(), anyString(), anyInt(), anyString()))
                .thenAnswer(inv -> {
                    if (failDebit.get()) {
                        throw new ApiException(HttpStatus.BAD_GATEWAY, ErrorCodes.WALLET_UNAVAILABLE, "gateway down");
                    }
                    return new BigDecimal("1000");
                });

        CreateTableRequest req = new CreateTableRequest("Host VIP Room", "OMAHA", 10, 20, 6, 200, true);
        ApiException failed = assertThrows(ApiException.class, () -> tableService.createPrivateRoom(player1.getId(), req));
        assertEquals(ErrorCodes.WALLET_UNAVAILABLE, failed.getCode());
        assertTrue(tables.isEmpty());

        failDebit.set(false);
        TableDetailResponse created = tableService.createPrivateRoom(player1.getId(), req);
        assertTrue(created.privateRoom());
        assertNotEquals(null, created.roomCode());
        assertEquals(1, created.players().size());

        List<TableSummaryResponse> publicTables = tableService.listTables();
        assertTrue(publicTables.isEmpty());
        assertEquals(null, tableService.getTable(created.id(), player2.getId()).roomCode());
        assertEquals(created.roomCode(), tableService.getTable(created.id(), player1.getId()).roomCode());
    }

    @Test
    void privateRoomRequiresInviteCodeTransfersHostAndDeletesWhenEmpty() {
        when(operationsWalletClient.transfer(
                anyString(), anyString(), anyString(), any(), any(), anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(new BigDecimal("1000"));

        TableDetailResponse room = tableService.createPrivateRoom(
                player1.getId(),
                new CreateTableRequest("Friends Table", "PINEAPPLE", 10, 20, 6, 200, true));

        assertThrows(InvalidGameActionException.class, () ->
                tableService.joinTable(room.id(), player2.getId(), new JoinTableRequest(null)));

        assertThrows(InvalidGameActionException.class, () ->
                tableService.previewByRoomCode(room.roomCode(), "OMAHA"));
        assertThrows(InvalidGameActionException.class, () ->
                tableService.joinByRoomCode(player2.getId(), room.roomCode(), "TEXAS_HOLDEM"));

        RoomPreviewResponse preview = tableService.previewByRoomCode(room.roomCode(), "PINEAPPLE");
        assertEquals("PINEAPPLE", preview.variant());
        assertEquals(1, preview.playerCount());
        assertFalse(preview.handInProgress());

        TableDetailResponse joined = tableService.joinByRoomCode(player2.getId(), room.roomCode(), "PINEAPPLE");
        assertEquals(2, joined.players().size());

        TableDetailResponse afterCreatorLeave = tableService.leaveTable(room.id(), player1.getId());
        assertEquals(1, afterCreatorLeave.players().size());
        assertEquals(player2.getId(), afterCreatorLeave.createdBy());
        assertEquals(player2.getId(), tables.get(room.id()).getCreatedById());

        tableService.leaveTable(room.id(), player2.getId());
        assertTrue(tables.isEmpty());
    }

    @Test
    void failedMidHandJoinPreservesExistingSeat() {
        when(operationsWalletClient.transfer(
                anyString(), anyString(), anyString(), any(), any(), anyString(), anyString(), anyInt(), anyString()))
                .thenReturn(new BigDecimal("1000"));

        User player3 = new User(UUID.randomUUID(), "charlie", "charlie@operator.local", "hash");
        users.put(player3.getId(), player3);
        sessions.put(player3.getId().toString(), new OperatorSession(
                player3.getId().toString(), "tok-charlie", "DPBOSS", "42", "POKER_HOLDEM",
                "charlie", "ext-charlie", "INR", "en", null, null));

        TableDetailResponse roomA = tableService.createPrivateRoom(
                player1.getId(),
                new CreateTableRequest("Room A", "TEXAS_HOLDEM", 10, 20, 6, 200, true));
        tableService.joinByRoomCode(player2.getId(), roomA.roomCode());
        tableService.startTable(roomA.id(), player1.getId());

        TableDetailResponse roomB = tableService.createPrivateRoom(
                player3.getId(),
                new CreateTableRequest("Room B", "TEXAS_HOLDEM", 10, 20, 6, 200, true));

        var ex = assertThrows(com.poker.game.engine.GameActionException.class, () ->
                tableService.joinByRoomCode(player3.getId(), roomA.roomCode()));
        assertEquals(ErrorCodes.GAME_ALREADY_STARTED, ex.getCode());
        assertEquals(roomB.id(), tableService.seatedTableId(player3.getId()).orElse(null));
    }

    @Test
    void restoredEnginePreservesExactPersistedStackAndRecordsRakeAndBotTreasury() {
        User bot = new User(UUID.randomUUID(), "bot_aarav_1", "bot_aarav_1@bot.poker.local", "hash");
        User human = new User(UUID.randomUUID(), "local_hero", "local_hero@poker.local", "hash");
        users.put(bot.getId(), bot);
        users.put(human.getId(), human);

        TableDetailResponse created = tableService.createTable(
                human.getId(),
                new CreateTableRequest("Rake & Bot Table", "TEXAS_HOLDEM", 10, 20, 6, 1000, false));
        UUID tableId = created.id();
        tableService.joinTable(tableId, human.getId(), new JoinTableRequest(0));
        tableService.joinTable(tableId, bot.getId(), new JoinTableRequest(1));
        tableService.startTable(tableId, human.getId());

        // Advance past 1st betting round (pre-flop) so flop fold is rake-eligible at 5%
        String actor1 = tableService.getState(tableId, human.getId()).currentTurnSeat() == 0
                ? human.getId().toString() : bot.getId().toString();
        if (actor1.equals(bot.getId().toString())) {
            act(tableId, bot.getId(), "CALL", null, "b1");
            act(tableId, human.getId(), "CHECK", null, "h1");
        } else {
            act(tableId, human.getId(), "CALL", null, "h1");
            act(tableId, bot.getId(), "CHECK", null, "b1");
        }
        String flopActor = tableService.getState(tableId, human.getId()).currentTurnSeat() == 0
                ? human.getId().toString() : bot.getId().toString();
        if (flopActor.equals(bot.getId().toString())) {
            act(tableId, bot.getId(), "BET", 20, "b2");
            act(tableId, human.getId(), "FOLD", null, "h2");
        } else {
            act(tableId, human.getId(), "BET", 20, "h2");
            act(tableId, bot.getId(), "CALL", null, "b2");
            // Turn: fold
            String turnActor = tableService.getState(tableId, human.getId()).currentTurnSeat() == 0
                    ? human.getId().toString() : bot.getId().toString();
            if (turnActor.equals(bot.getId().toString())) {
                act(tableId, bot.getId(), "BET", 20, "b3");
                act(tableId, human.getId(), "FOLD", null, "h3");
            } else {
                act(tableId, human.getId(), "FOLD", null, "h3");
            }
        }

        var treasuryTxs = walletTxs.values().stream()
                .filter(tx -> WalletService.PLATFORM_TREASURY.equals(tx.getPlayerId()))
                .toList();
        assertTrue(treasuryTxs.stream().anyMatch(tx -> WalletService.TX_PLATFORM_RAKE.equals(tx.getTransactionType())
                && tx.getAmount().intValue() > 0));
        assertTrue(treasuryTxs.stream().anyMatch(tx -> "BOT_HOUSE_WIN".equals(tx.getTransactionType())
                && tx.getAmount().intValue() > 0));

        // Simulate restart: new TableService instance loads persisted PokerTable where human has < startingChips
        PokerTable persisted = tables.get(tableId);
        int humanSavedStack = persisted.getPlayers().stream()
                .filter(p -> human.getId().equals(p.getUserId()))
                .findFirst().orElseThrow().getChipStack();
        assertTrue(humanSavedStack < 1000);

        PokerTableRepository freshRepo = mock(PokerTableRepository.class);
        persisted.setOwnerLeaseUntil(java.time.Instant.now().minusSeconds(5));
        when(freshRepo.findById(tableId)).thenReturn(Optional.of(persisted));
        UserRepository freshUserRepo = mock(UserRepository.class);
        when(freshUserRepo.findById(any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(users.get(inv.getArgument(0))));
        TableService restarted = new TableService(
                freshRepo, freshUserRepo, new TableProperties(), mock(ApplicationEventPublisher.class),
                walletService, stakeEscrowService);
        assertEquals(humanSavedStack, restarted.engineSnapshot(tableId).state().player(human.getId().toString()).getChipStack());
    }

    @Test
    void operatorBuyInAndCashOutShareIdenticalRoundId() {
        TableDetailResponse created = tableService.createTable(
                player1.getId(),
                new CreateTableRequest("RoundId Table", "TEXAS_HOLDEM", 10, 20, 6, 1000, false));
        UUID tableId = created.id();
        tableService.joinTable(tableId, player1.getId(), new JoinTableRequest(0));
        tableService.joinTable(tableId, player2.getId(), new JoinTableRequest(1));
        tableService.leaveTable(tableId, player1.getId());

        var p1Transfers = opTransfers.values().stream()
                .filter(t -> player1.getId().toString().equals(t.getPlayerId()))
                .toList();
        assertEquals(2, p1Transfers.size());
        var betTx = p1Transfers.stream().filter(t -> "bet".equals(t.getGameType())).findFirst().orElseThrow();
        var winTx = p1Transfers.stream().filter(t -> "win".equals(t.getGameType())).findFirst().orElseThrow();
        assertEquals(betTx.getRoundId(), winTx.getRoundId());
        assertEquals(new BigDecimal("1000"), betTx.getBet());
        assertEquals(new BigDecimal("1000"), winTx.getWin());
    }

    private TableStateResponse act(UUID tableId, UUID userId, String action, Integer amount, String requestId) {
        long version = tableService.engineSnapshot(tableId).state().getActionVersion();
        return tableService.applyAction(tableId, userId, new GameActionRequest(action, amount, null, requestId, version));
    }
}
