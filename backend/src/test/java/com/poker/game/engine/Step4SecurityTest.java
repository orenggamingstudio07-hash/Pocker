package com.poker.game.engine;

import com.poker.bot.BotService;
import com.poker.config.BuyInLimitProperties;
import com.poker.config.GeoProperties;
import com.poker.config.TableProperties;
import com.poker.config.WalletProperties;
import com.poker.dto.CreateTableRequest;
import com.poker.dto.GameActionRequest;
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
import com.poker.service.TableService;
import com.poker.wallet.BuyInLimitService;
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
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.math.BigDecimal;
import java.time.ZoneOffset;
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
    void buyInLimits_dailyAndMonthly_safeUnderConcurrency_inUtc() throws Exception {
        BuyInLimitProperties props = new BuyInLimitProperties();
        props.setDailyLimit(2000);
        props.setMonthlyLimit(5000);
        props.setTimeZone("UTC");
        BuyInLimitService limits = new BuyInLimitService(props, null);
        assertEquals(ZoneOffset.UTC.normalized(), limits.zoneId().normalized());

        String playerId = UUID.randomUUID().toString();
        int threads = 8;
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        try (var pool = Executors.newFixedThreadPool(threads)) {
            var futures = new ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        limits.reserveBuyIn(playerId, 1000);
                        succeeded.incrementAndGet();
                    } catch (ApiException ex) {
                        assertEquals("BUY_IN_LIMIT_EXCEEDED", ex.getCode());
                        rejected.incrementAndGet();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (var f : futures) {
                f.get();
            }
        }
        assertEquals(2, succeeded.get());
        assertEquals(6, rejected.get());

        // Releasing 1000 frees space for 1000 more
        limits.releaseBuyIn(playerId, 1000);
        limits.reserveBuyIn(playerId, 1000);
        assertEquals("BUY_IN_LIMIT_EXCEEDED",
                assertThrows(ApiException.class, () -> limits.reserveBuyIn(playerId, 1)).getCode());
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

            OperatorTransferService transferService = new OperatorTransferService(transferRepo, client, sessionRepo);
            WalletService walletService = new WalletService(accountRepo, txRepo, new WalletProperties(), sessionRepo, client, transferService);
            StakeEscrowService stakeEscrowService = new StakeEscrowService(escrowRepo, walletService);
            this.tableService = new TableService(
                    tableRepo, userRepo, new TableProperties(), mock(ApplicationEventPublisher.class),
                    walletService, stakeEscrowService, new HandHistoryService(mock(PlayerHandHistoryRepository.class)));
            this.tableService.setOperatorSessionsForTest(sessionRepo);
        }
    }
}
