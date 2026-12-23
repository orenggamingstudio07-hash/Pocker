package com.poker.service;

import com.poker.bot.BotService;
import com.poker.config.InstanceProperties;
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
import com.poker.entity.PokerTablePlayer;
import com.poker.entity.TableStatus;
import com.poker.entity.User;
import com.poker.exception.ApiException;
import com.poker.exception.ErrorCodes;
import com.poker.exception.GameNotFoundException;
import com.poker.exception.InvalidGameActionException;
import com.poker.exception.PlayerNotFoundException;
import com.poker.game.engine.ActionType;
import com.poker.game.engine.GameActionException;
import com.poker.game.engine.GameState;
import com.poker.game.engine.GameStatus;
import com.poker.game.engine.LegalActions;
import com.poker.game.engine.PlayerAction;
import com.poker.game.engine.PlayerState;
import com.poker.game.engine.TableConfig;
import com.poker.game.engine.TexasHoldemEngine;
import com.poker.game.model.Card;
import com.poker.game.variants.PokerVariant;
import com.poker.game.variants.TexasHoldemVariant;
import com.poker.game.variants.Variants;
import com.poker.history.HandHistoryService;
import com.poker.mapper.TableMapper;
import com.poker.repository.PokerTableRepository;
import com.poker.repository.UserRepository;
import com.poker.wallet.BuyInLimitService;
import com.poker.wallet.InsufficientBalanceException;
import com.poker.wallet.StakeEscrowService;
import com.poker.wallet.WalletService;
import com.poker.operations.OperatorSessionRepository;
import com.poker.websocket.TableUpdatedEvent;
import com.poker.websocket.WsEventType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

@Service
public class TableService {

    private static final Logger log = LoggerFactory.getLogger(TableService.class);
    private static final int MAX_PROCESSED_REQUEST_IDS = 10_000;

    private record TurnTimer(String signature, int handNumber, Instant deadline) {
    }

    private final Map<UUID, TurnTimer> turnTimers = new ConcurrentHashMap<>();

    private final PokerTableRepository tableRepository;
    private final UserRepository userRepository;
    private final TableProperties tableProperties;
    private final ApplicationEventPublisher events;
    private final WalletService walletService;
    private final StakeEscrowService stakeEscrowService;
    private final HandHistoryService handHistoryService;
    private final WalletProperties walletProperties;
    private final InstanceProperties instanceProperties;
    @Autowired(required = false)
    private OperatorSessionRepository operatorSessions;
    @Autowired(required = false)
    private BuyInLimitService buyInLimitService;
    private final Map<UUID, TexasHoldemEngine> engines = new ConcurrentHashMap<>();
    private final Map<UUID, PokerTable> tableCache = new ConcurrentHashMap<>();
    private final Map<UUID, Long> ownedEpochs = new ConcurrentHashMap<>();
    private final Map<UUID, User> userCache = new ConcurrentHashMap<>();
    @Autowired(required = false)
    private MongoTemplate mongoTemplate;
    private final Map<UUID, Object> locks = new ConcurrentHashMap<>();
    /** tableId:userId -> active buy-in/rebuy escrow id */
    private final Map<String, String> seatEscrows = new ConcurrentHashMap<>();
    private final Map<UUID, Map<String, Integer>> handStartStacks = new ConcurrentHashMap<>();
    private final Map<UUID, Set<String>> handHumanIds = new ConcurrentHashMap<>();
    private final Map<UUID, List<HandHistoryService.DepartedParticipant>> departedDuringHand = new ConcurrentHashMap<>();
    private final Set<String> processedRequestIds = ConcurrentHashMap.newKeySet();
    private final ConcurrentLinkedQueue<String> processedRequestIdOrder = new ConcurrentLinkedQueue<>();
    private final Map<String, String> activeDeviceByUserTable = new ConcurrentHashMap<>();
    private final Map<String, Set<String>> retiredDevicesByUserTable = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicBoolean draining = new java.util.concurrent.atomic.AtomicBoolean(false);

    public boolean isDraining() {
        return draining.get();
    }

    public void setDraining(boolean drain) {
        this.draining.set(drain);
    }

    public int activeEngineCount() {
        return engines.size();
    }

    public TableService(
            PokerTableRepository tableRepository,
            UserRepository userRepository,
            TableProperties tableProperties,
            ApplicationEventPublisher events,
            WalletService walletService,
            StakeEscrowService stakeEscrowService
    ) {
        this(tableRepository, userRepository, tableProperties, events, walletService, stakeEscrowService, null, new WalletProperties(), new InstanceProperties());
    }

    public TableService(
            PokerTableRepository tableRepository,
            UserRepository userRepository,
            TableProperties tableProperties,
            ApplicationEventPublisher events,
            WalletService walletService,
            StakeEscrowService stakeEscrowService,
            HandHistoryService handHistoryService
    ) {
        this(tableRepository, userRepository, tableProperties, events, walletService, stakeEscrowService, handHistoryService, new WalletProperties(), new InstanceProperties());
    }

    public TableService(
            PokerTableRepository tableRepository,
            UserRepository userRepository,
            TableProperties tableProperties,
            ApplicationEventPublisher events,
            WalletService walletService,
            StakeEscrowService stakeEscrowService,
            HandHistoryService handHistoryService,
            WalletProperties walletProperties
    ) {
        this(tableRepository, userRepository, tableProperties, events, walletService, stakeEscrowService, handHistoryService, walletProperties, new InstanceProperties());
    }

    @Autowired
    public TableService(
            PokerTableRepository tableRepository,
            UserRepository userRepository,
            TableProperties tableProperties,
            ApplicationEventPublisher events,
            WalletService walletService,
            StakeEscrowService stakeEscrowService,
            HandHistoryService handHistoryService,
            WalletProperties walletProperties,
            InstanceProperties instanceProperties
    ) {
        this.tableRepository = tableRepository;
        this.userRepository = userRepository;
        this.tableProperties = tableProperties;
        this.events = events;
        this.walletService = walletService;
        this.stakeEscrowService = stakeEscrowService;
        this.handHistoryService = handHistoryService;
        this.walletProperties = walletProperties != null ? walletProperties : new WalletProperties();
        this.instanceProperties = instanceProperties != null ? instanceProperties : new InstanceProperties();
    }

    public String gameVariant() {
        return instanceProperties.getGameVariant();
    }

    public String instanceId() {
        return instanceProperties.getInstanceId();
    }

    public boolean isTableOwnedBySelf(PokerTable table) {
        if (table == null || !instanceProperties.supportsVariant(table.getVariant())) {
            return false;
        }
        String token = table.getOwnerToken();
        if (token == null || token.isBlank()) {
            String owner = table.getOwnerInstanceId();
            return owner == null || owner.isBlank() || owner.equals(instanceProperties.getInstanceId());
        }
        if (token.equals(instanceProperties.getProcessToken())) {
            return true;
        }
        return table.getOwnerLeaseUntil() != null && Instant.now().isAfter(table.getOwnerLeaseUntil());
    }

    public void assertCashTableSupported(UUID tableId) {
        requireTable(tableId);
    }

    public List<TableSummaryResponse> listTables() {
        List<PokerTable> active = tableRepository.findActivePublicCashTables(PageRequest.of(0, 100));
        if (active != null && !active.isEmpty()) {
            return active.stream()
                    .filter(table -> instanceProperties.supportsVariant(table.getVariant()))
                    .map(TableMapper::toSummary)
                    .toList();
        }
        return tableRepository.findAllByOrderByCreatedAtDesc().stream()
                .filter(table -> !table.isPrivateRoom() && instanceProperties.supportsVariant(table.getVariant()))
                .limit(100)
                .map(TableMapper::toSummary)
                .toList();
    }

    /** Only match into a fresh waiting lobby that actually has humans (never a leftover bot-only table). */
    public boolean canQuickJoinWaitingTable(UUID tableId) {
        PokerTable table = findCashTableCached(tableId);
        if (table == null || table.isPrivateRoom() || table.isTournament() || table.getStatus() != TableStatus.WAITING) {
            return false;
        }
        boolean hasHuman = table.getPlayers().stream().anyMatch(p -> !BotService.isBot(p));
        if (!hasHuman || table.getLastBigBlindSeat() >= 0) {
            return false;
        }
        TexasHoldemEngine engine = engineFor(table);
        return engine.state().getStatus() == GameStatus.WAITING
                && engine.state().getHandNumber() == 0
                && engine.state().getLastBigBlindSeat() < 0;
    }

    public java.util.Optional<UUID> seatedTableId(UUID userId) {
        return tableRepository.findCashTablesByPlayersUserId(userId).stream()
                .filter(table -> instanceProperties.supportsVariant(table.getVariant()))
                .findFirst()
                .map(PokerTable::getId);
    }

    public Optional<TableDetailResponse> activeTable(UUID userId) {
        return tableRepository.findCashTablesByPlayersUserId(userId).stream()
                .filter(table -> instanceProperties.supportsVariant(table.getVariant()))
                .findFirst()
                .map(table -> TableMapper.toDetailForViewer(table, userId));
    }

    public TableDetailResponse createTable(UUID userId, CreateTableRequest request) {
        PreparedTable prepared = prepareNewTable(userId, request, Boolean.TRUE.equals(request.privateRoom()));
        PokerTable saved = saveAndCache(prepared.table());
        TexasHoldemEngine engine = new TexasHoldemEngine(saved.getId().toString(), prepared.config(), prepared.variant());
        applyConfiguredRake(engine);
        engines.put(saved.getId(), engine);
        return TableMapper.toDetailForViewer(saved, userId);
    }

    /** Creates a private room and seats the creator atomically so failed buy-ins leave no orphan rooms. */
    public TableDetailResponse createPrivateRoom(UUID userId, CreateTableRequest request) {
        PreparedTable prepared = prepareNewTable(userId, request, true);
        User creator = prepared.creator();
        assertCanWager(userId);
        var otherTableId = seatedTableId(userId);
        if (otherTableId.isPresent()) {
            leaveOtherSeatedTable(otherTableId.get(), userId);
        }

        PokerTable table = prepared.table();
        TexasHoldemEngine engine = new TexasHoldemEngine(table.getId().toString(), prepared.config(), prepared.variant());
        applyConfiguredRake(engine);
        String escrowId = stakeEscrowService.reserveEntry(
                userId.toString(),
                table.getStartingChips(),
                "Table buy-in"
        );
        try {
            stakeEscrowService.assignToTable(escrowId, table.getId().toString(), null);
            engine.sitPlayer(userId.toString(), creator.getDisplayName());
            PlayerState seated = engine.state().player(userId.toString());
            table.addPlayer(new PokerTablePlayer(creator, seated.getSeat(), seated.getChipStack(), escrowId));
            PokerTable saved = saveAndCache(table);
            seatEscrows.put(seatKey(saved.getId(), userId), escrowId);
            engines.put(saved.getId(), engine);
            TableDetailResponse detail = TableMapper.toDetailForViewer(saved, userId);
            publish(saved.getId(), WsEventType.PLAYER_JOINED);
            return detail;
        } catch (RuntimeException ex) {
            seatEscrows.remove(seatKey(table.getId(), userId));
            engines.remove(table.getId());
            try {
                stakeEscrowService.refundStake(escrowId, "Create room failed, entry returned");
            } catch (RuntimeException refundEx) {
                log.warn("Refund after failed private room create {} failed: {}", escrowId, refundEx.getMessage());
            }
            throw ex;
        }
    }

