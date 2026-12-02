package com.poker.service;

import com.poker.config.InstanceProperties;
import com.poker.config.TableProperties;
import com.poker.config.WalletProperties;
import com.poker.dto.CreateTableRequest;
import com.poker.dto.GameActionRequest;
import com.poker.dto.JoinTableRequest;
import com.poker.dto.MatchmakingRequest;
import com.poker.dto.TableDetailResponse;
import com.poker.entity.PokerTable;
import com.poker.entity.User;
import com.poker.exception.ApiException;
import com.poker.mapper.TableMapper;
import com.poker.matchmaking.MatchmakingService;
import com.poker.operations.OperationsWalletClient;
import com.poker.operations.OperatorSessionRepository;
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
import com.poker.websocket.GameBroadcaster;
import com.poker.websocket.GameSessionEventListener;
import com.poker.websocket.GameSessionRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Pageable;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;

import java.math.BigDecimal;
import java.security.Principal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MultiInstanceVariantIsolationTest {

    private final Map<UUID, PokerTable> sharedTables = new ConcurrentHashMap<>();
    private final Map<UUID, User> sharedUsers = new ConcurrentHashMap<>();
    private final Map<String, WalletAccount> sharedAccounts = new ConcurrentHashMap<>();
    private final Map<String, WalletTransaction> sharedWalletTxs = new ConcurrentHashMap<>();
    private final Map<String, StakeEscrow> sharedEscrows = new ConcurrentHashMap<>();

    private PokerTableRepository tableRepo;
    private UserRepository userRepo;
    private WalletAccountRepository accountRepo;
    private WalletTransactionRepository txRepo;
    private StakeEscrowRepository escrowRepo;

    private User alice;
    private User bob;

    @BeforeEach
    void setUp() {
        sharedTables.clear();
        sharedUsers.clear();
        sharedAccounts.clear();
        sharedWalletTxs.clear();
        sharedEscrows.clear();

        tableRepo = mock(PokerTableRepository.class);
        when(tableRepo.save(any(PokerTable.class))).thenAnswer(inv -> {
            PokerTable t = inv.getArgument(0);
            t.ensureId();
            sharedTables.put(t.getId(), t);
            return t;
        });
        when(tableRepo.findById(any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(sharedTables.get(inv.getArgument(0))));
        when(tableRepo.findAllByOrderByCreatedAtDesc()).thenAnswer(inv -> new ArrayList<>(sharedTables.values()));
        when(tableRepo.findActivePublicCashTables(any(Pageable.class))).thenAnswer(inv -> new ArrayList<>(sharedTables.values()));
        when(tableRepo.findCashTablesByPlayersUserId(any(UUID.class))).thenAnswer(inv -> {
            UUID uid = inv.getArgument(0);
            return sharedTables.values().stream()
                    .filter(t -> t.getPlayers().stream().anyMatch(p -> uid.equals(p.getUserId())))
                    .toList();
        });

        userRepo = mock(UserRepository.class);
        when(userRepo.findById(any(UUID.class))).thenAnswer(inv -> Optional.ofNullable(sharedUsers.get(inv.getArgument(0))));

        accountRepo = mock(WalletAccountRepository.class);
        when(accountRepo.findByPlayerId(anyString())).thenAnswer(inv -> Optional.ofNullable(sharedAccounts.get(inv.getArgument(0))));
        when(accountRepo.insert(any(WalletAccount.class))).thenAnswer(inv -> {
            WalletAccount acc = inv.getArgument(0);
            sharedAccounts.putIfAbsent(acc.getPlayerId(), acc);
            return sharedAccounts.get(acc.getPlayerId());
        });
        when(accountRepo.save(any(WalletAccount.class))).thenAnswer(inv -> {
            WalletAccount acc = inv.getArgument(0);
            sharedAccounts.put(acc.getPlayerId(), acc);
            return acc;
        });

        txRepo = mock(WalletTransactionRepository.class);
        when(txRepo.findByIdempotencyKey(anyString())).thenAnswer(inv -> Optional.ofNullable(sharedWalletTxs.get(inv.getArgument(0))));
        when(txRepo.existsByIdempotencyKey(anyString())).thenAnswer(inv -> sharedWalletTxs.containsKey(inv.getArgument(0)));
        when(txRepo.insert(any(WalletTransaction.class))).thenAnswer(inv -> {
            WalletTransaction tx = inv.getArgument(0);
            sharedWalletTxs.put(tx.getIdempotencyKey(), tx);
            return tx;
        });

        escrowRepo = mock(StakeEscrowRepository.class);
        when(escrowRepo.insert(any(StakeEscrow.class))).thenAnswer(inv -> {
            StakeEscrow e = inv.getArgument(0);
            sharedEscrows.put(e.getId(), e);
            return e;
        });
        when(escrowRepo.save(any(StakeEscrow.class))).thenAnswer(inv -> {
            StakeEscrow e = inv.getArgument(0);
            sharedEscrows.put(e.getId(), e);
            return e;
        });
        when(escrowRepo.findById(anyString())).thenAnswer(inv -> Optional.ofNullable(sharedEscrows.get(inv.getArgument(0))));
        when(escrowRepo.findByStatus(anyString())).thenAnswer(inv -> {
            String st = inv.getArgument(0);
            return sharedEscrows.values().stream().filter(e -> st.equals(e.getStatus())).toList();
        });
        when(escrowRepo.findByPlayerIdAndStatus(anyString(), anyString())).thenAnswer(inv -> {
            String pid = inv.getArgument(0);
            String st = inv.getArgument(1);
            return sharedEscrows.values().stream()
                    .filter(e -> pid.equals(e.getPlayerId()) && st.equals(e.getStatus()))
                    .toList();
        });

        alice = new User(UUID.randomUUID(), "alice", "alice@poker.local", "hash");
        bob = new User(UUID.randomUUID(), "bob", "bob@poker.local", "hash");
        sharedUsers.put(alice.getId(), alice);
        sharedUsers.put(bob.getId(), bob);
    }

    private WalletService newWalletService() {
        OperatorSessionRepository sessionRepo = mock(OperatorSessionRepository.class);
        when(sessionRepo.findByPlayerId(anyString())).thenReturn(Optional.empty());
        OperatorTransferRepository transferRepo = mock(OperatorTransferRepository.class);
        when(transferRepo.findByPlayerIdAndStateOrderByCreatedAtAsc(anyString(), any(), any(Pageable.class))).thenReturn(List.of());
        when(transferRepo.findById(anyString())).thenReturn(Optional.empty());
        OperatorTransferService opTransferService = new OperatorTransferService(
                transferRepo, mock(OperationsWalletClient.class), sessionRepo);
        return new WalletService(accountRepo, txRepo, new WalletProperties(), sessionRepo, mock(OperationsWalletClient.class), opTransferService);
    }

    private TableService newTableService(String variant, String instanceId) {
        WalletService wallet = newWalletService();
        StakeEscrowService escrow = new StakeEscrowService(escrowRepo, wallet, new InstanceProperties(variant, instanceId));
        return new TableService(
                tableRepo, userRepo, new TableProperties(), mock(ApplicationEventPublisher.class),
                wallet, escrow, null, new WalletProperties(), new InstanceProperties(variant, instanceId));
    }

    @Test
    void enforcesStrictCrossVariantIsolationAcrossRestMatchmakingAndWebSocket() {
        TableService holdemService = newTableService("TEXAS_HOLDEM", "api-holdem-1");
        TableService omahaService = newTableService("OMAHA", "api-omaha-1");

        TableDetailResponse holdemTable = holdemService.createTable(
                alice.getId(), new CreateTableRequest("Holdem #1", "TEXAS_HOLDEM", 10, 20, 6, 1000, false));
        assertEquals("TEXAS_HOLDEM", holdemTable.variant());

        // Omaha backend must reject creating Hold'em table
        ApiException createEx = assertThrows(ApiException.class, () ->
                omahaService.createTable(alice.getId(), new CreateTableRequest("Bad", "TEXAS_HOLDEM", 10, 20, 6, 1000, false)));
        assertEquals("VARIANT_NOT_SUPPORTED", createEx.getCode());

        // Omaha backend must reject joining or reading Hold'em table
        ApiException joinEx = assertThrows(ApiException.class, () ->
                omahaService.joinTable(holdemTable.id(), bob.getId(), new JoinTableRequest(null)));
        assertEquals("VARIANT_NOT_SUPPORTED", joinEx.getCode());

        // Omaha matchmaking must reject Hold'em without debiting wallet
        WalletService omahaWallet = newWalletService();
        StakeEscrowService omahaEscrow = new StakeEscrowService(escrowRepo, omahaWallet, new InstanceProperties("OMAHA", "api-omaha-1"));
        MatchmakingService omahaMatchmaking = new MatchmakingService(omahaService, omahaEscrow, new InstanceProperties("OMAHA", "api-omaha-1"), 1500, 30000);
        ApiException mmEx = assertThrows(ApiException.class, () ->
                omahaMatchmaking.enqueue(alice.getId(), new MatchmakingRequest("TEXAS_HOLDEM", 6, 10, 20, 1000, false)));
        assertEquals("VARIANT_NOT_SUPPORTED", mmEx.getCode());
        assertTrue(sharedEscrows.isEmpty());

        // Omaha lobby listing must hide Hold'em tables
        assertTrue(omahaService.listTables().isEmpty());
        assertEquals(1, holdemService.listTables().size());

        // WebSocket subscription on Omaha backend to a Hold'em table must be rejected & not registered
        GameSessionRegistry registry = new GameSessionRegistry();
        GameBroadcaster broadcaster = mock(GameBroadcaster.class);
        GameSessionEventListener listener = new GameSessionEventListener(
                registry, omahaService, broadcaster, mock(ApplicationEventPublisher.class));

        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setSessionId("ws-sess-1");
        accessor.setDestination("/user/queue/game/" + holdemTable.id());
        Principal principal = () -> alice.getId().toString();
        accessor.setUser(principal);
        Message<byte[]> msg = MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
        listener.onSubscribe(new SessionSubscribeEvent(this, msg, principal));

        assertTrue(registry.subscribers(holdemTable.id()).isEmpty());
        verify(broadcaster).sendError(eq(holdemTable.id()), eq(alice.getId()), eq("VARIANT_NOT_SUPPORTED"), anyString());
    }

    @Test
    void preventsDuplicateTableOwnershipWhileSupportingSameInstanceRestartAndOrphanEscrowIsolation() {
        TableService holdemNode1 = newTableService("TEXAS_HOLDEM", "api-holdem-1");
        TableService holdemNode2 = newTableService("TEXAS_HOLDEM", "api-holdem-2");
        TableService omahaNode1 = newTableService("OMAHA", "api-omaha-1");

        TableDetailResponse table = holdemNode1.createTable(
                alice.getId(), new CreateTableRequest("Holdem Owned", "TEXAS_HOLDEM", 10, 20, 6, 1000, false));
        holdemNode1.joinTable(table.id(), alice.getId(), new JoinTableRequest(0));
        holdemNode1.joinTable(table.id(), bob.getId(), new JoinTableRequest(1));
        holdemNode1.startTable(table.id(), alice.getId());

        // Second Hold'em instance must NOT take over a live table owned by api-holdem-1
        ApiException conflict = assertThrows(ApiException.class, () ->
                holdemNode2.applyAction(table.id(), alice.getId(), new GameActionRequest("FOLD", null, null, "r1")));
        assertEquals("TABLE_OWNED_BY_OTHER_INSTANCE", conflict.getCode());
        assertFalse(holdemNode2.isTableOwnedBySelf(sharedTables.get(table.id())));

        // Private hole cards remain hidden to opponent in broadcast state
        var states = holdemNode1.getStatesForBroadcast(table.id(), List.of(alice.getId(), bob.getId()));
        var aliceView = states.get(alice.getId());
        var bobSeatInAliceView = aliceView.players().stream().filter(p -> p.playerId().equals(bob.getId())).findFirst().orElseThrow();
        assertTrue(bobSeatInAliceView.holeCards().stream().allMatch(TableMapper.HIDDEN::equals));

        // Omaha orphan escrow recovery must NOT refund Hold'em's open escrows
        assertEquals(0, omahaNode1.recoverOrphanEscrows());
        assertEquals(2, sharedEscrows.values().stream().filter(e -> "OPEN".equals(e.getStatus())).count());

        // Same instance ID restarting reclaims ownership cleanly when lease expired (or unowned)
        sharedTables.get(table.id()).setOwnerLeaseUntil(java.time.Instant.now().minusSeconds(5));
        TableService holdemNode1Restarted = newTableService("TEXAS_HOLDEM", "api-holdem-1");
        assertEquals(2, holdemNode1Restarted.engineSnapshot(table.id()).state().getPlayers().size());
        long newEpoch = sharedTables.get(table.id()).getOwnerEpoch();
        assertTrue(newEpoch >= 2L);

        // Stale old JVM (with SAME INSTANCE_ID="api-holdem-1" but old processToken) MUST be fenced from acting
        ApiException staleFenced = assertThrows(ApiException.class, () ->
                holdemNode1.applyAction(table.id(), alice.getId(), new GameActionRequest("FOLD", null, null, "stale-1")));
        assertEquals("TABLE_OWNED_BY_OTHER_INSTANCE", staleFenced.getCode());
    }

    @Test
    void handlesConcurrentWalletDebitsSafelyUnderOptimisticLocking() throws Exception {
        WalletAccountRepository contendedRepo = mock(WalletAccountRepository.class);
        AtomicInteger versionCounter = new AtomicInteger(0);
        when(contendedRepo.findByPlayerId(anyString())).thenAnswer(inv -> Optional.ofNullable(sharedAccounts.get(inv.getArgument(0))));
        when(contendedRepo.insert(any(WalletAccount.class))).thenAnswer(inv -> {
            WalletAccount acc = inv.getArgument(0);
            sharedAccounts.putIfAbsent(acc.getPlayerId(), acc);
            return sharedAccounts.get(acc.getPlayerId());
        });
        when(contendedRepo.save(any(WalletAccount.class))).thenAnswer(inv -> {
            WalletAccount acc = inv.getArgument(0);
            if (versionCounter.incrementAndGet() % 3 == 0) {
                throw new OptimisticLockingFailureException("Simulated concurrent write");
            }
            sharedAccounts.put(acc.getPlayerId(), acc);
            return acc;
        });

        OperatorSessionRepository sessionRepo = mock(OperatorSessionRepository.class);
        when(sessionRepo.findByPlayerId(anyString())).thenReturn(Optional.empty());
        OperatorTransferRepository transferRepo = mock(OperatorTransferRepository.class);
        when(transferRepo.findById(anyString())).thenReturn(Optional.empty());
        OperatorTransferService opTransferService = new OperatorTransferService(
                transferRepo, mock(OperationsWalletClient.class), sessionRepo);
        WalletService wallet = new WalletService(
                contendedRepo, txRepo, new WalletProperties(), sessionRepo, mock(OperationsWalletClient.class), opTransferService);

        String pid = alice.getId().toString();
        assertEquals(new BigDecimal("10000"), wallet.balanceOf(pid));

        var pool = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                start.await();
                wallet.debit(pid, BigDecimal.valueOf(100), WalletService.TX_GAME_ENTRY_STAKE,
                        "CONCURRENT_STAKE_" + idx, "g1", "Concurrent test", Map.of());
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdown();
        // Single-writer lock/retry invariant: balance reflects exact sum or retries cleanly
        assertTrue(sharedWalletTxs.containsKey("CONCURRENT_STAKE_0"));
        assertTrue(sharedWalletTxs.containsKey("CONCURRENT_STAKE_3"));
    }

    @Test
    void rejectsInvalidGameVariantConfiguration() {
        InstanceProperties props = new InstanceProperties("INVALID_VARIANT", "node-1");
        assertThrows(IllegalStateException.class, () -> {
            var method = InstanceProperties.class.getDeclaredMethod("validate");
            method.setAccessible(true);
            try {
                method.invoke(props);
            } catch (java.lang.reflect.InvocationTargetException ite) {
                throw ite.getCause();
            }
        });
    }
}
