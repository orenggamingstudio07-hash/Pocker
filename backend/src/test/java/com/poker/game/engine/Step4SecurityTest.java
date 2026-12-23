package com.poker.game.engine;

import com.poker.bot.BotService;
import com.poker.config.BuyInLimitProperties;
import com.poker.config.GeoProperties;
import com.poker.config.TableProperties;
import com.poker.config.WalletProperties;
import com.poker.controller.AuthController;
import com.poker.dto.CreateTableRequest;
import com.poker.dto.GameActionRequest;
import com.poker.dto.GameLaunchRequest;
import com.poker.dto.JoinTableRequest;
import com.poker.entity.PokerTable;
import com.poker.entity.PokerTablePlayer;
import com.poker.entity.User;
import com.poker.exception.ApiException;
import com.poker.exception.InvalidGameActionException;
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
import com.poker.security.GeoComplianceService;
import com.poker.service.AuthService;
import com.poker.service.TableService;
import com.poker.tournament.service.TournamentGameplayService;
import com.poker.wallet.BuyInLimitService;
import com.poker.wallet.StakeEscrow;
import com.poker.wallet.StakeEscrowRepository;
import com.poker.wallet.StakeEscrowService;
import com.poker.wallet.WalletAccount;
import com.poker.wallet.WalletAccountRepository;
import com.poker.wallet.WalletService;
import com.poker.wallet.WalletTransaction;
import com.poker.wallet.WalletTransactionRepository;
import com.poker.websocket.GameSocketConnections;
import com.poker.websocket.JwtStompChannelInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class Step4SecurityTest {

    @Test
    void noBotsOnOperatorTables_andSoloWaitingPlayerCancelsWithOneFullRefund() {
        var harness = new Harness();
        UUID tableId = harness.tableService.createTable(
                harness.op1.getId(),
                new CreateTableRequest("Operator Table", "TEXAS_HOLDEM", 10, 20, 6, 1000, false)).id();
        harness.tableService.joinTable(tableId, harness.op1.getId(), new JoinTableRequest(0));

        PokerTable table = harness.tables.get(tableId);
        assertTrue(table.isBotsDisabled());

        // BotService.fillAndMaybeStart must not seat any bots on operator tables
        BotService botService = new BotService(
                harness.tableService, harness.tableRepo, harness.userRepo, mock(PasswordEncoder.class));
        botService.fillAndMaybeStart(tableId);
        assertEquals(1, table.getPlayers().size());

        // Direct bot join must also be rejected
        User botUser = new User(UUID.randomUUID(), "bot_alpha", "bot_alpha@bot.local", "hash");
        harness.users.put(botUser.getId(), botUser);
        assertThrows(InvalidGameActionException.class,
                () -> harness.tableService.joinTable(tableId, botUser.getId(), new JoinTableRequest(1)));

        // Even if a bot were somehow seated before restart, fillAndMaybeStart removes it without refilling
        harness.tableService.engineSnapshot(tableId).restoreSeat(
                botUser.getId().toString(), botUser.getDisplayName(), 1, 1000);
        PokerTablePlayer rogueBot = new PokerTablePlayer(botUser, 1, 1000, null);
        table.addPlayer(rogueBot);
        botService.fillAndMaybeStart(tableId);
        assertEquals(1, table.getPlayers().size());

        // Solo operator player cancels waiting table -> gets ONE full refund (1000)
        harness.tableService.leaveTable(tableId, harness.op1.getId());
        var refunds = harness.opTransfers.values().stream()
                .filter(t -> harness.op1.getId().toString().equals(t.getPlayerId()) && "win".equals(t.getGameType()))
                .toList();
        assertEquals(1, refunds.size());
        assertEquals(1000, refunds.getFirst().getWin().intValue());
    }

    @Test
    void geoBlocking_blocksIndiaAndUntrustedHeaders_allowsCashOut() {
        GeoProperties props = new GeoProperties();
        props.setEnabled(true);
        props.setRealMoneyEnabled(true);
        props.setBlockedCountries(Set.of("IN"));
        props.setTrustedProxies(Set.of("10.0.0.5"));
        props.setBlockUnknownOnRealMoney(true);

        OperatorSessionRepository sessionRepo = mock(OperatorSessionRepository.class);
        UUID opId = UUID.randomUUID();
        when(sessionRepo.findByPlayerId(opId.toString()))
                .thenReturn(Optional.of(new OperatorSession(opId.toString(), "tok", "PARTNER", "1001", "INR")));
        GeoComplianceService geo = new GeoComplianceService(props, sessionRepo);

        try {
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(opId.toString(), "n/a", List.of()));

            // Untrusted client spoofing CF-IPCountry=US -> ignored -> GEO_UNKNOWN on /api/auth/launch
            MockHttpServletRequest spoofedLaunch = new MockHttpServletRequest("POST", "/api/auth/launch");
            spoofedLaunch.setRemoteAddr("203.0.113.99");
            spoofedLaunch.addHeader("CF-IPCountry", "US");
            assertEquals("GEO_UNKNOWN", assertThrows(ApiException.class, () -> geo.checkRequest(spoofedLaunch)).getCode());

            // Trusted proxy reporting IN -> GEO_BLOCKED on launch, join, rebuy, REST, WS
            for (String path : List.of("/api/auth/launch", "/api/tables/123/join", "/api/tables/123/rebuy",
                    "/api/tables/123/state", "/ws")) {
                MockHttpServletRequest req = new MockHttpServletRequest("POST", path);
                req.setRemoteAddr("10.0.0.5");
                req.addHeader("CF-IPCountry", "IN");
                assertEquals("GEO_BLOCKED", assertThrows(ApiException.class, () -> geo.checkRequest(req)).getCode(), path);
            }

            // Trusted proxy reporting US -> allowed
            MockHttpServletRequest usReq = new MockHttpServletRequest("POST", "/api/auth/launch");
            usReq.setRemoteAddr("10.0.0.5");
            usReq.addHeader("CF-IPCountry", "US");
            geo.checkRequest(usReq);

            // Seated player in India or unknown country can still cash out (/leave or /withdraw)
            MockHttpServletRequest leaveReq = new MockHttpServletRequest("POST", "/api/tables/123/leave");
            leaveReq.setRemoteAddr("10.0.0.5");
            leaveReq.addHeader("CF-IPCountry", "IN");
            geo.checkRequest(leaveReq);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void realMoneyPlayDisabledByDefault_blocksLaunchAndOperatorJoinsAllowsCashOutAndGuest() {
        GeoProperties props = new GeoProperties();
        assertEquals(false, props.isRealMoneyEnabled());

        AuthController controller = new AuthController(mock(AuthService.class), props);
        GameLaunchRequest launchReq = new GameLaunchRequest("tok", "PARTNER", "1001", "holdem", "Alice", null, null, null, null, null);
        assertEquals("REAL_MONEY_DISABLED",
                assertThrows(ApiException.class, () -> controller.launch(launchReq)).getCode());

        OperatorSessionRepository sessionRepo = mock(OperatorSessionRepository.class);
        UUID opId = UUID.randomUUID();
        when(sessionRepo.findByPlayerId(opId.toString()))
                .thenReturn(Optional.of(new OperatorSession(opId.toString(), "tok", "PARTNER", "1001", "INR")));
        props.setTrustedProxies(Set.of("10.0.0.5"));
        GeoComplianceService geo = new GeoComplianceService(props, sessionRepo);

        try {
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(opId.toString(), "n/a", List.of()));
            for (String blockedPath : List.of(
                    "/api/tables/123/join",
                    "/api/tables/123/rebuy",
                    "/api/tournaments/123/register"
            )) {
                MockHttpServletRequest req = new MockHttpServletRequest("POST", blockedPath);
                req.setRemoteAddr("10.0.0.5");
                req.addHeader("CF-IPCountry", "US");
                assertEquals("REAL_MONEY_DISABLED",
                        assertThrows(ApiException.class, () -> geo.checkRequest(req)).getCode(), blockedPath);
            }

            // Cash-out remains allowed
            MockHttpServletRequest leaveReq = new MockHttpServletRequest("POST", "/api/tables/123/leave");
            leaveReq.setRemoteAddr("10.0.0.5");
            leaveReq.addHeader("CF-IPCountry", "US");
            geo.checkRequest(leaveReq);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void guestPlayMoneyBuyIns_doNotCountAgainstMoneyBuyInLimit() {
        var harness = new Harness();
        User guest = new User(UUID.randomUUID(), "guest_player", "guest_player@guest.local", "hash");
        harness.users.put(guest.getId(), guest);
        harness.walletService.credit(
                guest.getId().toString(),
                BigDecimal.valueOf(5_000),
                "STARTING_BALANCE",
                "STARTING_" + guest.getId(),
                null,
                "Starting balance",
                Map.of()
        );

        BuyInLimitService mockLimits = mock(BuyInLimitService.class);
        harness.tableService.setBuyInLimitServiceForTest(mockLimits);

        UUID tableId = harness.tableService.createTable(
                guest.getId(),
                new CreateTableRequest("Guest Table", "TEXAS_HOLDEM", 10, 20, 6, 1000, false)).id();
        harness.tableService.joinTable(tableId, guest.getId(), new JoinTableRequest(0));

        // Guest play-money buy-in must never reserve against money BuyInLimitService
        org.mockito.Mockito.verifyNoInteractions(mockLimits);
    }

    @Test
    void webSocketLocationChangeToIndia_blocksSubsequentStompFrames() {
        GeoProperties props = new GeoProperties();
        props.setEnabled(true);
        props.setRealMoneyEnabled(true);
        props.setBlockedCountries(Set.of("IN"));
        props.setTrustedProxies(Set.of("10.0.0.5"));

        OperatorSessionRepository sessionRepo = mock(OperatorSessionRepository.class);
        UUID playerId = UUID.randomUUID();
        when(sessionRepo.findByPlayerId(playerId.toString()))
                .thenReturn(Optional.of(new OperatorSession(playerId.toString(), "tok", "PARTNER", "1001", "INR")));
        GeoComplianceService geo = new GeoComplianceService(props, sessionRepo);

        Jwt jwt = Jwt.withTokenValue("jwt-tok")
                .header("alg", "none")
                .subject(playerId.toString())
                .expiresAt(Instant.now().plusSeconds(300))
                .build();
        JwtDecoder decoder = mock(JwtDecoder.class);
        when(decoder.decode("jwt-tok")).thenReturn(jwt);

        JwtStompChannelInterceptor stomp = new JwtStompChannelInterceptor(
                decoder, mock(TableService.class), mock(TournamentGameplayService.class),
                new GameSocketConnections(), geo);

        try {
            // 1. Player connects from US -> allowed
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(playerId.toString(), "n/a", List.of()));
            MockHttpServletRequest wsConnect = new MockHttpServletRequest("GET", "/ws");
            wsConnect.setRemoteAddr("10.0.0.5");
            wsConnect.addHeader("CF-IPCountry", "US");
            geo.checkRequest(wsConnect);

            StompHeaderAccessor connectHeaders = StompHeaderAccessor.create(StompCommand.CONNECT);
            connectHeaders.setSessionId("ws-1");
            connectHeaders.addNativeHeader("Authorization", "Bearer jwt-tok");
            connectHeaders.setLeaveMutable(true);
            Message<byte[]> connectMsg = MessageBuilder.createMessage(new byte[0], connectHeaders.getMessageHeaders());
            stomp.preSend(connectMsg, mock(MessageChannel.class));

            // 2. Location changes to IN -> REST blocked AND existing WS session STOMP SEND is rejected
            MockHttpServletRequest movedToIndia = new MockHttpServletRequest("GET", "/api/tables/123/state");
            movedToIndia.setRemoteAddr("10.0.0.5");
            movedToIndia.addHeader("CF-IPCountry", "IN");
            assertEquals("GEO_BLOCKED",
                    assertThrows(ApiException.class, () -> geo.checkRequest(movedToIndia)).getCode());

            StompHeaderAccessor sendHeaders = StompHeaderAccessor.create(StompCommand.SEND);
            sendHeaders.setSessionId("ws-1");
            sendHeaders.setDestination("/app/game/123/action");
            sendHeaders.setUser(connectHeaders.getUser());
            Message<byte[]> sendMsg = MessageBuilder.createMessage(new byte[0], sendHeaders.getMessageHeaders());
            assertThrows(MessagingException.class, () -> stomp.preSend(sendMsg, mock(MessageChannel.class)));
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void buyInLimits_rejectsWhenDatabaseUnavailableOrFailing() {
        BuyInLimitProperties props = new BuyInLimitProperties();
        props.setDailyLimit(2000);
        props.setMonthlyLimit(5000);
        props.setTimeZone("UTC");

        // No MongoTemplate -> must reject (no in-memory fallback)
        BuyInLimitService noDb = new BuyInLimitService(props, null);
        assertEquals("BUY_IN_LIMIT_UNAVAILABLE",
                assertThrows(ApiException.class, () -> noDb.reserveBuyIn("p1", 100)).getCode());

        // Failing MongoTemplate -> must reject
        MongoTemplate failingMongo = mock(MongoTemplate.class);
        when(failingMongo.upsert(any(), any(), any(Class.class))).thenThrow(new RuntimeException("Mongo down"));
        BuyInLimitService failingLimits = new BuyInLimitService(props, failingMongo);
        assertEquals("BUY_IN_LIMIT_UNAVAILABLE",
                assertThrows(ApiException.class, () -> failingLimits.reserveBuyIn("p1", 100)).getCode());
    }

    @Test
    void staleOrMissingActionVersionIsRejected() {
        var harness = new Harness();
        UUID tableId = harness.tableService.createTable(
                harness.op1.getId(),
                new CreateTableRequest("ActionVersion Table", "TEXAS_HOLDEM", 10, 20, 6, 1000, false)).id();
        harness.tableService.joinTable(tableId, harness.op1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(tableId, harness.op2.getId(), new JoinTableRequest(1));
        var started = harness.tableService.startTable(tableId, harness.op1.getId());
        long version = started.actionVersion();
        UUID actor = started.players().stream().filter(p -> p.isTurn()).findFirst().orElseThrow().playerId();

        // Missing actionVersion -> rejected
        assertEquals("STALE_ACTION_VERSION", assertThrows(GameActionException.class,
                () -> harness.tableService.applyAction(tableId, actor,
                        new GameActionRequest("FOLD", null, null, "r-null", null))).getCode());

        // Stale actionVersion -> rejected
        assertEquals("STALE_ACTION_VERSION", assertThrows(GameActionException.class,
                () -> harness.tableService.applyAction(tableId, actor,
                        new GameActionRequest("FOLD", null, null, "r-stale", version - 1))).getCode());

        // Current actionVersion -> accepted and increments version
        var after = harness.tableService.applyAction(tableId, actor,
                new GameActionRequest("FOLD", null, null, "r-ok", version));
        assertTrue(after.actionVersion() > version);
    }

    @Test
    void actionVersion_persistedAcrossRestartAndRollback_oldVersionNeverValidAgain() {
        var harness = new Harness();
        UUID tableId = harness.tableService.createTable(
                harness.op1.getId(),
                new CreateTableRequest("ActionVersion Restart", "TEXAS_HOLDEM", 10, 20, 6, 1000, false)).id();
        harness.tableService.joinTable(tableId, harness.op1.getId(), new JoinTableRequest(0));
        harness.tableService.joinTable(tableId, harness.op2.getId(), new JoinTableRequest(1));
        var started = harness.tableService.startTable(tableId, harness.op1.getId());
        long v1 = started.actionVersion();
        UUID actor = started.players().stream().filter(p -> p.isTurn()).findFirst().orElseThrow().playerId();

        // Illegal raise amount -> rolls back, version stays v1, old v1-1 still rejected
        assertThrows(GameActionException.class, () -> harness.tableService.applyAction(
                tableId, actor, new GameActionRequest("RAISE", 5, null, "bad-raise", v1)));
        assertEquals(v1, harness.tables.get(tableId).getActionVersion());

        // Valid action advances version to v2
        var after = harness.tableService.applyAction(
                tableId, actor, new GameActionRequest("CALL", null, null, "c1", v1));
        long v2 = after.actionVersion();
        assertTrue(v2 > v1);
        assertEquals(v2, harness.tables.get(tableId).getActionVersion());

        // Simulate crash/restart mid-hand: voided hand bumps version above v2 so v1 and v2 are NEVER valid again
        PokerTable persisted = harness.tables.get(tableId);
        persisted.setOwnerLeaseUntil(Instant.now().minusSeconds(5));
        TableService recovered = harness.newServiceInstance();
        var afterRestart = recovered.getState(tableId, harness.op1.getId());
        assertTrue(afterRestart.actionVersion() > v2);
        recovered.startTable(tableId, harness.op1.getId());
        var hand2 = recovered.getState(tableId, harness.op1.getId());
        UUID actor2 = hand2.players().stream().filter(p -> p.isTurn()).findFirst().orElseThrow().playerId();

        assertEquals("STALE_ACTION_VERSION", assertThrows(GameActionException.class,
                () -> recovered.applyAction(tableId, actor2, new GameActionRequest("FOLD", null, null, "old-v1", v1))).getCode());
        assertEquals("STALE_ACTION_VERSION", assertThrows(GameActionException.class,
                () -> recovered.applyAction(tableId, actor2, new GameActionRequest("FOLD", null, null, "old-v2", v2))).getCode());
    }

    @Test
    void oldSavedOperatorTableWithoutBotsDisabled_stillRejectsBots() {
        var harness = new Harness();
        PokerTable legacyTable = new PokerTable(
                "Legacy Operator Table", "TEXAS_HOLDEM", 10, 20, 6, 1000, harness.op1);
        legacyTable.setBotsDisabled(false); // simulate pre-Step4 saved document
        legacyTable.ensureId();
        harness.tables.put(legacyTable.getId(), legacyTable);

        BotService botService = new BotService(
                harness.tableService, harness.tableRepo, harness.userRepo, mock(PasswordEncoder.class));
        botService.fillAndMaybeStart(legacyTable.getId());
        assertEquals(0, legacyTable.getPlayers().size());

        User botUser = new User(UUID.randomUUID(), "bot_legacy", "bot_legacy@bot.local", "hash");
        harness.users.put(botUser.getId(), botUser);
        assertThrows(InvalidGameActionException.class,
                () -> harness.tableService.joinTable(legacyTable.getId(), botUser.getId(), new JoinTableRequest(0)));
    }

    private static final class Harness {
        final Map<UUID, PokerTable> tables = new ConcurrentHashMap<>();
        final Map<UUID, User> users = new ConcurrentHashMap<>();
        final Map<String, WalletAccount> accounts = new ConcurrentHashMap<>();
        final Map<String, WalletTransaction> walletTxs = new ConcurrentHashMap<>();
        final Map<String, StakeEscrow> escrows = new ConcurrentHashMap<>();
        final Map<String, OperatorSession> sessions = new ConcurrentHashMap<>();
        final Map<String, OperatorTransfer> opTransfers = new ConcurrentHashMap<>();
        final PokerTableRepository tableRepo = mock(PokerTableRepository.class);
        final UserRepository userRepo = mock(UserRepository.class);
        final WalletService walletService;
        final StakeEscrowService stakeEscrowService;
        final OperatorSessionRepository sessionRepo;
        final TableService tableService;
        final User op1 = new User(UUID.randomUUID(), "op_alice", "op_alice@poker.local", "hash");
        final User op2 = new User(UUID.randomUUID(), "op_bob", "op_bob@poker.local", "hash");

        Harness() {
            users.put(op1.getId(), op1);
            users.put(op2.getId(), op2);
            sessions.put(op1.getId().toString(), new OperatorSession(op1.getId().toString(), "tok-1", "PARTNER", "1001", "INR"));
            sessions.put(op2.getId().toString(), new OperatorSession(op2.getId().toString(), "tok-2", "PARTNER", "1001", "INR"));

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

            this.sessionRepo = mock(OperatorSessionRepository.class);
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

            OperatorTransferService transferService = new OperatorTransferService(transferRepo, client, sessionRepo);
            this.walletService = new WalletService(accountRepo, txRepo, new WalletProperties(), sessionRepo, client, transferService);
            this.stakeEscrowService = new StakeEscrowService(escrowRepo, walletService);
            this.tableService = newServiceInstance();
        }

        TableService newServiceInstance() {
            TableService svc = new TableService(
                    tableRepo, userRepo, new TableProperties(), mock(ApplicationEventPublisher.class),
                    walletService, stakeEscrowService, new HandHistoryService(mock(PlayerHandHistoryRepository.class)));
            svc.setOperatorSessionsForTest(sessionRepo);
            return svc;
        }
    }
}