    private record PreparedTable(User creator, PokerVariant variant, TableConfig config, PokerTable table) {
    }

    private PreparedTable prepareNewTable(UUID userId, CreateTableRequest request, boolean privateRoom) {
        if (draining.get()) {
            throw new InvalidGameActionException("Server is currently draining for maintenance; no new tables can be created.");
        }
        User creator = requireUser(userId);
        String defaultVariant = instanceProperties.isAllVariants()
                ? TexasHoldemVariant.NAME
                : instanceProperties.getGameVariant();
        String variant = request.variant() == null || request.variant().isBlank()
                ? defaultVariant
                : request.variant().trim().toUpperCase();
        PokerVariant pokerVariant;
        try {
            pokerVariant = Variants.create(variant);
        } catch (IllegalArgumentException ex) {
            throw new InvalidGameActionException(ex.getMessage());
        }
        instanceProperties.assertSupportsVariant(pokerVariant.getName());

        int smallBlind = valueOr(request.smallBlind(), tableProperties.getSmallBlind());
        int bigBlind = valueOr(request.bigBlind(), tableProperties.getBigBlind());
        int maxPlayers = valueOr(request.maxPlayers(), Math.min(tableProperties.getMaxPlayers(), pokerVariant.maxPlayers()));
        if (maxPlayers < 2 || maxPlayers > pokerVariant.maxPlayers()) {
            throw new InvalidGameActionException(
                    pokerVariant.getName() + " supports between 2 and " + pokerVariant.maxPlayers() + " players."
            );
        }
        int startingChips = valueOr(request.startingChips(), tableProperties.getStartingChips());
        int maxDrawCount = tableProperties.getMaxDrawCount();
        TableConfig config;
        try {
            config = new TableConfig(smallBlind, bigBlind, startingChips, maxPlayers, maxDrawCount);
        } catch (IllegalArgumentException ex) {
            throw new InvalidGameActionException(ex.getMessage());
        }

        String roomCode = privateRoom ? allocateRoomCode() : null;
        PokerTable table = new PokerTable(
                request.name().trim(),
                pokerVariant.getName(),
                config.smallBlind(),
                config.bigBlind(),
                config.maxPlayers(),
                config.startingChips(),
                creator,
                roomCode,
                privateRoom
        );
        table.setOwnerInstanceId(instanceProperties.getInstanceId());
        table.setOwnerToken(instanceProperties.getProcessToken());
        table.setOwnerEpoch(1L);
        table.setOwnerLeaseUntil(Instant.now().plusSeconds(instanceProperties.getOwnerLeaseSeconds()));
        if (isOperatorUser(userId)) {
            table.setBotsDisabled(true);
        }
        return new PreparedTable(creator, pokerVariant, config, table);
    }

    public TableDetailResponse getTable(UUID tableId) {
        return TableMapper.toDetail(requireTable(tableId));
    }

    public TableDetailResponse getTable(UUID tableId, UUID viewerId) {
        return TableMapper.toDetailForViewer(requireTable(tableId), viewerId);
    }

    public RoomPreviewResponse previewByRoomCode(String rawCode) {
        return previewByRoomCode(rawCode, null);
    }

    public RoomPreviewResponse previewByRoomCode(String rawCode, String expectedVariant) {
        PokerTable table = requirePrivateRoomByCode(rawCode, expectedVariant);
        synchronized (lockFor(table.getId())) {
            TexasHoldemEngine engine = engineFor(table);
            boolean handInProgress = engine.state().isHandInProgress()
                    || engine.state().isBettingActive()
                    || engine.state().getStatus() == GameStatus.PAYOUT;
            return new RoomPreviewResponse(
                    table.getId(),
                    table.getName(),
                    table.getVariant(),
                    table.getSmallBlind(),
                    table.getBigBlind(),
                    table.getStartingChips(),
                    table.getMaxPlayers(),
                    table.getPlayers().size(),
                    table.getStatus().name(),
                    handInProgress,
                    table.getRoomCode()
            );
        }
    }

    public TableDetailResponse joinByRoomCode(UUID userId, String rawCode) {
        return joinByRoomCode(userId, rawCode, null);
    }

    public TableDetailResponse joinByRoomCode(UUID userId, String rawCode, String expectedVariant) {
        PokerTable table = requirePrivateRoomByCode(rawCode, expectedVariant);
        String code = table.getRoomCode();
        if (table.getPlayers().size() >= table.getMaxPlayers()
                && findSeated(table, userId).isEmpty()) {
            throw new InvalidGameActionException("This room is full.");
        }
        if (findSeated(table, userId).isPresent()) {
            return TableMapper.toDetailForViewer(table, userId);
        }
        return joinTableInternal(table.getId(), userId, new JoinTableRequest(null, null, code), true);
    }

    private PokerTable requirePrivateRoomByCode(String rawCode, String expectedVariant) {
        String code = normalizeRoomCode(rawCode);
        PokerTable table = tableRepository.findByRoomCodeIgnoreCase(code)
                .orElseThrow(() -> new InvalidGameActionException("No room found for code " + code + "."));
        if (table.isTournament() || !table.isPrivateRoom()) {
            throw new InvalidGameActionException("That table is not joinable by invite code.");
        }
        if (table.getStatus() != TableStatus.WAITING && table.getStatus() != TableStatus.PLAYING) {
            throw new InvalidGameActionException("This room is no longer accepting players.");
        }
        instanceProperties.assertSupportsVariant(table.getVariant());
        if (expectedVariant != null && !expectedVariant.isBlank()) {
            String resolvedExpected = Variants.create(expectedVariant).getName();
            if (!resolvedExpected.equalsIgnoreCase(table.getVariant())) {
                throw new InvalidGameActionException(
                        "Room code " + code + " belongs to " + table.getVariant() + ", not " + resolvedExpected + "."
                );
            }
        }
        assertOwnerOrClaim(table);
        return table;
    }

    private String allocateRoomCode() {
        for (int attempt = 0; attempt < 24; attempt++) {
            String code = randomRoomCode();
            if (!tableRepository.existsByRoomCodeIgnoreCase(code)) {
                return code;
            }
        }
        throw new InvalidGameActionException("Could not allocate a room code. Try again.");
    }

    private static String randomRoomCode() {
        // Avoid ambiguous 0/O/1/I characters for easy sharing.
        final String alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        StringBuilder sb = new StringBuilder(6);
        java.util.concurrent.ThreadLocalRandom rng = java.util.concurrent.ThreadLocalRandom.current();
        for (int i = 0; i < 6; i++) {
            sb.append(alphabet.charAt(rng.nextInt(alphabet.length())));
        }
        return sb.toString();
    }

    private static String normalizeRoomCode(String raw) {
        if (raw == null) {
            throw new InvalidGameActionException("Room code is required.");
        }
        String code = raw.trim().toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        if (code.length() < 4 || code.length() > 12) {
            throw new InvalidGameActionException("Enter a valid room code.");
        }
        return code;
    }

    private void leaveOtherSeatedTable(UUID otherTableId, UUID userId) {
        try {
            leaveTable(otherTableId, userId);
        } catch (ApiException ex) {
            if (ErrorCodes.WALLET_UNAVAILABLE.equals(ex.getCode())
                    || "OPERATOR_SESSION_EXPIRED".equals(ex.getCode())) {
                throw ex;
            }
        } catch (RuntimeException ignored) {
        }
    }

    public TableDetailResponse joinTable(UUID tableId, UUID userId, JoinTableRequest request) {
        return joinTable(tableId, userId, request, null);
    }

    public TableDetailResponse joinTable(UUID tableId, UUID userId, JoinTableRequest request, String deviceId) {
        TableDetailResponse detail = joinTableInternal(tableId, userId, request, false);
        if (deviceId != null && !deviceId.isBlank()) {
            claimDevice(tableId, userId, deviceId);
        }
        return detail;
    }

    private TableDetailResponse joinTableInternal(UUID tableId, UUID userId, JoinTableRequest request, boolean authorizedByInviteCode) {
        synchronized (lockFor(tableId)) {
            PokerTable table = requireTable(tableId);
            User user = requireUser(userId);
            var alreadySeated = findSeated(table, userId);
            if (alreadySeated.isPresent()) {
                PokerTablePlayer existingSeat = alreadySeated.get();
                if (existingSeat.isLeaveAfterHand()) {
                    existingSeat.setLeaveAfterHand(false);
                    TexasHoldemEngine liveEngine = engineFor(table);
                    liveEngine.setConnected(userId.toString(), true);
                    saveAndCache(table);
                    publish(tableId, WsEventType.PLAYER_RECONNECTED);
                    return TableMapper.toDetailForViewer(table, userId);
                }
                throw new InvalidGameActionException("You are already seated at this table.");
            }

            boolean bot = BotService.isBot(user);
            if (bot && isOperatorTable(table)) {
                throw new InvalidGameActionException("Bots are not allowed on real-money operator tables.");
            }
            if (!bot && (isOperatorUser(userId) || isOperatorTable(table))) {
                table.setBotsDisabled(true);
            }
            TexasHoldemEngine engine = engineFor(table);
            if (!bot) {
                if (table.isPrivateRoom() && !authorizedByInviteCode) {
                    boolean creatorInitialSit = userId.equals(table.getCreatedById()) && table.getPlayers().isEmpty();
                    boolean codeMatch = request != null
                            && request.roomCode() != null
                            && normalizeRoomCode(request.roomCode()).equalsIgnoreCase(table.getRoomCode());
                    if (!creatorInitialSit && !codeMatch) {
                        throw new InvalidGameActionException("A valid room code is required to join a private room.");
                    }
                }
                assertCanWager(userId);
                if (engine.state().isHandInProgress() || engine.state().isBettingActive()
                        || engine.state().getStatus() == GameStatus.PAYOUT) {
                    if (table.isPrivateRoom()) {
                        throw new GameActionException(
                                ErrorCodes.GAME_ALREADY_STARTED,
                                "Hand #" + engine.state().getHandNumber()
                                        + " is currently in progress. Wait a few seconds for it to finish, then join again."
                        );
                    }
                    throw GameActionException.alreadyStarted();
                }
                if (table.getPlayers().size() >= table.getMaxPlayers()) {
                    throw table.isPrivateRoom()
                            ? new InvalidGameActionException("This room is full.")
                            : GameActionException.seatUnavailable();
                }
                if (request != null && request.seat() != null) {
                    int seat = request.seat();
                    if (seat < 0 || seat >= table.getMaxPlayers() || engine.state().playerAt(seat) != null) {
                        throw GameActionException.seatUnavailable();
                    }
                }
                var otherTableId = seatedTableId(userId);
                if (otherTableId.isPresent() && !otherTableId.get().equals(tableId)) {
                    leaveOtherSeatedTable(otherTableId.get(), userId);
                }
            }

            String escrowId = request != null ? request.prepaidEscrowId() : null;
            boolean reservedHere = !bot && (escrowId == null || escrowId.isBlank());
            boolean realMoneyPlayer = !bot && isOperatorUser(userId);
            BuyInLimitService.BuyInReservation limitReservation = null;
            if (!bot) {
                if (reservedHere && realMoneyPlayer && buyInLimitService != null) {
                    limitReservation = buyInLimitService.reserveBuyIn(userId.toString(), table.getStartingChips());
                }
                if (reservedHere) {
                    try {
                        escrowId = stakeEscrowService.reserveEntry(
                                userId.toString(),
                                table.getStartingChips(),
                                "Table buy-in"
                        );
                    } catch (RuntimeException ex) {
                        if (limitReservation != null) {
                            buyInLimitService.releaseBuyIn(limitReservation);
                        }
                        throw ex;
                    }
                }
                stakeEscrowService.assignToTable(escrowId, tableId.toString(), null);
                seatEscrows.put(seatKey(tableId, userId), escrowId);
            }

            TexasHoldemEngine.Snapshot beforeSit = engine.snapshot();
            List<PokerTablePlayer> playersBeforeSit = table.snapshotPlayers();
            TableStatus statusBeforeSit = table.getStatus();
            try {
                if (request != null && request.seat() != null) {
                    engine.sitPlayer(userId.toString(), user.getDisplayName(), request.seat(), table.getStartingChips());
                } else {
                    engine.sitPlayer(userId.toString(), user.getDisplayName());
                }

                PlayerState seated = engine.state().player(userId.toString());
                PokerTablePlayer seatedPlayer = new PokerTablePlayer(user, seated.getSeat(), seated.getChipStack(), escrowId);
                table.addPlayer(seatedPlayer);
                saveAndCache(table);
            } catch (RuntimeException ex) {
                engines.put(tableId, TexasHoldemEngine.restore(beforeSit));
                table.restoreSnapshot(statusBeforeSit, playersBeforeSit);
                seatEscrows.remove(seatKey(tableId, userId));
                if (reservedHere && escrowId != null) {
                    try {
                        stakeEscrowService.refundStake(escrowId, "Join failed, entry returned");
                    } catch (RuntimeException refundEx) {
                        log.warn("Refund after failed join {} failed: {}", escrowId, refundEx.getMessage());
                    }
                }
                throw ex;
            }

            TableDetailResponse detail = TableMapper.toDetailForViewer(requireTable(tableId), userId);
            publish(tableId, WsEventType.PLAYER_JOINED);
            return detail;
        }
    }

    public TableDetailResponse leaveTable(UUID tableId, UUID userId) {
        synchronized (lockFor(tableId)) {
            PokerTable table = requireTable(tableId);
            PokerTablePlayer seated = findSeated(table, userId)
                    .orElseThrow(() -> new InvalidGameActionException("You are not seated at this table."));
            TexasHoldemEngine engine = engineFor(table);
            TexasHoldemEngine.Snapshot engineBefore = engine.snapshot();
            List<PokerTablePlayer> playersBefore = table.snapshotPlayers();
            TableStatus statusBefore = table.getStatus();
            UUID createdByBefore = table.getCreatedById();
            String seatEscrowKey = seatKey(tableId, userId);
            String trackedEscrowBefore = seatEscrows.get(seatEscrowKey);
            GameStatus gameStatusBefore = engine.state().getStatus();
            boolean handWasActive = engine.state().isHandInProgress()
                    || engine.state().isBettingActive()
                    || engine.state().isDiscardActive()
                    || engine.state().isDrawActive();
            PlayerState leavingPlayer = engine.state().player(userId.toString());
            int handNumAtLeave = engine.state().getHandNumber();
            int potAtLeave = engine.state().getPot();
            List<String> leavingCards = leavingPlayer != null
                    ? leavingPlayer.getHoleCards().stream().map(Card::code).toList()
                    : List.of();
            List<String> boardAtLeave = engine.state().getCommunityCards().stream().map(Card::code).toList();
            List<HandHistoryService.DepartedParticipant> departedBefore = snapshotDeparted(tableId);

            try {
                verifyActiveOwnershipFence(table);
                if (handWasActive && leavingPlayer != null && leavingPlayer.isAllIn()) {
                    engine.abandonSeat(userId.toString());
                    seated.setLeaveAfterHand(true);
                    saveAndCache(table);
                    TableDetailResponse detail = TableMapper.toDetail(table);
                    publish(tableId, WsEventType.PLAYER_DISCONNECTED);
                    return detail;
                }
                int cashOut = leavingPlayer != null ? leavingPlayer.getChipStack() : seated.getChipStack();
                engine.abandonSeat(userId.toString());
                table.removePlayer(seated);
                String cashOutTranId = "CASHOUT_" + tableId + "_" + seated.getId();
                settleSeatWallet(tableId, userId, cashOut, BotService.isBot(seated), seated.getEscrowId(), cashOutTranId);
                promoteNextHostIfNeeded(table, userId);
                HandHistoryService.DepartedParticipant departed = null;
                if (handWasActive && leavingPlayer != null) {
                    int startStack = handStartStacks.getOrDefault(tableId, Map.of())
                            .getOrDefault(userId.toString(), leavingPlayer.getChipStack() + leavingPlayer.getHandContribution());
                    int netChips = cashOut - startStack;
                    departed = new HandHistoryService.DepartedParticipant(
                            userId.toString(),
                            seated.getUsername(),
                            cashOut,
                            netChips,
                            potAtLeave,
                            leavingCards,
                            boardAtLeave
                    );
                    departedDuringHand.computeIfAbsent(tableId, k -> new ArrayList<>()).add(departed);
                }
                syncStatusAndStacks(table, engine);
                if (handWasActive && leavingPlayer != null && engine.state().getStatus() == GameStatus.NEXT_HAND) {
                    preparePendingSettlement(table, engine);
                }
                boolean deletingEmptyPrivateRoom = table.isPrivateRoom() && table.getPlayers().isEmpty();
                if (!deletingEmptyPrivateRoom) {
                    saveAndCache(table);
                }
                if (handWasActive && leavingPlayer != null) {
                    if (engine.state().getStatus() == GameStatus.NEXT_HAND) {
                        recordIfHandCompleted(table, engine, gameStatusBefore);
                    } else if (!BotService.isBot(seated)) {
                        recordMidHandLeaveSafely(table, handNumAtLeave, departed);
                    }
                }
                if (deletingEmptyPrivateRoom) {
                    TableDetailResponse detail = TableMapper.toDetail(table);
                    cleanupDeletedPrivateRoom(table);
                    return detail;
                }
                TableDetailResponse detail = TableMapper.toDetail(requireTable(tableId));
                publish(tableId, WsEventType.PLAYER_LEFT);
                return detail;
            } catch (RuntimeException ex) {
                engines.put(tableId, TexasHoldemEngine.restore(engineBefore));
                table.restoreSnapshot(statusBefore, playersBefore);
                table.setCreatedById(createdByBefore);
                restoreDeparted(tableId, departedBefore);
                if (trackedEscrowBefore != null) {
                    seatEscrows.put(seatEscrowKey, trackedEscrowBefore);
                }
                throw ex;
            }
        }
    }

    private void promoteNextHostIfNeeded(PokerTable table, UUID departedUserId) {
        if (!table.isPrivateRoom() || departedUserId == null || !departedUserId.equals(table.getCreatedById())) {
            return;
        }
        table.getPlayers().stream()
                .filter(player -> !BotService.isBot(player))
                .findFirst()
                .ifPresent(nextHost -> table.setCreatedById(nextHost.getUserId()));
    }

    private void cleanupDeletedPrivateRoom(PokerTable table) {
        UUID tableId = table.getId();
        engines.remove(tableId);
        tableCache.remove(tableId);
        turnTimers.remove(tableId);
        clearHandTracking(tableId);
        tableRepository.delete(table);
        locks.remove(tableId);
    }

    public TableStateResponse startTable(UUID tableId, UUID userId) {
        return startTable(tableId, userId, null);
    }

    public TableStateResponse startTable(UUID tableId, UUID userId, String deviceId) {
        synchronized (lockFor(tableId)) {
            PokerTable table = requireTable(tableId);
            if (findSeated(table, userId).isEmpty()) {
                throw new InvalidGameActionException("You must be seated to start the table.");
            }
            if (deviceId != null && !deviceId.isBlank()) {
                claimDevice(tableId, userId, deviceId);
            }
            assertCanWager(userId);
            TexasHoldemEngine engine = engineFor(table);
            TexasHoldemEngine.Snapshot engineBefore = engine.snapshot();
            List<PokerTablePlayer> playersBefore = table.snapshotPlayers();
            TableStatus statusBefore = table.getStatus();
            UUID createdByBefore = table.getCreatedById();
            Map<String, Integer> startStacksBefore = snapshotStartStacks(tableId);
            Set<String> humansBefore = snapshotHumanIds(tableId);
            List<HandHistoryService.DepartedParticipant> departedBefore = snapshotDeparted(tableId);
            GameStatus gameStatusBefore = engine.state().getStatus();
            try {
                verifyActiveOwnershipFence(table);
                if (table.getPendingSettlement() != null) {
                    flushPendingSettlement(table, engine);
                }
                removeDepartedEnginePlayers(table, engine);
                if (!evictExpiredOperatorPlayers(table, engine)) {
                    throw new ApiException(HttpStatus.UNAUTHORIZED, "OPERATOR_SESSION_EXPIRED",
                            "A seated operator session has expired and cannot wager.");
                }
                fundRebuys(table, engine);
                if (table.isPrivateRoom()) {
                    if (!userId.equals(table.getCreatedById())) {
                        throw new InvalidGameActionException("Only the host can start this room.");
                    }
                    if (engine.state().getPlayers().size() < 2) {
                        throw new InvalidGameActionException("Need at least 2 players to start.");
                    }
                }
                captureHandStart(table, engine);
                engine.startHand();
                syncStatusAndStacks(table, engine);
                saveAndCache(table);
                recordIfHandCompleted(table, engine, gameStatusBefore);
                TableStateResponse state = TableMapper.toSanitizedState(table, engine, userId, syncTurnTimer(table, engine));
                publish(tableId, WsEventType.HAND_STARTED);
                return state;
            } catch (RuntimeException ex) {
                engines.put(tableId, TexasHoldemEngine.restore(engineBefore));
                table.restoreSnapshot(statusBefore, playersBefore);
                table.setCreatedById(createdByBefore);
                restoreHandTracking(tableId, startStacksBefore, humansBefore, departedBefore);
                throw ex;
            }
        }
    }

    public boolean maybeStartNextHand(UUID tableId) {
        synchronized (lockFor(tableId)) {
            PokerTable table = findCashTableCached(tableId);
            if (table == null || table.isTournament()) {
                return false;
            }
            TexasHoldemEngine engine = engineFor(table);
            GameStatus status = engine.state().getStatus();
            if (status != GameStatus.WAITING && status != GameStatus.NEXT_HAND) {
                return false;
            }
            TexasHoldemEngine.Snapshot engineBefore = engine.snapshot();
            List<PokerTablePlayer> playersBefore = table.snapshotPlayers();
            TableStatus statusBefore = table.getStatus();
            UUID createdByBefore = table.getCreatedById();
            Map<String, Integer> startStacksBefore = snapshotStartStacks(tableId);
            Set<String> humansBefore = snapshotHumanIds(tableId);
            List<HandHistoryService.DepartedParticipant> departedBefore = snapshotDeparted(tableId);
            try {
                verifyActiveOwnershipFence(table);
                if (table.getPendingSettlement() != null) {
                    flushPendingSettlement(table, engine);
                }
                removeDepartedEnginePlayers(table, engine);
                if (!evictExpiredOperatorPlayers(table, engine)) {
                    engine.state().setStatus(GameStatus.WAITING);
                    syncStatusAndStacks(table, engine);
                    saveAndCache(table);
                    return false;
                }
                fundRebuys(table, engine);
                if (table.isPrivateRoom() && table.getPlayers().isEmpty()) {
                    cleanupDeletedPrivateRoom(table);
                    return false;
                }
                if (engine.state().getPlayers().size() < 2) {
                    engine.state().setStatus(GameStatus.WAITING);
                    syncStatusAndStacks(table, engine);
                    saveAndCache(table);
                    return false;
                }
                captureHandStart(table, engine);
                engine.startHand();
                syncStatusAndStacks(table, engine);
                saveAndCache(table);
                recordIfHandCompleted(table, engine, GameStatus.STARTING);
                syncTurnTimer(table, engine);
                publish(tableId, WsEventType.HAND_STARTED);
                return true;
            } catch (RuntimeException ex) {
                engines.put(tableId, TexasHoldemEngine.restore(engineBefore));
                table.restoreSnapshot(statusBefore, playersBefore);
                table.setCreatedById(createdByBefore);
                restoreHandTracking(tableId, startStacksBefore, humansBefore, departedBefore);
                log.debug("Auto-start next hand held for {}: {}", tableId, ex.getMessage());
                return false;
            }
        }
    }

    /** Removes expired-session players before dealing; returns false if any expired player with chips could not cash out. */
    private boolean evictExpiredOperatorPlayers(PokerTable table, TexasHoldemEngine engine) {
        List<PokerTablePlayer> blocked = new ArrayList<>();
        for (PokerTablePlayer seated : table.getPlayers()) {
            if (!BotService.isBot(seated) && walletService.isOperatorWageringBlocked(seated.getUserId().toString())) {
                blocked.add(seated);
            }
        }
        boolean allCleared = true;
        for (PokerTablePlayer seated : blocked) {
            PlayerState live = engine.state().player(seated.getUserId().toString());
            int cashOut = live != null ? live.getChipStack() : seated.getChipStack();
            String cashOutTranId = "CASHOUT_" + table.getId() + "_" + seated.getId();
            try {
                if (cashOut > 0) {
                    settleSeatWallet(table.getId(), seated.getUserId(), cashOut, false, seated.getEscrowId(), cashOutTranId);
                } else {
                    settleSeatWallet(table.getId(), seated.getUserId(), 0, false, seated.getEscrowId(), cashOutTranId);
                }
                engine.abandonSeat(seated.getUserId().toString());
                table.removePlayer(seated);
                promoteNextHostIfNeeded(table, seated.getUserId());
                publish(table.getId(), WsEventType.PLAYER_LEFT);
            } catch (RuntimeException ex) {
                log.warn("Expired operator player {} could not be cashed out yet at {}: {}", seated.getUsername(), table.getId(), ex.getMessage());
                allCleared = false;
            }
        }
        return allCleared;
    }

    private void fundRebuys(PokerTable table, TexasHoldemEngine engine) {
        int buyIn = table.getStartingChips();
        List<PokerTablePlayer> toRemove = new ArrayList<>();
        for (PokerTablePlayer seated : table.getPlayers()) {
            if (seated.isLeaveAfterHand()) {
                continue;
            }
            PlayerState live = engine.state().player(seated.getUserId().toString());
            if (live == null || live.getChipStack() > 0) {
                continue;
            }
            if (BotService.isBot(seated)) {
                engine.rebuy(seated.getUserId().toString(), buyIn, live.getUsername() + " received a house rebuy");
                continue;
            }
            String rebuyTranId = "REBUY_" + table.getId() + "_" + seated.getUserId() + "_" + engine.state().getHandNumber();
            BuyInLimitService.BuyInReservation limitReservation = null;
            try {
                if (isOperatorUser(seated.getUserId()) && buyInLimitService != null) {
                    limitReservation = buyInLimitService.reserveBuyIn(seated.getUserId().toString(), buyIn);
                }
                String escrowId = stakeEscrowService.reserveRebuy(
                        seated.getUserId().toString(),
                        buyIn,
                        table.getId().toString(),
                        rebuyTranId
                );
                stakeEscrowService.assignToTable(escrowId, table.getId().toString(), null);
                seatEscrows.put(seatKey(table.getId(), seated.getUserId()), escrowId);
                seated.setEscrowId(escrowId);
                engine.rebuy(seated.getUserId().toString(), buyIn, live.getUsername() + " rebought for ₹" + buyIn);
            } catch (InsufficientBalanceException ex) {
                if (limitReservation != null) {
                    buyInLimitService.releaseBuyIn(limitReservation);
                }
                log.info("Player {} cannot rebuy at {}: {}", seated.getUsername(), table.getId(), ex.getMessage());
                toRemove.add(seated);
            } catch (ApiException ex) {
                if (limitReservation != null) {
                    buyInLimitService.releaseBuyIn(limitReservation);
                }
                if ("OPERATOR_SESSION_EXPIRED".equals(ex.getCode()) || "BUY_IN_LIMIT_EXCEEDED".equals(ex.getCode())) {
                    log.info("Removing player {} from {} after rebuy rejection ({})", seated.getUsername(), table.getId(), ex.getCode());
                    toRemove.add(seated);
                } else {
                    throw ex;
                }
            } catch (RuntimeException ex) {
                if (limitReservation != null) {
                    buyInLimitService.releaseBuyIn(limitReservation);
                }
                throw ex;
            }
        }
        for (PokerTablePlayer seated : toRemove) {
            int cashOut = 0;
            engine.abandonSeat(seated.getUserId().toString());
            table.removePlayer(seated);
            promoteNextHostIfNeeded(table, seated.getUserId());
            settleSeatWallet(table.getId(), seated.getUserId(), cashOut, false, seated.getEscrowId(), "CASHOUT_" + table.getId() + "_" + seated.getId());
            publish(table.getId(), WsEventType.PLAYER_LEFT);
        }
    }

    private void settleSeatWallet(UUID tableId, UUID userId, int cashOutChips, boolean bot, String knownEscrowId, String cashOutTranId) {
        if (bot) {
            seatEscrows.remove(seatKey(tableId, userId));
            return;
        }
        String roundId = resolveSeatRoundId(tableId, userId, knownEscrowId);
        if (cashOutChips > 0) {
            walletService.credit(
                    userId.toString(),
                    BigDecimal.valueOf(cashOutChips),
                    WalletService.TX_TABLE_CASH_OUT,
                    cashOutTranId,
                    roundId,
                    "Table cash-out",
                    Map.of("tableId", tableId.toString(), "roundId", roundId, "chips", cashOutChips)
            );
        } else {
            walletService.settleZeroWin(
                    userId.toString(),
                    cashOutTranId,
                    roundId,
                    "Table cash-out (0 chips)",
                    Map.of("tableId", tableId.toString(), "roundId", roundId, "chips", 0)
            );
        }
        seatEscrows.remove(seatKey(tableId, userId));
        // Close every OPEN escrow for this seat (buy-in + rebuys) only after wallet confirmation.
        for (var escrow : stakeEscrowService.findOpenForPlayer(userId.toString())) {
            boolean sameTable = tableId.toString().equals(escrow.getTableId());
            boolean known = knownEscrowId != null && knownEscrowId.equals(escrow.getId());
            if (sameTable || known) {
                closeEscrowSettled(escrow.getId());
            }
        }
    }

    private String resolveSeatRoundId(UUID tableId, UUID userId, String knownEscrowId) {
        if (knownEscrowId != null && !knownEscrowId.isBlank()) {
            var known = stakeEscrowService.find(knownEscrowId);
            if (known.isPresent() && known.get().getRoundId() != null && !known.get().getRoundId().isBlank()) {
                return known.get().getRoundId();
            }
            if (knownEscrowId.startsWith("STAKE_")) {
                return knownEscrowId;
            }
        }
        return stakeEscrowService.findOpenForPlayerAtTable(userId.toString(), tableId.toString())
                .map(com.poker.wallet.StakeEscrow::getRoundId)
                .filter(id -> id != null && !id.isBlank())
                .orElse(tableId.toString());
    }

    private void closeEscrowSettled(String escrowId) {
        if (escrowId == null) {
            return;
        }
        if (stakeEscrowService.beginSettlement(escrowId) || stakeEscrowService.find(escrowId).isPresent()) {
            stakeEscrowService.completeSettlement(escrowId);
        }
    }

    /** Refunds OPEN escrows whose player is no longer seated (restart / abandoned tables). */
    public int recoverOrphanEscrows() {
        var allCashTables = tableRepository.findAllByOrderByCreatedAtDesc();
        var tableVariants = new HashMap<String, String>();
        var seatedKeys = new java.util.HashSet<String>();
        for (PokerTable t : allCashTables) {
            if (t.getId() != null) {
                tableVariants.put(t.getId().toString(), t.getVariant());
                for (PokerTablePlayer p : t.getPlayers()) {
                    seatedKeys.add(t.getId() + ":" + p.getUserId());
                }
            }
        }
        int refunded = 0;
        for (var escrow : stakeEscrowService.findAllOpen()) {
            String tableId = escrow.getTableId();
            if (tableId != null) {
                String variant = tableVariants.get(tableId);
                if (variant != null && !instanceProperties.supportsVariant(variant)) {
                    continue;
                }
                if (variant == null && !instanceProperties.isAllVariants()
                        && !instanceProperties.getInstanceId().equals(escrow.getHolderNode())) {
                    continue;
                }
            } else if (!instanceProperties.isAllVariants()
                    && !instanceProperties.getInstanceId().equals(escrow.getHolderNode())) {
                continue;
            }
            String seat = tableId + ":" + escrow.getPlayerId();
            boolean seated = tableId != null && seatedKeys.contains(seat);
            if (!seated) {
                try {
                    if (stakeEscrowService.refundStake(escrow.getId(), "Orphan seat recovered, entry returned")) {
                        refunded++;
                    }
                } catch (RuntimeException ex) {
                    log.warn("Orphan escrow refund failed for {}: {}", escrow.getId(), ex.getMessage());
                }
            }
        }
        if (refunded > 0) {
            log.info("Recovered {} orphan stake escrow(s)", refunded);
        }
        return refunded;
    }

    public boolean isOperatorTable(PokerTable table) {
        if (table == null) {
            return false;
        }
        return table.isBotsDisabled()
                || (table.getCreatedById() != null && isOperatorUser(table.getCreatedById()))
                || hasOperatorHuman(table);
    }

    private boolean isOperatorUser(UUID userId) {
        return operatorSessions != null && userId != null && operatorSessions.findByPlayerId(userId.toString()).isPresent();
    }

    private boolean hasOperatorHuman(PokerTable table) {
        if (operatorSessions == null || table == null) {
            return false;
        }
        for (PokerTablePlayer seated : table.getPlayers()) {
            if (!BotService.isBot(seated) && isOperatorUser(seated.getUserId())) {
                return true;
            }
        }
        return false;
    }

    public void setOperatorSessionsForTest(OperatorSessionRepository operatorSessions) {
        this.operatorSessions = operatorSessions;
    }

    public void setBuyInLimitServiceForTest(BuyInLimitService buyInLimitService) {
        this.buyInLimitService = buyInLimitService;
    }

    private static String seatKey(UUID tableId, UUID userId) {
        return tableId + ":" + userId;
    }

    public TableStateResponse getStateForUser(UUID tableId, UUID userId) {
        PokerTable table = requireTable(tableId);
        requireUser(userId);
        synchronized (lockFor(tableId)) {
            TexasHoldemEngine engine = engineFor(table);
            return TableMapper.toSanitizedState(table, engine, userId, syncTurnTimer(table, engine));
        }
    }

    public TableStateResponse getState(UUID tableId, UUID userId) {
        return getState(tableId, userId, null);
    }

    public TableStateResponse getState(UUID tableId, UUID userId, String deviceId) {
        PokerTable table = requireTable(tableId);
        requireUser(userId);
        synchronized (lockFor(tableId)) {
            assertActiveDevice(tableId, userId, deviceId);
            TexasHoldemEngine engine = engineFor(table);
            return TableMapper.toSanitizedState(table, engine, userId, syncTurnTimer(table, engine));
        }
    }

    public void claimDevice(UUID tableId, UUID userId, String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return;
        }
        synchronized (lockFor(tableId)) {
            PokerTable table = requireTable(tableId);
            String key = tableId + ":" + userId;
            String previous = table.getActiveDevices().put(userId.toString(), deviceId);
            activeDeviceByUserTable.put(key, deviceId);
            if (previous != null && !previous.equals(deviceId)) {
                retiredDevicesByUserTable.computeIfAbsent(key, k -> ConcurrentHashMap.newKeySet()).add(previous);
            }
            saveAndCache(table);
        }
    }

    public void assertActiveDevice(UUID tableId, UUID userId, String deviceId) {
        PokerTable table = requireTable(tableId);
        String key = tableId + ":" + userId;
        String active = table.getActiveDevices().get(userId.toString());
        if (active == null) {
            active = activeDeviceByUserTable.get(key);
        }
        if (active == null) {
            if (deviceId != null && !deviceId.isBlank()) {
                synchronized (lockFor(tableId)) {
                    PokerTable locked = requireTable(tableId);
                    String current = locked.getActiveDevices().get(userId.toString());
                    if (current == null) {
                        locked.getActiveDevices().put(userId.toString(), deviceId);
                        activeDeviceByUserTable.put(key, deviceId);
                        saveAndCache(locked);
                        return;
                    }
                    active = current;
                }
            } else {
                return;
            }
        }
        if (deviceId == null || deviceId.isBlank() || !active.equals(deviceId)) {
            throw new ApiException(HttpStatus.CONFLICT, "DEVICE_REPLACED",
                    "A newer device is active for this table.");
        }
    }

    /** Computes sanitized views for all table subscribers in a single lock & zero per-user DB reads. */
    public Map<UUID, TableStateResponse> getStatesForBroadcast(UUID tableId, Collection<UUID> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        synchronized (lockFor(tableId)) {
            PokerTable table = requireTable(tableId);
            TexasHoldemEngine engine = engineFor(table);
            Instant deadline = syncTurnTimer(table, engine);
            Map<UUID, TableStateResponse> states = new HashMap<>(userIds.size() * 2);
            for (UUID userId : userIds) {
                states.put(userId, TableMapper.toSanitizedState(table, engine, userId, deadline));
            }
            return states;
        }
    }

    /** When the player to act must move by; empty when nobody is on the clock. */
    public Optional<Instant> turnDeadline(UUID tableId) {
        synchronized (lockFor(tableId)) {
            PokerTable table = findCashTableCached(tableId);
            if (table == null || table.isTournament()) {
                turnTimers.remove(tableId);
                return Optional.empty();
            }
            return Optional.ofNullable(syncTurnTimer(table, engineFor(table)));
        }
    }

    /**
     * Acts for a player whose turn clock ran out: check when free, otherwise fold
     * (or keep every card in a draw / throw the first card in Pineapple).
     */
    public boolean enforceTurnTimeout(UUID tableId) {
        synchronized (lockFor(tableId)) {
            PokerTable table = findCashTableCached(tableId);
            TurnTimer timer = turnTimers.get(tableId);
            if (table == null || table.isTournament() || timer == null || Instant.now().isBefore(timer.deadline())) {
                return false;
            }
            TexasHoldemEngine engine = engineFor(table);
            GameState state = engine.state();
            PlayerState actor = state.currentPlayer();
            if (actor == null || !timer.signature().equals(turnSignature(state))) {
                return false;
            }
            PlayerAction action = timeoutAction(actor.getPlayerId(), engine.legalActions(actor.getPlayerId()), state);
            if (action == null) {
                return false;
            }
            GameStatus before = state.getStatus();
            int communityBefore = state.getCommunityCards().size();
            try {
                verifyActiveOwnershipFence(table);
                int prevTimeouts = actor.getConsecutiveTimeouts();
                engine.apply(action);
                actor.setConsecutiveTimeouts(prevTimeouts + 1);
                if (actor.getConsecutiveTimeouts() >= 2
                        && !actor.isSittingOut()
                        && !com.poker.bot.BotIdentity.isBotUsername(actor.getUsername())) {
                    actor.setSittingOut(true);
                    actor.setSitOutSince(Instant.now());
                }
            } catch (RuntimeException ex) {
                log.warn("Turn timeout action failed at {}: {}", tableId, ex.getMessage());
                turnTimers.remove(tableId);
                return false;
            }
            syncStatusAndStacks(table, engine);
            if (before != GameStatus.NEXT_HAND && state.getStatus() == GameStatus.NEXT_HAND) {
                preparePendingSettlement(table, engine);
            }
            saveAndCache(table);
            recordIfHandCompleted(table, engine, before);
            syncTurnTimer(table, engine);
            publish(tableId, eventAfterAction(before, engine, communityBefore));
            return true;
        }
    }

    private static PlayerAction timeoutAction(String playerId, LegalActions legal, GameState state) {
        if (legal.allows(ActionType.CHECK)) {
            return PlayerAction.check(playerId);
        }
        if (legal.allows(ActionType.DISCARD)) {
            PlayerState actor = state.player(playerId);
            int lastIndex = actor == null ? 0 : Math.max(0, actor.getHoleCards().size() - 1);
            return state.isDrawActive() ? PlayerAction.draw(playerId, List.of()) : PlayerAction.discard(playerId, lastIndex);
        }
        if (legal.allows(ActionType.FOLD)) {
            return PlayerAction.fold(playerId);
        }
        return null;
    }

    private Instant syncTurnTimer(PokerTable table, TexasHoldemEngine engine) {
        GameState state = engine.state();
        boolean waitingOnPlayer = state.isBettingActive() || state.isDiscardActive() || state.isDrawActive();
        if (!waitingOnPlayer || state.currentPlayer() == null) {
            turnTimers.remove(table.getId());
            return null;
        }
        String signature = turnSignature(state);
        TurnTimer current = turnTimers.get(table.getId());
        if (current != null && current.signature().equals(signature)) {
            return current.deadline();
        }
        long dealLeadMs = current == null || current.handNumber() != state.getHandNumber()
                ? DealTiming.dealAnimationMs(state.getPlayers().size(), Variants.create(table.getVariant()).getInitialHoleCards())
                : 0;
        PlayerState actor = state.currentPlayer();
        long disconnectGraceMs = 0L;
        if (!actor.isConnected()
                && !actor.isDisconnectGraceUsedThisHand()
                && !com.poker.bot.BotIdentity.isBotUsername(actor.getUsername())) {
            disconnectGraceMs = 30_000L;
            actor.setDisconnectGraceUsedThisHand(true);
        }
        Instant deadline = Instant.now().plusMillis(dealLeadMs + tableProperties.getTurnSeconds() * 1000L + disconnectGraceMs);
        turnTimers.put(table.getId(), new TurnTimer(signature, state.getHandNumber(), deadline));
        return deadline;
    }

    private static String turnSignature(GameState state) {
        return state.getHandNumber() + ":" + state.getCurrentTurnSeat() + ":" + state.getStatus() + ":" + state.getEvents().size();
    }

    public TableStateResponse applyAction(UUID tableId, UUID userId, GameActionRequest request) {
        return applyAction(tableId, userId, request, null);
    }

    public TableStateResponse applyAction(UUID tableId, UUID userId, GameActionRequest request, String deviceId) {
        synchronized (lockFor(tableId)) {
            assertActiveDevice(tableId, userId, deviceId);
            PokerTable table = requireTable(tableId);
            User actor = requireUser(userId);
            if (findSeated(table, userId).isEmpty()) {
                throw new InvalidGameActionException("You must be seated to act.");
            }
            PlayerAction action = toPlayerAction(userId, request);
            if (!BotService.isBot(actor)) {
                if (walletService.isOperatorWageringBlocked(userId.toString()) && action.type() != ActionType.FOLD) {
                    throw new ApiException(HttpStatus.UNAUTHORIZED, "OPERATOR_SESSION_EXPIRED",
                            "This game session has ended. Return to your operator lobby.");
                }
                if (isWageringAction(action.type()) && walletService.hasPendingOperatorTransfer(userId.toString())) {
                    walletService.recoverPendingOperatorTransfers(userId.toString());
                }
            }
            String requestKey = null;
            if (request.requestId() != null && !request.requestId().isBlank()) {
                requestKey = tableId + ":" + userId + ":" + request.requestId().trim();
                if (processedRequestIds.contains(requestKey)) {
                    TexasHoldemEngine engine = engineFor(table);
                    return TableMapper.toSanitizedState(table, engine, userId, syncTurnTimer(table, engine));
                }
            }
            TexasHoldemEngine engine = engineFor(table);
            if (request.actionVersion() == null || request.actionVersion() != engine.state().getActionVersion()) {
                throw new GameActionException("STALE_ACTION_VERSION",
                        "Table state has changed; refresh and retry.");
            }
            TexasHoldemEngine.Snapshot engineBefore = engine.snapshot();
            List<PokerTablePlayer> playersBefore = table.snapshotPlayers();
            TableStatus statusBefore = table.getStatus();
            PokerTable.PendingHandSettlement pendingBefore = table.getPendingSettlement();
            GameStatus before = engine.state().getStatus();
            int communityBefore = engine.state().getCommunityCards().size();
            try {
                verifyActiveOwnershipFence(table);
                engine.apply(action);
                syncStatusAndStacks(table, engine);
                if (before != GameStatus.NEXT_HAND && engine.state().getStatus() == GameStatus.NEXT_HAND) {
                    preparePendingSettlement(table, engine);
                }
                saveAndCache(table);
            } catch (RuntimeException ex) {
                engines.put(tableId, TexasHoldemEngine.restore(engineBefore));
                table.restoreSnapshot(statusBefore, playersBefore);
                table.setPendingSettlement(pendingBefore);
                throw ex;
            }
            recordIfHandCompleted(table, engine, before);
            if (requestKey != null) {
                rememberRequestId(requestKey);
            }
            TableStateResponse state = TableMapper.toSanitizedState(table, engine, userId, syncTurnTimer(table, engine));
            publish(tableId, eventAfterAction(before, engine, communityBefore));
            return state;
        }
    }

    private void assertCanWager(UUID userId) {
        String playerId = userId.toString();
        if (walletService.isOperatorWageringBlocked(playerId)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "OPERATOR_SESSION_EXPIRED",
                    "This game session has ended. Return to your operator lobby.");
        }
        if (walletService.hasPendingOperatorTransfer(playerId)) {
            walletService.recoverPendingOperatorTransfers(playerId);
        }
    }

    private static boolean isWageringAction(ActionType type) {
        return type == ActionType.BET || type == ActionType.RAISE
                || type == ActionType.CALL || type == ActionType.ALL_IN;
    }

    private void rememberRequestId(String key) {
        if (!processedRequestIds.add(key)) {
            return;
        }
        processedRequestIdOrder.add(key);
        while (processedRequestIds.size() > MAX_PROCESSED_REQUEST_IDS) {
            String oldest = processedRequestIdOrder.poll();
            if (oldest == null) {
                break;
            }
            processedRequestIds.remove(oldest);
        }
    }

    public boolean markConnected(UUID tableId, UUID userId, boolean connected) {
        synchronized (lockFor(tableId)) {
            PokerTable table = findCashTableCached(tableId);
            if (table == null || table.isTournament()) {
                return false;
            }
            TexasHoldemEngine engine = engineFor(table);
            PlayerState live = engine.state().player(userId.toString());
            boolean reconnect = connected && live != null && !live.isConnected();
            engine.setConnected(userId.toString(), connected);
            if (!connected && live != null && !live.isDisconnectGraceUsedThisHand()
                    && !com.poker.bot.BotIdentity.isBotUsername(live.getUsername())) {
                PlayerState current = engine.state().currentPlayer();
                if (current != null && current.getPlayerId().equals(live.getPlayerId())) {
                    TurnTimer timer = turnTimers.get(tableId);
                    if (timer != null && timer.signature().equals(turnSignature(engine.state()))) {
                        live.setDisconnectGraceUsedThisHand(true);
                        turnTimers.put(tableId, new TurnTimer(
                                timer.signature(), timer.handNumber(), timer.deadline().plusMillis(30_000L)));
                    }
                }
            }
            return reconnect;
        }
    }

    public TableStateResponse sitIn(UUID tableId, UUID userId) {
        return sitIn(tableId, userId, null);
    }

    public TableStateResponse sitIn(UUID tableId, UUID userId, String deviceId) {
        synchronized (lockFor(tableId)) {
            assertActiveDevice(tableId, userId, deviceId);
            PokerTable table = requireTable(tableId);
            TexasHoldemEngine engine = engineFor(table);
            engine.sitIn(userId.toString());
            syncStatusAndStacks(table, engine);
            saveAndCache(table);
            publish(tableId, WsEventType.PLAYER_RECONNECTED);
            return TableMapper.toSanitizedState(table, engine, userId, syncTurnTimer(table, engine));
        }
    }

    @Scheduled(fixedDelay = 15_000)
    public void evictTimedOutSitOutPlayers() {
        evictTimedOutSitOutPlayers(Instant.now());
    }

    public void evictTimedOutSitOutPlayers(Instant now) {
        Instant cutoff = now.minusSeconds(300);
        for (UUID tableId : new ArrayList<>(engines.keySet())) {
            List<UUID> toEvict = new ArrayList<>();
            synchronized (lockFor(tableId)) {
                PokerTable table = findCashTableCached(tableId);
                if (table == null || table.isTournament()) {
                    continue;
                }
                TexasHoldemEngine engine = engines.get(tableId);
                if (engine == null) {
                    continue;
                }
                for (PlayerState ps : engine.state().getPlayers()) {
                    if (ps.isSittingOut() && ps.getSitOutSince() != null && !ps.getSitOutSince().isAfter(cutoff)
                            && findSeated(table, UUID.fromString(ps.getPlayerId())).isPresent()) {
                        toEvict.add(UUID.fromString(ps.getPlayerId()));
                    }
                }
            }
            for (UUID userId : toEvict) {
                try {
                    leaveTable(tableId, userId);
                } catch (RuntimeException ex) {
                    log.debug("Sit-out eviction deferred for {} at {}: {}", userId, tableId, ex.getMessage());
                }
            }
        }
    }

    public List<UUID> seatedUserIds(UUID tableId) {
        PokerTable table = findCashTableCached(tableId);
        if (table == null || table.isTournament()) {
            return List.of();
        }
        return table.getPlayers().stream()
                .map(PokerTablePlayer::getUserId)
                .toList();
    }

    /** Live engine for bot decision-making (caller must not mutate except via applyAction). */
    public TexasHoldemEngine engineSnapshot(UUID tableId) {
        synchronized (lockFor(tableId)) {
            return engineFor(requireTable(tableId));
        }
    }

    private void publish(UUID tableId, WsEventType type) {
        PokerTable cached = tableCache.get(tableId);
        if (cached != null && cached.getOwnerToken() != null
                && !cached.getOwnerToken().equals(instanceProperties.getProcessToken())) {
            evictLocalTableState(tableId);
            return;
        }
        events.publishEvent(new TableUpdatedEvent(tableId, type));
    }

    private static PlayerAction toPlayerAction(UUID userId, GameActionRequest request) {
        ActionType type;
        try {
            type = ActionType.valueOf(request.action().trim().toUpperCase(Locale.ROOT).replace('-', '_'));
        } catch (RuntimeException ex) {
            throw new InvalidGameActionException("Unknown action.");
        }
        int amount = request.amount() == null ? 0 : request.amount();
        List<Integer> indices = request.indices() == null ? List.of() : List.copyOf(request.indices());
        return new PlayerAction(userId.toString(), type, amount, indices);
    }

    private static WsEventType eventAfterAction(GameStatus before, TexasHoldemEngine engine, int communityBefore) {
        GameStatus after = engine.state().getStatus();
        int communityAfter = engine.state().getCommunityCards().size();
        if (!engine.state().getShowdown().isEmpty() && before != GameStatus.SHOWDOWN && after != GameStatus.PRE_FLOP) {
            return WsEventType.SHOWDOWN;
        }
        if (after == GameStatus.PLAYER_WON_BY_FOLD || after == GameStatus.PAYOUT || after == GameStatus.NEXT_HAND) {
            return WsEventType.HAND_COMPLETED;
        }
        if (communityAfter > communityBefore) {
            return WsEventType.COMMUNITY_CARDS;
        }
        return WsEventType.PLAYER_ACTION;
    }

    private TexasHoldemEngine engineFor(PokerTable table) {
        return engines.computeIfAbsent(table.getId(), id -> {
            voidInterruptedHandIfCrashed(table);
            TableConfig config = new TableConfig(
                    table.getSmallBlind(),
                    table.getBigBlind(),
                    table.getStartingChips(),
                    table.getMaxPlayers(),
                    tableProperties.getMaxDrawCount()
            );
            TexasHoldemEngine engine = new TexasHoldemEngine(id.toString(), config, Variants.create(table.getVariant()));
            applyConfiguredRake(engine, table.getBigBlind());
            for (PokerTablePlayer player : table.getPlayers()) {
                engine.restoreSeat(
                        player.getUserId().toString(),
                        player.getUsername(),
                        player.getSeat(),
                        Math.max(0, player.getChipStack())
                );
            }
            if (table.getLastDealerSeat() >= 0 || table.getLastBigBlindSeat() >= 0) {
                engine.restoreHandBoundary(0, table.getLastDealerSeat(), table.getLastBigBlindSeat());
            }
            engine.state().setActionVersion(table.getActionVersion());
            if (table.getPendingSettlement() != null) {
                flushPendingSettlement(table, engine);
            } else if (table.getStatus() == TableStatus.WAITING
                    && table.getPlayers().stream().anyMatch(PokerTablePlayer::isLeaveAfterHand)) {
                cashOutPendingAllInLeavers(table, engine);
            }
            return engine;
        });
    }

    private void voidInterruptedHandIfCrashed(PokerTable table) {
        Map<String, Integer> starts = table.getActiveHandStartStacks();
        if ((starts == null || starts.isEmpty()) && table.getStatus() != TableStatus.PLAYING) {
            return;
        }
        if (starts != null && !starts.isEmpty()) {
            for (PokerTablePlayer player : table.getPlayers()) {
                Integer startStack = starts.get(player.getUserId().toString());
                if (startStack != null) {
                    player.setChipStack(Math.max(0, startStack));
                }
            }
            log.warn("Voided interrupted hand on table {} and restored {} player stack(s) after restart",
                    table.getId(), table.getPlayers().size());
        }
        table.setActionVersion(table.getActionVersion() + 1);
        table.setActiveHandStartStacks(null);
        table.setStatus(TableStatus.WAITING);
        tableRepository.save(table);
    }

    private void applyConfiguredRake(TexasHoldemEngine engine) {
        applyConfiguredRake(engine, engine.config().bigBlind());
    }

    private void applyConfiguredRake(TexasHoldemEngine engine, int bigBlind) {
        double rake = walletProperties.getRakeRate();
        if (rake > 0.0 && rake < 1.0) {
            engine.setRakeRate(rake);
        }
        int capBb = walletProperties.getRakeCapBigBlinds();
        if (capBb > 0) {
            engine.setRakeCap(bigBlind * capBb);
        }
    }

    private void syncStatusAndStacks(PokerTable table, TexasHoldemEngine engine) {
        table.setStatus(TableMapper.lobbyStatus(engine.state().getStatus()));
        if (engine.state().getStatus() == GameStatus.NEXT_HAND || engine.state().getStatus() == GameStatus.WAITING) {
            table.setActiveHandStartStacks(null);
        }
        if (engine.state().getStatus() == GameStatus.NEXT_HAND) {
            table.setLastDealerSeat(engine.state().getDealerSeat());
            table.setLastBigBlindSeat(engine.state().getLastBigBlindSeat());
        } else if (engine.state().getPlayers().isEmpty()) {
            table.setLastDealerSeat(-1);
            table.setLastBigBlindSeat(-1);
        }
        for (PokerTablePlayer seated : table.getPlayers()) {
            PlayerState live = engine.state().player(seated.getUserId().toString());
            if (live != null) {
                seated.setChipStack(live.getChipStack());
            }
        }
    }

    private void removeDepartedEnginePlayers(PokerTable table, TexasHoldemEngine engine) {
        Set<String> seatedIds = table.getPlayers().stream()
                .map(player -> player.getUserId().toString())
                .collect(java.util.stream.Collectors.toSet());
        List<String> departedIds = engine.state().getPlayers().stream()
                .map(PlayerState::getPlayerId)
                .filter(playerId -> !seatedIds.contains(playerId))
                .toList();
        departedIds.forEach(engine::abandonSeat);
    }

    private static java.util.Optional<PokerTablePlayer> findSeated(PokerTable table, UUID userId) {
        return table.getPlayers().stream()
                .filter(player -> player.getUserId().equals(userId))
                .findFirst();
    }

    private void verifyActiveOwnershipFence(PokerTable table) {
        if (table == null) {
            return;
        }
        String selfToken = instanceProperties.getProcessToken();
        if (table.getOwnerToken() != null && !table.getOwnerToken().equals(selfToken)) {
            evictLocalTableState(table.getId());
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "TABLE_OWNED_BY_OTHER_INSTANCE",
                    "Table " + table.getId() + " ownership was lost to another process."
            );
        }
        if (mongoTemplate != null && table.getId() != null && ownedEpochs.containsKey(table.getId())) {
            long expectedEpoch = ownedEpochs.get(table.getId());
            Instant renewedLease = Instant.now().plusSeconds(instanceProperties.getOwnerLeaseSeconds());
            Query fenceQuery = Query.query(Criteria.where("_id").is(table.getId())
                    .and("ownerToken").is(selfToken)
                    .and("ownerEpoch").is(expectedEpoch));
            Update renewUpdate = new Update().set("ownerLeaseUntil", renewedLease);
            PokerTable fenced = mongoTemplate.findAndModify(
                    fenceQuery, renewUpdate, FindAndModifyOptions.options().returnNew(true), PokerTable.class);
            if (fenced == null) {
                evictLocalTableState(table.getId());
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "TABLE_OWNED_BY_OTHER_INSTANCE",
                        "Fencing token mismatch for table " + table.getId() + "; stale owner fenced."
                );
            }
            table.setOwnerLeaseUntil(fenced.getOwnerLeaseUntil());
        }
    }

    private PokerTable saveAndCache(PokerTable table) {
        String selfToken = instanceProperties.getProcessToken();
        verifyActiveOwnershipFence(table);
        TexasHoldemEngine live = engines.get(table.getId());
        if (live != null) {
            table.setActionVersion(Math.max(table.getActionVersion(), live.state().getActionVersion()));
        }
        table.setOwnerLeaseUntil(Instant.now().plusSeconds(instanceProperties.getOwnerLeaseSeconds()));
        PokerTable saved = tableRepository.save(table);
        if (saved == null) {
            saved = table;
        }
        if (saved.getOwnerEpoch() > 0 && selfToken.equals(saved.getOwnerToken())) {
            ownedEpochs.put(saved.getId(), saved.getOwnerEpoch());
        }
        if (tableCache.size() > 5_000) {
            tableCache.entrySet().removeIf(e ->
                    e.getValue().getStatus() == TableStatus.WAITING && e.getValue().getPlayers().isEmpty());
        }
        tableCache.put(saved.getId(), saved);
        return saved;
    }

    private void evictLocalTableState(UUID tableId) {
        if (tableId == null) {
            return;
        }
        engines.remove(tableId);
        tableCache.remove(tableId);
        ownedEpochs.remove(tableId);
        turnTimers.remove(tableId);
        clearHandTracking(tableId);
        locks.remove(tableId);
    }

    private PokerTable loadCashTableRaw(UUID tableId) {
        PokerTable cached = tableCache.get(tableId);
        if (cached != null) {
            return cached.isTournament() ? null : cached;
        }
        PokerTable loaded = tableRepository.findById(tableId).orElse(null);
        if (loaded != null && !loaded.isTournament()) {
            if (isTableOwnedBySelf(loaded)) {
                tableCache.put(tableId, loaded);
            }
            return loaded;
        }
        return null;
    }

    private PokerTable findCashTableCached(UUID tableId) {
        PokerTable table = loadCashTableRaw(tableId);
        if (table == null || !isTableOwnedBySelf(table)) {
            return null;
        }
        return table;
    }

    private PokerTable requireTable(UUID tableId) {
        PokerTable table = loadCashTableRaw(tableId);
        if (table == null) {
            throw new GameNotFoundException(tableId);
        }
        instanceProperties.assertSupportsVariant(table.getVariant());
        assertOwnerOrClaim(table);
        return table;
    }

    private void assertOwnerOrClaim(PokerTable table) {
        String selfToken = instanceProperties.getProcessToken();
        String selfId = instanceProperties.getInstanceId();
        Instant now = Instant.now();
        Instant newLease = now.plusSeconds(instanceProperties.getOwnerLeaseSeconds());

        String currentToken = table.getOwnerToken();
        boolean unowned = currentToken == null || currentToken.isBlank();
        boolean sameToken = selfToken.equals(currentToken);
        boolean leaseExpired = table.getOwnerLeaseUntil() != null && now.isAfter(table.getOwnerLeaseUntil());

        if (sameToken && !leaseExpired) {
            ownedEpochs.put(table.getId(), table.getOwnerEpoch());
            return;
        }

        if (unowned || leaseExpired || sameToken) {
            if (mongoTemplate != null) {
                Criteria ownershipCriteria = new Criteria().orOperator(
                        Criteria.where("ownerToken").is(null),
                        Criteria.where("ownerToken").is(""),
                        Criteria.where("ownerToken").is(selfToken),
                        Criteria.where("ownerLeaseUntil").lt(now)
                );
                Query claimQuery = Query.query(new Criteria().andOperator(
                        Criteria.where("_id").is(table.getId()),
                        ownershipCriteria
                ));
                Update claimUpdate = new Update()
                        .set("ownerInstanceId", selfId)
                        .set("ownerToken", selfToken)
                        .set("ownerLeaseUntil", newLease)
                        .inc("ownerEpoch", 1L);
                PokerTable claimed = mongoTemplate.findAndModify(
                        claimQuery, claimUpdate, FindAndModifyOptions.options().returnNew(true), PokerTable.class);
                if (claimed == null) {
                    evictLocalTableState(table.getId());
                    throw new ApiException(
                            HttpStatus.CONFLICT,
                            "TABLE_OWNED_BY_OTHER_INSTANCE",
                            "Table " + table.getId() + " was claimed concurrently by another backend process."
                    );
                }
                table.setOwnerInstanceId(claimed.getOwnerInstanceId());
                table.setOwnerToken(claimed.getOwnerToken());
                table.setOwnerEpoch(claimed.getOwnerEpoch());
                table.setOwnerLeaseUntil(claimed.getOwnerLeaseUntil());
                tableCache.put(table.getId(), claimed);
                ownedEpochs.put(table.getId(), claimed.getOwnerEpoch());
                return;
            }
            table.setOwnerInstanceId(selfId);
            table.setOwnerToken(selfToken);
            table.setOwnerEpoch(table.getOwnerEpoch() + 1L);
            table.setOwnerLeaseUntil(newLease);
            PokerTable saved = tableRepository.save(table);
        if (saved == null) {
            saved = table;
        }
            tableCache.put(saved.getId(), saved);
            ownedEpochs.put(saved.getId(), saved.getOwnerEpoch());
            return;
        }

        evictLocalTableState(table.getId());
        throw new ApiException(
                HttpStatus.CONFLICT,
                "TABLE_OWNED_BY_OTHER_INSTANCE",
                "Table " + table.getId() + " is owned by another active backend process (" + table.getOwnerInstanceId() + ")."
        );
    }

    public boolean isTournamentTable(UUID id) {
        if (tableCache.containsKey(id)) {
            return false;
        }
        return tableRepository.findById(id).filter(PokerTable::isTournament).isPresent();
    }

    private User requireUser(UUID userId) {
        User cached = userCache.get(userId);
        if (cached != null) {
            return cached;
        }
        User loaded = userRepository.findById(userId)
                .orElseThrow(() -> new PlayerNotFoundException(userId));
        if (userCache.size() < 20_000) {
            userCache.put(userId, loaded);
        }
        return loaded;
    }

    private void captureHandStart(PokerTable table, TexasHoldemEngine engine) {
        UUID tableId = table.getId();
        Map<String, Integer> starts = new HashMap<>();
        for (PlayerState player : engine.state().getPlayers()) {
            starts.put(player.getPlayerId(), player.getChipStack());
        }
        Set<String> humans = new LinkedHashSet<>();
        for (PokerTablePlayer seated : table.getPlayers()) {
            if (!BotService.isBot(seated)) {
                humans.add(seated.getUserId().toString());
            }
        }
        handStartStacks.put(tableId, starts);
        handHumanIds.put(tableId, humans);
        departedDuringHand.remove(tableId);
        table.setActiveHandStartStacks(new java.util.LinkedHashMap<>(starts));
    }

    private void preparePendingSettlement(PokerTable table, TexasHoldemEngine engine) {
        if (table.getPendingSettlement() != null) {
            throw new IllegalStateException("Previous hand settlement is still pending for table " + table.getId());
        }
        UUID tableId = table.getId();
        Map<String, Integer> starts = handStartStacks.getOrDefault(tableId, Map.of());
        Set<String> humans = new LinkedHashSet<>(handHumanIds.getOrDefault(tableId, Set.of()));
        for (PokerTablePlayer seated : table.getPlayers()) {
            if (!BotService.isBot(seated)) {
                humans.add(seated.getUserId().toString());
            }
        }
        List<HandHistoryService.DepartedParticipant> departed = departedDuringHand.remove(tableId);
        table.setPendingSettlement(new PokerTable.PendingHandSettlement(
                engine.state().snapshot(),
                starts,
                humans,
                departed
        ));
    }

    private void recordIfHandCompleted(PokerTable table, TexasHoldemEngine engine, GameStatus before) {
        if (before == GameStatus.NEXT_HAND || engine.state().getStatus() != GameStatus.NEXT_HAND) {
            return;
        }
        if (table.getPendingSettlement() == null) {
            preparePendingSettlement(table, engine);
        }
        flushPendingSettlement(table, engine);
    }

    @Scheduled(fixedDelay = 5_000)
    public void retryPendingSettlements() {
        List<PokerTable> pendingTables = tableRepository.findByPendingSettlementIsNotNull();
        if (pendingTables == null || pendingTables.isEmpty()) {
            return;
        }
        for (PokerTable candidate : pendingTables) {
            UUID tableId = candidate.getId();
            synchronized (lockFor(tableId)) {
                PokerTable table = findCashTableCached(tableId);
                if (table == null || table.isTournament() || table.getPendingSettlement() == null) {
                    continue;
                }
                try {
                    verifyActiveOwnershipFence(table);
                    TexasHoldemEngine engine = engineFor(table);
                    flushPendingSettlement(table, engine);
                } catch (RuntimeException ex) {
                    log.debug("Pending settlement retry deferred for table {}: {}", tableId, ex.getMessage());
                }
            }
        }
    }

    private void flushPendingSettlement(PokerTable table, TexasHoldemEngine engine) {
        PokerTable.PendingHandSettlement pending = table.getPendingSettlement();
        if (pending == null || pending.getFinalState() == null) {
            return;
        }
        UUID tableId = table.getId();
        table.setActiveHandStartStacks(null);
        GameState settledState = GameState.fromSnapshot(pending.getFinalState());
        Map<String, Integer> starts = pending.getStartStacks() == null ? Map.of() : pending.getStartStacks();
        Set<String> humans = pending.getHumanIds() == null ? Set.of() : pending.getHumanIds();
        List<HandHistoryService.DepartedParticipant> departed = pending.getDeparted();
        settleHandTreasury(table, settledState, starts, humans, departed);
        if (handHistoryService != null) {
            handHistoryService.recordCompletedHand(table, settledState, starts, departed, humans);
        }
        cashOutPendingAllInLeavers(table, engine);
        table.setPendingSettlement(null);
        if (!(table.isPrivateRoom() && table.getPlayers().isEmpty())) {
            saveAndCache(table);
        }
    }

    private void cashOutPendingAllInLeavers(PokerTable table, TexasHoldemEngine engine) {
        List<PokerTablePlayer> leavers = table.getPlayers().stream()
                .filter(PokerTablePlayer::isLeaveAfterHand)
                .toList();
        if (leavers.isEmpty()) {
            return;
        }
        for (PokerTablePlayer seated : leavers) {
            PlayerState live = engine.state().player(seated.getUserId().toString());
            int cashOut = live != null ? live.getChipStack() : seated.getChipStack();
            engine.leaveSeat(seated.getUserId().toString());
            table.removePlayer(seated);
            String cashOutTranId = "CASHOUT_" + table.getId() + "_" + seated.getId();
            settleSeatWallet(table.getId(), seated.getUserId(), cashOut, BotService.isBot(seated), seated.getEscrowId(), cashOutTranId);
            promoteNextHostIfNeeded(table, seated.getUserId());
        }
        syncStatusAndStacks(table, engine);
        saveAndCache(table);
    }

    private void settleHandTreasury(
            PokerTable table,
            GameState state,
            Map<String, Integer> starts,
            Set<String> humans,
            List<HandHistoryService.DepartedParticipant> departed
    ) {
        if (table.isTournament() || state.getHandNumber() <= 0) {
            return;
        }
        String tableIdStr = table.getId().toString();
        int handNumber = state.getHandNumber();
        String gameKey = tableIdStr + ":" + handNumber;
        Map<String, Object> meta = Map.of(
                "tableId", tableIdStr,
                "handNumber", handNumber,
                "variant", table.getVariant()
        );
        try {
            int rake = state.getRakeAmount();
            if (rake > 0) {
                walletService.credit(
                        WalletService.PLATFORM_TREASURY,
                        BigDecimal.valueOf(rake),
                        WalletService.TX_PLATFORM_RAKE,
                        "RAKE_" + tableIdStr + "_" + handNumber,
                        gameKey,
                        "Platform rake (" + table.getVariant() + ")",
                        meta
                );
            }
            int botNet = 0;
            Set<String> botIds = new LinkedHashSet<>();
            for (PokerTablePlayer seated : table.getPlayers()) {
                if (BotService.isBot(seated)) {
                    botIds.add(seated.getUserId().toString());
                }
            }
            for (String pid : starts.keySet()) {
                if (!humans.contains(pid)) {
                    botIds.add(pid);
                }
            }
            for (String botId : botIds) {
                PlayerState live = state.player(botId);
                if (live != null) {
                    int start = starts.getOrDefault(botId, live.getChipStack());
                    botNet += (live.getChipStack() - start);
                }
            }
            if (departed != null) {
                for (var left : departed) {
                    if (!humans.contains(left.playerId())) {
                        botNet += left.netChips();
                    }
                }
            }
            if (botNet > 0) {
                walletService.credit(
                        WalletService.PLATFORM_TREASURY,
                        BigDecimal.valueOf(botNet),
                        "BOT_HOUSE_WIN",
                        "BOT_HOUSE_" + tableIdStr + "_" + handNumber,
                        gameKey,
                        "Bot net win (" + table.getVariant() + ")",
                        meta
                );
            } else if (botNet < 0) {
                walletService.debit(
                        WalletService.PLATFORM_TREASURY,
                        BigDecimal.valueOf(-botNet),
                        "BOT_HOUSE_LOSS",
                        "BOT_HOUSE_" + tableIdStr + "_" + handNumber,
                        gameKey,
                        "Bot net loss (" + table.getVariant() + ")",
                        meta
                );
            }
        } catch (RuntimeException ex) {
            log.warn("Failed to settle treasury for table {} hand {}: {}", tableIdStr, handNumber, ex.getMessage());
            throw ex;
        }
    }

    private void recordMidHandLeaveSafely(PokerTable table, int handNumber, HandHistoryService.DepartedParticipant departed) {
        if (handHistoryService == null) {
            return;
        }
        try {
            handHistoryService.recordMidHandLeave(table, handNumber, departed, true);
        } catch (RuntimeException ex) {
            log.warn("Failed to persist mid-hand leave history for table {} player {}: {}", table.getId(), departed.playerId(), ex.getMessage());
        }
    }

    private Map<String, Integer> snapshotStartStacks(UUID tableId) {
        Map<String, Integer> existing = handStartStacks.get(tableId);
        return existing == null ? null : new HashMap<>(existing);
    }

    private Set<String> snapshotHumanIds(UUID tableId) {
        Set<String> existing = handHumanIds.get(tableId);
        return existing == null ? null : new LinkedHashSet<>(existing);
    }

    private List<HandHistoryService.DepartedParticipant> snapshotDeparted(UUID tableId) {
        List<HandHistoryService.DepartedParticipant> existing = departedDuringHand.get(tableId);
        return existing == null ? null : new ArrayList<>(existing);
    }

    private void restoreDeparted(UUID tableId, List<HandHistoryService.DepartedParticipant> departedBefore) {
        if (departedBefore == null) {
            departedDuringHand.remove(tableId);
        } else {
            departedDuringHand.put(tableId, departedBefore);
        }
    }

    private void restoreHandTracking(
            UUID tableId,
            Map<String, Integer> startStacksBefore,
            Set<String> humansBefore,
            List<HandHistoryService.DepartedParticipant> departedBefore
    ) {
        if (startStacksBefore == null) {
            handStartStacks.remove(tableId);
        } else {
            handStartStacks.put(tableId, startStacksBefore);
        }
        if (humansBefore == null) {
            handHumanIds.remove(tableId);
        } else {
            handHumanIds.put(tableId, humansBefore);
        }
        restoreDeparted(tableId, departedBefore);
    }

    private void clearHandTracking(UUID tableId) {
        handStartStacks.remove(tableId);
        handHumanIds.remove(tableId);
        departedDuringHand.remove(tableId);
    }

    private Object lockFor(UUID tableId) {
        return locks.computeIfAbsent(tableId, id -> new Object());
    }

    private static int valueOr(Integer value, int fallback) {
        return value != null ? value : fallback;
    }
}
