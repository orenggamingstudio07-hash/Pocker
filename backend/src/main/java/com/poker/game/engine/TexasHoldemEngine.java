package com.poker.game.engine;

import com.poker.game.evaluator.HandEvaluation;
import com.poker.game.model.Card;
import com.poker.game.model.Deck;
import com.poker.game.variants.PokerVariant;
import com.poker.game.variants.TexasHoldemVariant;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;

public class TexasHoldemEngine {
    public record Snapshot(GameState.Snapshot state, List<Card> remainingDeck, List<Card> discardPile, double rakeRate) {
        public Snapshot {
            Objects.requireNonNull(state, "state is required");
            remainingDeck = remainingDeck == null ? null : List.copyOf(remainingDeck);
            discardPile = discardPile == null ? List.of() : List.copyOf(discardPile);
        }
    }
    public Snapshot snapshot() {
        return new Snapshot(state.snapshot(), deck == null ? null : deck.snapshotCards(), discardPile, rakeRate);
    }
    public static TexasHoldemEngine restore(Snapshot s) {
        GameState.Snapshot saved = s.state();
        TexasHoldemEngine engine = new TexasHoldemEngine(saved.gameId(), saved.tableConfig(), com.poker.game.variants.Variants.create(saved.variant()), new SecureRandom());
        engine.state.restoreFrom(saved);
        engine.deck = s.remainingDeck() == null ? null : Deck.ofCards(s.remainingDeck());
        engine.discardPile.clear();
        engine.discardPile.addAll(s.discardPile());
        engine.rakeRate = s.rakeRate();
        return engine;
    }
    public TexasHoldemEngine copy() { return restore(snapshot()); }

    private final TableConfig config;
    private final PokerVariant variant;
    private final Random random;
    private final PotManager potManager;
    private final TurnManager turnManager;
    private final GameState state;
    private final List<Card> discardPile = new ArrayList<>();
    private Deck deck;
    private double rakeRate;
    private int rakeCap;

    public TexasHoldemEngine() {
        this(TableConfig.developmentDefaults());
    }

    public TexasHoldemEngine(TableConfig config) {
        this(java.util.UUID.randomUUID().toString(), config, new TexasHoldemVariant(), new SecureRandom());
    }

    public TexasHoldemEngine(String gameId, TableConfig config) {
        this(gameId, config, new TexasHoldemVariant(), new SecureRandom());
    }

    public TexasHoldemEngine(String gameId, TableConfig config, PokerVariant variant) {
        this(gameId, config, variant, new SecureRandom());
    }

    public TexasHoldemEngine(TableConfig config, Random random) {
        this(java.util.UUID.randomUUID().toString(), config, new TexasHoldemVariant(), random);
    }

    public TexasHoldemEngine(TableConfig config, PokerVariant variant, Random random) {
        this(java.util.UUID.randomUUID().toString(), config, variant, random);
    }

    public TexasHoldemEngine(String gameId, TableConfig config, PokerVariant variant, Random random) {
        this.config = Objects.requireNonNull(config, "config is required");
        this.variant = Objects.requireNonNull(variant, "variant is required");
        this.random = Objects.requireNonNull(random, "random is required");
        this.potManager = new PotManager();
        this.turnManager = new TurnManager(config.maxPlayers());
        this.state = new GameState(gameId, variant.getName(), config);
    }

    public GameState state() {
        return state;
    }

    public TableConfig config() {
        return config;
    }

    public void setRakeRate(double rakeRate) {
        if (Double.isNaN(rakeRate) || rakeRate < 0.0 || rakeRate >= 1.0) {
            throw new IllegalArgumentException("rakeRate must be in [0.0, 1.0)");
        }
        this.rakeRate = rakeRate;
    }

    public void setRakeCap(int rakeCap) {
        if (rakeCap < 0) {
            throw new IllegalArgumentException("rakeCap must be non-negative");
        }
        this.rakeCap = rakeCap;
    }

    public void sitPlayer(String playerId, String username) {
        int seat = firstEmptySeat();
        if (seat < 0) {
            throw GameActionException.seatUnavailable();
        }
        sitPlayer(playerId, username, seat, config.startingChips());
    }

    public void sitPlayer(String playerId, String username, int seat) {
        sitPlayer(playerId, username, seat, config.startingChips());
    }

    public void sitPlayer(String playerId, String username, int seat, int chips) {
        if (chips <= 0) {
            throw GameActionException.invalid("Players must sit with a positive chip stack.");
        }
        restoreSeat(playerId, username, seat, chips);
        if (!variant.requiresStudStreets() && (state.getHandNumber() > 0 || state.getLastBigBlindSeat() >= 0)) {
            PlayerState joined = state.player(playerId);
            if (joined != null) {
                joined.setWaitingForBigBlind(true);
            }
        }
    }

    /** Restores a persisted seat, including a zero-stack seat that will sit out. */
    public void restoreSeat(String playerId, String username, int seat, int chips) {
        requireBetweenHands();
        if (seat < 0 || seat >= config.maxPlayers()) {
            throw GameActionException.seatUnavailable();
        }
        if (state.playerAt(seat) != null) {
            throw GameActionException.seatUnavailable();
        }
        if (state.player(playerId) != null) {
            throw GameActionException.invalid("Player is already seated.");
        }
        if (chips < 0) {
            throw GameActionException.invalid("A restored stack cannot be negative.");
        }
        state.putPlayer(new PlayerState(playerId, username, seat, chips));
        state.addEvent("PLAYER_JOINED", username + " sat in seat " + seat);
    }

    /** Restores the sequence and button before starting a persisted hand. */
    public void restoreHandBoundary(int completedHandNumber, int previousDealerSeat) {
        restoreHandBoundary(completedHandNumber, previousDealerSeat, -1);
    }

    public void restoreHandBoundary(int completedHandNumber, int previousDealerSeat, int previousLastBigBlindSeat) {
        if (state.getStatus() != GameStatus.WAITING || state.getHandNumber() != 0 || completedHandNumber < 0
                || previousDealerSeat < -1 || previousDealerSeat >= config.maxPlayers()
                || previousLastBigBlindSeat < -1 || previousLastBigBlindSeat >= config.maxPlayers()) {
            throw new IllegalArgumentException("Invalid hand boundary.");
        }
        state.setHandNumber(completedHandNumber);
        state.setDealerSeat(previousDealerSeat);
        state.setLastBigBlindSeat(previousLastBigBlindSeat);
    }

    public void setConnected(String playerId, boolean connected) {
        PlayerState player = state.player(playerId);
        if (player == null) {
            return;
        }
        boolean wasConnected = player.isConnected();
        player.setConnected(connected);
        if (connected && !wasConnected) {
            state.addEvent("PLAYER_RECONNECTED", player.getUsername() + " reconnected");
        }
    }

    public void leaveSeat(String playerId) {
        requireBetweenHands();
        PlayerState player = requirePlayer(playerId);
        removeSeat(player);
    }

    public void abandonSeat(String playerId) {
        PlayerState player = requirePlayer(playerId);
        boolean active = state.isHandInProgress()
                || state.isBettingActive()
                || state.isDiscardActive()
                || state.isDrawActive();
        if (!active) {
            removeSeat(player);
            return;
        }

        if (active && player.isAllIn()) {
            player.setConnected(false);
            state.addEvent("PLAYER_LEFT", player.getUsername() + " left while all-in (remains in hand)");
            return;
        }
        boolean wasCurrentTurn = state.getCurrentTurnSeat() == player.getSeat();
        player.fold();
        player.setConnected(false);
        state.incrementActionVersion();
        state.addEvent("PLAYER_LEFT", player.getUsername() + " left the table and folded");

        if (turnManager.playersStillContending(state) <= 1) {
            winByFold();
        } else if (wasCurrentTurn && state.isDiscardActive()) {
            advanceDiscardTurn(player.getSeat());
        } else if (wasCurrentTurn && state.isDrawActive()) {
            advanceDrawTurn(player.getSeat());
        } else if (state.isBettingActive() && turnManager.onlyOneCanActAndMatched(state)) {
            advanceFromCompletedRound();
        } else if (wasCurrentTurn && state.isBettingActive()) {
            afterAction();
        }
    }

    /** Credits chips for a wallet-funded (or house-funded bot) rebuy between hands. */
    public void rebuy(String playerId, int chips, String detail) {
        if (chips <= 0) {
            throw new IllegalArgumentException("Rebuy chips must be positive");
        }
        PlayerState player = requirePlayer(playerId);
        player.credit(chips);
        state.addEvent("PLAYER_REBUY", detail != null ? detail : player.getUsername() + " rebought");
    }

    private void removeSeat(PlayerState player) {
        state.removeSeat(player.getSeat());
        state.addEvent("PLAYER_LEFT", player.getUsername() + " left the table");
        if (state.getPlayers().isEmpty()) {
            state.setDealerSeat(-1);
            state.setSmallBlindSeat(-1);
            state.setBigBlindSeat(-1);
            state.setLastBigBlindSeat(-1);
            state.setStatus(GameStatus.WAITING);
        }
    }

    public void startHand() {
        Deck fresh = Deck.createDeck(random);
        fresh.shuffle();
        startHand(fresh);
    }

    public void startHand(Deck preparedDeck) {
        this.deck = Objects.requireNonNull(preparedDeck, "deck is required");
        // Rebuys are funded by TableService from the player wallet (bots are house-funded).
        List<PlayerState> allWithChips = playersWithChips();
        List<PlayerState> eligible = resolveEligiblePlayers(allWithChips);
        if (eligible.size() < 2) {
            throw GameActionException.invalid("Need at least two players with chips to start a hand.");
        }
        if (state.isHandInProgress() || state.isBettingActive()) {
            throw GameActionException.alreadyStarted();
        }

        state.setStatus(GameStatus.STARTING);
        state.setHandNumber(state.getHandNumber() + 1);
        state.incrementActionVersion();
        state.clearHandResults();
        state.clearCommunityCards();
        discardPile.clear();
        for (PlayerState player : state.getPlayers()) {
            player.resetForNewHand();
        }

        if (variant.requiresStudStreets()) {
            moveDealerButton(eligible);
            startStudHand(eligible);
            return;
        }
        assignDeadButtonAndBlinds(eligible);
        dealHoleCards(eligible);
        postAntes(eligible);
        postBlinds();
        state.addEvent("HAND_STARTED", "Hand " + state.getHandNumber());
        if (variant.requiresDiscardBeforeFlop()) {
            beginDiscardPhase(eligible);
            return;
        }
        beginBettingRound(BettingRound.PRE_FLOP, GameStatus.PRE_FLOP, true);
        int first = turnManager.firstToActPreFlop(state);
        state.setCurrentTurnSeat(first);
        if (turnManager.playersStillContending(state) <= 1) {
            winByFold();
        } else if (first < 0 || turnManager.bettingRoundComplete(state) || shouldRunOutBoard()) {
            advanceFromCompletedRound();
        }
    }

    public void apply(PlayerAction action) {
        Objects.requireNonNull(action, "action is required");
        if (state.isDiscardActive()) {
            applyDiscard(action);
            state.incrementActionVersion();
            return;
        }
        if (state.isDrawActive()) {
            applyDraw(action);
            state.incrementActionVersion();
            return;
        }
        if (!state.isBettingActive()) {
            throw GameActionException.invalid("Betting is not active.");
        }
        PlayerState actor = requirePlayer(action.playerId());
        if (!actor.isInHand()) {
            throw GameActionException.invalid("You are not dealt into the current hand.");
        }
        if (state.getCurrentTurnSeat() != actor.getSeat()) {
            throw GameActionException.notPlayerTurn();
        }
        LegalActions legal = legalActions(action.playerId());
        if (!legal.allows(action.type())) {
            throw GameActionException.invalid("Action " + action.type() + " is not legal.");
        }

        switch (action.type()) {
            case FOLD -> fold(actor);
            case CHECK -> check(actor);
            case CALL -> call(actor);
            case BET -> bet(actor, action.amount());
            case RAISE -> raise(actor, action.amount());
            case ALL_IN -> allIn(actor);
            case DISCARD -> throw GameActionException.invalid("Discard is only allowed during discard or draw.");
        }
        actor.markActed();
        actor.setLastActionBet(state.getCurrentBet());
        actor.resetConsecutiveTimeouts();
        state.incrementActionVersion();
        state.addEvent("PLAYER_ACTION", actor.getUsername() + " " + action.type().name().toLowerCase());
        afterAction();
    }

    public LegalActions legalActions(String playerId) {
        PlayerState player = state.player(playerId);
        if (player == null || !player.isInHand() || state.getCurrentTurnSeat() != player.getSeat()) {
            return LegalActions.none();
        }
        if (state.isDiscardActive()) {
            if (player.isFolded() || player.getHoleCards().size() != variant.getInitialHoleCards()) {
                return LegalActions.none();
            }
            return new LegalActions(EnumSet.of(ActionType.DISCARD), 0, 0, player.getHoleCards().size() - 1);
        }
        if (state.isDrawActive()) {
            if (!needsDraw(player)) {
                return LegalActions.none();
            }
            return new LegalActions(EnumSet.of(ActionType.DISCARD), 0, 0, config.maxDrawCount());
        }
        if (!state.isBettingActive()) {
            return LegalActions.none();
        }
        if (variant.requiresStudStreets()) {
            return studLegalActions(player);
        }
        int callAmount = Math.max(0, state.getCurrentBet() - player.getBetThisRound());
        int maxTo = player.getBetThisRound() + player.getChipStack();
        Set<ActionType> actions = EnumSet.noneOf(ActionType.class);
        actions.add(ActionType.FOLD);

        boolean facingBet = callAmount > 0;
        boolean betExists = state.getCurrentBet() > 0;
        int allInTo = player.getBetThisRound() + player.getChipStack();
        long minRaiseTo = (long) state.getCurrentBet() + state.getMinimumRaise();
        if (!facingBet) {
            actions.add(ActionType.CHECK);
            if (player.getChipStack() > 0) {
                if (!betExists) {
                    actions.add(ActionType.ALL_IN);
                    if (allInTo >= config.bigBlind()) {
                        actions.add(ActionType.BET);
                    }
                } else {
                    boolean allInIsRaise = allInTo > state.getCurrentBet();
                    if (player.isRaiseAllowed() || !allInIsRaise) {
                        actions.add(ActionType.ALL_IN);
                    }
                    if (player.isRaiseAllowed() && maxTo >= minRaiseTo) {
                        actions.add(ActionType.RAISE);
                    }
                }
            }
        } else {
            actions.add(ActionType.CALL);
            boolean allInIsRaise = allInTo > state.getCurrentBet();
            if (player.getChipStack() > 0 && (player.isRaiseAllowed() || !allInIsRaise)) {
                actions.add(ActionType.ALL_IN);
            }
            if (player.isRaiseAllowed() && player.getChipStack() > callAmount && maxTo >= minRaiseTo) {
                actions.add(ActionType.RAISE);
            }
        }

        int minTo = betExists
                ? (int) Math.min(Integer.MAX_VALUE, minRaiseTo)
                : config.bigBlind();
        return new LegalActions(actions, callAmount, minTo, maxTo);
    }

    private void fold(PlayerState player) {
        player.fold();
    }

    private void beginDiscardPhase(List<PlayerState> eligible) {
        state.setBettingRound(BettingRound.DISCARD);
        state.setStatus(GameStatus.DISCARD);
        state.addEvent("DISCARD_PHASE", "Discard one hole card before the flop");
        int first = turnManager.nextSeat(state, state.getDealerSeat(), eligible::contains);
        state.setCurrentTurnSeat(first);
        if (first < 0 || !needsDiscard(state.playerAt(first))) {
            advanceDiscardTurn(first);
        }
    }

    private void applyDiscard(PlayerAction action) {
        if (action.type() != ActionType.DISCARD) {
            throw GameActionException.invalid("Only discard is allowed before the flop.");
        }
        PlayerState actor = requirePlayer(action.playerId());
        if (!actor.isInHand()) {
            throw GameActionException.invalid("You are not dealt into the current hand.");
        }
        if (state.getCurrentTurnSeat() != actor.getSeat()) {
            throw GameActionException.notPlayerTurn();
        }
        if (!needsDiscard(actor)) {
            throw GameActionException.invalid("You have already discarded.");
        }
        actor.discardHoleCard(action.amount());
        state.addEvent("PLAYER_DISCARD", actor.getUsername() + " discarded a hole card");
        advanceDiscardTurn(actor.getSeat());
    }

    private void advanceDiscardTurn(int fromSeat) {
        if (playersNeedingDiscard().isEmpty()) {
            beginPreFlopAfterDiscard();
            return;
        }
        int next = nextDiscardSeat(fromSeat);
        if (next < 0) {
            beginPreFlopAfterDiscard();
            return;
        }
        state.setCurrentTurnSeat(next);
    }

    private void beginPreFlopAfterDiscard() {
        beginBettingRound(BettingRound.PRE_FLOP, GameStatus.PRE_FLOP, true);
        int first = turnManager.firstToActPreFlop(state);
        state.setCurrentTurnSeat(first);
        if (turnManager.playersStillContending(state) <= 1) {
            winByFold();
        } else if (first < 0 || turnManager.bettingRoundComplete(state) || shouldRunOutBoard()) {
            advanceFromCompletedRound();
        }
    }

    private void beginDrawPhase() {
        state.setBettingRound(BettingRound.DRAW);
        state.setStatus(GameStatus.DRAW);
        state.setCurrentBet(0);
        state.setLastRaiseAmount(config.bigBlind());
        state.setMinimumRaise(config.bigBlind());
        state.addEvent("DRAW_PHASE", "Discard up to " + config.maxDrawCount() + " cards and draw replacements");
        List<PlayerState> needing = playersNeedingDraw();
        int first = turnManager.nextSeat(state, state.getDealerSeat(), needing::contains);
        state.setCurrentTurnSeat(first);
        if (first < 0 || needing.isEmpty()) {
            beginSecondBettingAfterDraw();
        }
    }

    private void applyDraw(PlayerAction action) {
        if (action.type() != ActionType.DISCARD) {
            throw GameActionException.invalid("Only discard/draw is allowed during the draw phase.");
        }
        PlayerState actor = requirePlayer(action.playerId());
        if (!actor.isInHand()) {
            throw GameActionException.invalid("You are not dealt into the current hand.");
        }
        if (state.getCurrentTurnSeat() != actor.getSeat()) {
            throw GameActionException.notPlayerTurn();
        }
        if (!needsDraw(actor)) {
            throw GameActionException.invalid("You have already drawn.");
        }
        List<Integer> indices = normalizeDrawIndices(action.indices(), actor.getHoleCards().size());
        if (indices.size() > config.maxDrawCount()) {
            throw GameActionException.invalid("You may discard at most " + config.maxDrawCount() + " cards.");
        }
        int availableReplacements = deck.remainingCards() + discardPile.size();
        if (availableReplacements < indices.size()) {
            throw GameActionException.invalid(
                    "Not enough replacement cards in deck and discard pile (" + availableReplacements
                            + " available, " + indices.size() + " requested)."
            );
        }
        List<Card> removed = new ArrayList<>();
        List<Integer> descending = indices.stream().sorted((a, b) -> Integer.compare(b, a)).toList();
        for (int index : descending) {
            removed.add(actor.discardHoleCard(index));
        }
        for (int i = 0; i < removed.size(); i++) {
            if (deck.remainingCards() == 0 && !discardPile.isEmpty()) {
                Collections.shuffle(discardPile, random);
                deck.addCards(discardPile);
                discardPile.clear();
                state.addEvent("DECK_RESHUFFLED", "Discarded cards reshuffled into draw deck");
            }
            actor.addHoleCard(deck.draw());
        }
        if (!removed.isEmpty()) {
            discardPile.addAll(removed);
        }
        actor.markDrawCompleted();
        if (removed.isEmpty()) {
            state.addEvent("PLAYER_DRAW", actor.getUsername() + " stands pat");
        } else {
            state.addEvent("PLAYER_DRAW", actor.getUsername() + " discarded " + removed.size()
                    + " and drew " + removed.size());
        }
        advanceDrawTurn(actor.getSeat());
    }

    private List<Integer> normalizeDrawIndices(List<Integer> raw, int holeCount) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<Integer> unique = new ArrayList<>();
        for (Integer index : raw) {
            if (index == null || index < 0 || index >= holeCount) {
                throw GameActionException.invalid("Choose hole cards within your hand to discard.");
            }
            if (unique.contains(index)) {
                throw GameActionException.invalid("Each card can only be discarded once.");
            }
            unique.add(index);
        }
        return unique;
    }

    private void advanceDrawTurn(int fromSeat) {
        if (playersNeedingDraw().isEmpty()) {
            beginSecondBettingAfterDraw();
            return;
        }
        int next = nextDrawSeat(fromSeat);
        if (next < 0) {
            beginSecondBettingAfterDraw();
            return;
        }
        state.setCurrentTurnSeat(next);
    }

    private void beginSecondBettingAfterDraw() {
        if (turnManager.playersStillContending(state) <= 1) {
            winByFold();
            return;
        }
        beginBettingRound(BettingRound.SECOND_BET, GameStatus.SECOND_BET, false);
        continueOrSkipBetting();
    }

    private boolean needsDraw(PlayerState player) {
        return player != null
                && !player.isFolded()
                && player.isInHand()
                && !player.hasCompletedDraw();
    }

    private List<PlayerState> playersNeedingDraw() {
        return state.getPlayers().stream().filter(this::needsDraw).toList();
    }

    private int nextDrawSeat(int fromSeat) {
        List<PlayerState> needing = playersNeedingDraw();
        if (needing.isEmpty()) {
            return -1;
        }
        return turnManager.nextSeat(state, fromSeat, needing::contains);
    }

    private boolean needsDiscard(PlayerState player) {
        return player != null
                && !player.isFolded()
                && player.getHoleCards().size() == variant.getInitialHoleCards();
    }

    private List<PlayerState> playersNeedingDiscard() {
        return state.getPlayers().stream().filter(this::needsDiscard).toList();
    }

    private int nextDiscardSeat(int fromSeat) {
        List<PlayerState> needing = playersNeedingDiscard();
        if (needing.isEmpty()) {
            return -1;
        }
        return turnManager.nextSeat(state, fromSeat, needing::contains);
    }

    private void check(PlayerState player) {
        if (player.getBetThisRound() != state.getCurrentBet()) {
            throw GameActionException.invalid("You cannot check when facing a bet.");
        }
    }

    private void call(PlayerState player) {
        int needed = state.getCurrentBet() - player.getBetThisRound();
        if (needed <= 0) {
            throw GameActionException.invalid("Nothing to call.");
        }
        potManager.collectBet(player, Math.min(needed, player.getChipStack()));
    }

    private void bet(PlayerState player, int toAmount) {
        if (state.getCurrentBet() != 0) {
            throw GameActionException.invalid("You cannot bet when a bet already exists.");
        }
        putRaise(player, toAmount, true);
    }

    private void raise(PlayerState player, int toAmount) {
        if (state.getCurrentBet() <= 0) {
            throw GameActionException.invalid("There is no bet to raise.");
        }
        putRaise(player, toAmount, false);
    }

    private void allIn(PlayerState player) {
        int toAmount = player.getBetThisRound() + player.getChipStack();
        if (toAmount <= state.getCurrentBet()) {
            potManager.collectBet(player, player.getChipStack());
            return;
        }
        putRaise(player, toAmount, state.getCurrentBet() == 0);
    }

    private void putRaise(PlayerState player, int toAmount, boolean openingBet) {
        if (variant.requiresStudStreets()) {
            putStudRaise(player, toAmount, openingBet);
            return;
        }
        int needed = toAmount - player.getBetThisRound();
        if (needed <= 0) {
            throw GameActionException.invalidRaise("Amount must increase the bet.");
        }
        if (needed > player.getChipStack()) {
            throw GameActionException.insufficientChips();
        }
        int raiseBy = toAmount - state.getCurrentBet();
        boolean shortAllIn = needed == player.getChipStack();
        long minimumTo = openingBet ? config.bigBlind() : (long) state.getCurrentBet() + state.getMinimumRaise();
        boolean fullRaise = openingBet
                ? toAmount >= config.bigBlind()
                : raiseBy >= state.getMinimumRaise();
        if (!shortAllIn && toAmount < minimumTo) {
            throw GameActionException.invalidRaise(
                    openingBet ? "Bet is below the minimum." : "Raise is below the minimum."
            );
        }
        potManager.collectBet(player, needed);
        int previousBet = state.getCurrentBet();
        state.setCurrentBet(toAmount);
        if (fullRaise) {
            int increment = openingBet ? toAmount : raiseBy;
            state.setLastRaiseAmount(increment);
            state.setMinimumRaise(Math.max(increment, config.bigBlind()));
            reopenAction(player);
        } else {
            reopenForUnmatchedOnly(player, previousBet);
        }
    }

    private void reopenAction(PlayerState actor) {
        for (PlayerState other : state.getPlayers()) {
            if (other == actor || !other.isInHand() || other.isAllIn()) {
                continue;
            }
            other.clearActed();
            other.setRaiseAllowed(true);
        }
    }

    private void reopenForUnmatchedOnly(PlayerState actor, int previousBet) {
        for (PlayerState other : state.getPlayers()) {
            if (other == actor || !other.isInHand() || other.isAllIn()) {
                continue;
            }
            if (other.getBetThisRound() < state.getCurrentBet()) {
                boolean wasAlreadyClosed = !other.isRaiseAllowed()
                        || (other.hasActedThisRound() && other.getBetThisRound() == previousBet);
                if (wasAlreadyClosed) {
                    int cumulativeIncrease = state.getCurrentBet() - other.getLastActionBet();
                    other.setRaiseAllowed(cumulativeIncrease >= state.getMinimumRaise());
                } else {
                    other.setRaiseAllowed(true);
                }
                other.clearActed();
            }
        }
    }

    private void afterAction() {
        if (turnManager.playersStillContending(state) <= 1) {
            winByFold();
            return;
        }
        if (!turnManager.bettingRoundComplete(state)) {
            int next = turnManager.nextInHandCanActSeat(state, state.getCurrentTurnSeat());
            if (next >= 0) {
                state.setCurrentTurnSeat(next);
                return;
            }
        }
        advanceFromCompletedRound();
    }

    private void advanceFromCompletedRound() {
        if (variant.requiresDrawPhase()) {
            switch (state.getBettingRound()) {
                case PRE_FLOP -> beginDrawPhase();
                case SECOND_BET -> showdown();
                default -> showdown();
            }
            return;
        }
        if (variant.requiresStudStreets()) {
            if (shouldRunOutBoard()) {
                runOutRemainingStudCards();
                showdown();
                return;
            }
            switch (state.getBettingRound()) {
                case THIRD_STREET -> dealStudCardAndBet(BettingRound.FOURTH_STREET, GameStatus.FOURTH_STREET);
                case FOURTH_STREET -> dealStudCardAndBet(BettingRound.FIFTH_STREET, GameStatus.FIFTH_STREET);
                case FIFTH_STREET -> dealStudCardAndBet(BettingRound.SIXTH_STREET, GameStatus.SIXTH_STREET);
                case SIXTH_STREET -> dealStudCardAndBet(BettingRound.SEVENTH_STREET, GameStatus.SEVENTH_STREET);
                case SEVENTH_STREET -> showdown();
                default -> showdown();
            }
            return;
        }
        if (shouldRunOutBoard()) {
            runOutRemainingBoard();
            showdown();
            return;
        }
        switch (state.getBettingRound()) {
            case PRE_FLOP -> dealFlopAndBet();
            case FLOP -> dealTurnAndBet();
            case TURN -> dealRiverAndBet();
            case RIVER -> showdown();
            default -> showdown();
        }
    }

    private void dealStudCardAndBet(BettingRound round, GameStatus status) {
        dealOneStudCardToContenders(round);
        state.addEvent("STUD_DEAL", "Dealt to " + cardsDealtLabel() + " cards");
        beginBettingRound(round, status, false);
        state.setStudStreetBetsCount(0);
        int streetBet = StudRazzRules.streetBet(config, round);
        state.setLastRaiseAmount(streetBet);
        state.setMinimumRaise(streetBet);
        if (shouldRunOutBoard() || turnManager.bettingRoundComplete(state)) {
            advanceFromCompletedRound();
            return;
        }
        int first = StudRazzRules.firstToActAfterThirdStreet(state, turnManager);
        state.setCurrentTurnSeat(first);
        if (first < 0) {
            advanceFromCompletedRound();
        }
    }

    private void runOutRemainingStudCards() {
        BettingRound[] order = {
                BettingRound.FOURTH_STREET, BettingRound.FIFTH_STREET, BettingRound.SIXTH_STREET, BettingRound.SEVENTH_STREET
        };
        int target = variant.studTotalCards();
        for (BettingRound round : order) {
            List<PlayerState> needing = state.getPlayers().stream()
                    .filter(player -> !player.isFolded() && player.isInHand() && player.getHoleCards().size() < target)
                    .toList();
            if (needing.isEmpty() || !state.getCommunityCards().isEmpty()) {
                break;
            }
            if (round.ordinal() > state.getBettingRound().ordinal()) {
                dealOneStudCardToContenders(round);
                state.setBettingRound(round);
                state.addEvent("STUD_DEAL", "Run out to " + cardsDealtLabel() + " cards");
            }
        }
        state.setCurrentTurnSeat(-1);
    }

    private void dealOneStudCardToContenders(BettingRound round) {
        List<PlayerState> contenders = state.getPlayers().stream()
                .filter(player -> !player.isFolded() && player.isInHand())
                .sorted((a, b) -> Integer.compare(a.getSeat(), b.getSeat()))
                .toList();
        if (contenders.isEmpty()) {
            return;
        }
        int streetsLeft = switch (round) {
            case FOURTH_STREET -> 4;
            case FIFTH_STREET -> 3;
            case SIXTH_STREET -> 2;
            case SEVENTH_STREET -> 1;
            default -> 1;
        };
        if (deck.remainingCards() >= contenders.size() * streetsLeft + streetsLeft) {
            deck.draw(); // Burn 1 card before each street when deck has burn capacity
        }
        boolean exposed = round != BettingRound.SEVENTH_STREET;
        if (round == BettingRound.SEVENTH_STREET && deck.remainingCards() < contenders.size()) {
            state.addCommunityCards(List.of(deck.draw()));
            state.addEvent("STUD_SHARED_7TH", "Shared 7th street community card dealt");
            return;
        }
        int firstSeat = turnManager.nextSeat(state, state.getDealerSeat(), contenders::contains);
        int seat = firstSeat;
        for (int i = 0; i < contenders.size(); i++) {
            PlayerState player = state.playerAt(seat);
            if (player.getHoleCards().size() < variant.studTotalCards()) {
                player.addHoleCard(deck.draw(), exposed);
            }
            if (i < contenders.size() - 1) {
                seat = turnManager.nextSeat(state, seat, contenders::contains);
            }
        }
    }

    private void startStudHand(List<PlayerState> eligible) {
        state.setSmallBlindSeat(-1);
        state.setBigBlindSeat(-1);
        int ante = StudRazzRules.anteAmount(config);
        for (PlayerState player : eligible) {
            player.collectAnte(Math.min(ante, player.getChipStack()));
        }
        state.addEvent("ANTES_POSTED", "Ante " + ante);

        int firstSeat = turnManager.nextSeat(state, state.getDealerSeat(), eligible::contains);
        for (int cardIdx = 0; cardIdx < 3; cardIdx++) {
            boolean exposed = cardIdx == 2;
            int seat = firstSeat;
            for (int i = 0; i < eligible.size(); i++) {
                state.playerAt(seat).addHoleCard(deck.draw(), exposed);
                if (i < eligible.size() - 1) {
                    seat = turnManager.nextSeat(state, seat, eligible::contains);
                }
            }
        }
        state.addEvent("CARDS_DEALT", "3rd Street dealt (2 down, 1 up)");

        PlayerState bringInPlayer = StudRazzRules.findBringInPlayer(eligible);
        int bringIn = StudRazzRules.bringInAmount(config);
        int posted = Math.min(bringIn, bringInPlayer.getChipStack());
        potManager.collectBet(bringInPlayer, posted);
        int smallBet = StudRazzRules.smallBet(config);
        state.setCurrentBet(posted);
        state.setLastRaiseAmount(smallBet);
        state.setMinimumRaise(smallBet);
        state.setStudStreetBetsCount(0);
        state.addEvent("HAND_STARTED", "Hand " + state.getHandNumber());
        state.addEvent("BRING_IN", bringInPlayer.getUsername() + " posted bring-in " + posted);

        beginBettingRound(BettingRound.THIRD_STREET, GameStatus.THIRD_STREET, true);
        int first = turnManager.nextSeat(state, bringInPlayer.getSeat(), PlayerState::canActInHand);
        state.setCurrentTurnSeat(first);
        if (turnManager.playersStillContending(state) <= 1) {
            winByFold();
        } else if (first < 0 || turnManager.bettingRoundComplete(state) || shouldRunOutBoard()) {
            advanceFromCompletedRound();
        }
    }

    private LegalActions studLegalActions(PlayerState player) {
        int streetBet = StudRazzRules.streetBet(config, state.getBettingRound());
        int callAmount = Math.max(0, state.getCurrentBet() - player.getBetThisRound());
        int allInTo = player.getBetThisRound() + player.getChipStack();
        Set<ActionType> actions = EnumSet.noneOf(ActionType.class);
        actions.add(ActionType.FOLD);
        boolean canCap = state.getStudStreetBetsCount() < StudRazzRules.MAX_BETS_PER_STREET;

        boolean betExists = state.getCurrentBet() > 0;
        boolean isBringInOpen = state.getBettingRound() == BettingRound.THIRD_STREET && state.getCurrentBet() < streetBet;
        int targetRaiseTo = isBringInOpen ? streetBet : state.getCurrentBet() + streetBet;
        boolean allInIsRaise = allInTo > state.getCurrentBet();

        if (callAmount == 0) {
            actions.add(ActionType.CHECK);
            if (player.getChipStack() > 0) {
                if (!betExists) {
                    actions.add(ActionType.ALL_IN);
                    if (canCap && allInTo >= streetBet) {
                        actions.add(ActionType.BET);
                    }
                    int betTo = Math.min(allInTo, streetBet);
                    return new LegalActions(actions, 0, betTo, betTo);
                }
                if ((player.isRaiseAllowed() || !allInIsRaise) && (canCap || !allInIsRaise)) {
                    actions.add(ActionType.ALL_IN);
                }
                if (canCap && player.isRaiseAllowed() && allInTo >= targetRaiseTo) {
                    actions.add(ActionType.RAISE);
                }
                int minTo = Math.min(allInTo, targetRaiseTo);
                int maxTo = actions.contains(ActionType.RAISE) ? targetRaiseTo : allInTo;
                return new LegalActions(actions, 0, minTo, maxTo);
            }
            return new LegalActions(actions, 0, 0, 0);
        }

        actions.add(ActionType.CALL);
        if (player.getChipStack() > 0 && (player.isRaiseAllowed() || !allInIsRaise) && (canCap || !allInIsRaise)) {
            actions.add(ActionType.ALL_IN);
        }
        if (canCap && player.isRaiseAllowed() && player.getChipStack() > callAmount && allInTo >= targetRaiseTo) {
            actions.add(ActionType.RAISE);
        }
        int minTo = Math.min(allInTo, targetRaiseTo);
        int maxTo = actions.contains(ActionType.RAISE) ? targetRaiseTo : allInTo;
        return new LegalActions(actions, callAmount, minTo, maxTo);
    }

    private void putStudRaise(PlayerState player, int toAmount, boolean openingBet) {
        int needed = toAmount - player.getBetThisRound();
        if (needed <= 0) {
            throw GameActionException.invalidRaise("Amount must increase the bet.");
        }
        if (needed > player.getChipStack()) {
            throw GameActionException.insufficientChips();
        }
        int streetBet = StudRazzRules.streetBet(config, state.getBettingRound());
        boolean isBringInCompletion = !openingBet
                && state.getBettingRound() == BettingRound.THIRD_STREET
                && state.getCurrentBet() < streetBet;
        int expectedTo = (openingBet || isBringInCompletion) ? streetBet : state.getCurrentBet() + streetBet;
        boolean shortAllIn = needed == player.getChipStack();

        if (!shortAllIn) {
            if (state.getStudStreetBetsCount() >= StudRazzRules.MAX_BETS_PER_STREET) {
                throw GameActionException.invalidRaise("Street raise cap reached.");
            }
            if (toAmount != expectedTo) {
                throw GameActionException.invalidRaise("Fixed-limit bet/raise must be to " + expectedTo + ".");
            }
        } else if (toAmount > expectedTo && state.getStudStreetBetsCount() >= StudRazzRules.MAX_BETS_PER_STREET) {
            throw GameActionException.invalidRaise("Street raise cap reached.");
        }

        potManager.collectBet(player, needed);
        int previousBet = state.getCurrentBet();
        state.setCurrentBet(toAmount);
        int raiseBy = toAmount - previousBet;
        boolean halfBetOrMoreAllIn = shortAllIn && raiseBy > 0 && raiseBy * 2 >= streetBet;
        if (toAmount >= expectedTo || halfBetOrMoreAllIn) {
            if (toAmount >= expectedTo || state.getStudStreetBetsCount() < StudRazzRules.MAX_BETS_PER_STREET) {
                state.setStudStreetBetsCount(state.getStudStreetBetsCount() + 1);
            }
            state.setLastRaiseAmount(streetBet);
            state.setMinimumRaise(streetBet);
            reopenAction(player);
        } else {
            reopenForUnmatchedOnly(player, previousBet);
        }
    }

    private String cardsDealtLabel() {
        return state.getPlayers().stream()
                .filter(player -> !player.isFolded() && player.isInHand())
                .map(player -> String.valueOf(player.getHoleCards().size()))
                .findFirst()
                .orElse("0");
    }

    private boolean shouldRunOutBoard() {
        if (turnManager.playersStillContending(state) < 2) {
            return false;
        }
        List<PlayerState> canAct = state.getPlayers().stream().filter(PlayerState::canActInHand).toList();
        if (canAct.size() >= 2) {
            return false;
        }
        if (canAct.isEmpty()) {
            return true;
        }
        PlayerState last = canAct.getFirst();
        return last.getBetThisRound() >= state.getCurrentBet();
    }

    private void dealFlopAndBet() {
        burn();
        state.addCommunityCards(deck.drawMultiple(variant.flopCount()));
        state.addEvent("FLOP", cards(state.getCommunityCards()));
        beginBettingRound(BettingRound.FLOP, GameStatus.FLOP, false);
        continueOrSkipBetting();
    }

    private void dealTurnAndBet() {
        burn();
        state.addCommunityCards(deck.drawMultiple(variant.turnCount()));
        state.addEvent("TURN", cards(state.getCommunityCards()));
        beginBettingRound(BettingRound.TURN, GameStatus.TURN, false);
        continueOrSkipBetting();
    }

    private void dealRiverAndBet() {
        burn();
        state.addCommunityCards(deck.drawMultiple(variant.riverCount()));
        state.addEvent("RIVER", cards(state.getCommunityCards()));
        beginBettingRound(BettingRound.RIVER, GameStatus.RIVER, false);
        continueOrSkipBetting();
    }

    private void continueOrSkipBetting() {
        if (shouldRunOutBoard() || turnManager.bettingRoundComplete(state)) {
            advanceFromCompletedRound();
            return;
        }
        int first = turnManager.firstToActPostFlop(state);
        state.setCurrentTurnSeat(first);
        if (first < 0) {
            advanceFromCompletedRound();
        }
    }

    private void runOutRemainingBoard() {
        while (state.getCommunityCards().size() < 5) {
            int remaining = 5 - state.getCommunityCards().size();
            if (remaining > 2) {
                burn();
                state.addCommunityCards(deck.drawMultiple(variant.flopCount()));
                state.addEvent("FLOP", cards(state.getCommunityCards()));
                state.setBettingRound(BettingRound.FLOP);
                state.setStatus(GameStatus.FLOP);
            } else if (remaining == 2) {
                burn();
                state.addCommunityCards(deck.drawMultiple(variant.turnCount()));
                state.addEvent("TURN", cards(state.getCommunityCards()));
                state.setBettingRound(BettingRound.TURN);
                state.setStatus(GameStatus.TURN);
            } else {
                burn();
                state.addCommunityCards(deck.drawMultiple(variant.riverCount()));
                state.addEvent("RIVER", cards(state.getCommunityCards()));
                state.setBettingRound(BettingRound.RIVER);
                state.setStatus(GameStatus.RIVER);
            }
        }
        state.setCurrentTurnSeat(-1);
    }

    private void winByFold() {
        PlayerState winner = state.getPlayers().stream()
                .filter(player -> !player.isFolded() && player.isInHand())
                .findFirst()
                .orElseThrow(() -> GameActionException.invalid("No remaining player."));
        state.setStatus(GameStatus.PLAYER_WON_BY_FOLD);
        state.setFoldWinnerId(winner.getPlayerId());
        state.setCurrentTurnSeat(-1);
        state.addEvent("PLAYER_WON_BY_FOLD", winner.getUsername() + " wins uncontested");
        boolean endedInFirstBettingRound = state.getBettingRound() == BettingRound.PRE_FLOP
                || state.getBettingRound() == BettingRound.THIRD_STREET
                || state.getBettingRound() == BettingRound.DISCARD;
        PotManager.PotBreakdown breakdown = potManager.analyzePots(state.getPlayers());
        List<Payout> contestedPayouts = breakdown.contestedTotal() > 0
                ? List.of(new Payout(winner.getPlayerId(), breakdown.contestedTotal()))
                : List.of();
        applyPayouts(contestedPayouts, breakdown.uncalledRefund(), !endedInFirstBettingRound);
    }

    private void showdown() {
        state.setStatus(GameStatus.SHOWDOWN);
        state.setCurrentTurnSeat(-1);
        Map<String, HandEvaluation> evaluations = new LinkedHashMap<>();
        List<ShowdownResult> results = new ArrayList<>();
        for (PlayerState player : state.getPlayers()) {
            if (player.isFolded() || !player.isInHand()) {
                continue;
            }
            HandEvaluation evaluation = variant.evaluateHand(player.getHoleCards(), state.getCommunityCards());
            evaluations.put(player.getPlayerId(), evaluation);
            results.add(new ShowdownResult(player.getPlayerId(), player.getHoleCards(), evaluation));
        }
        state.setShowdown(results);
        PotManager.PotBreakdown breakdown = potManager.analyzePots(state.getPlayers());
        state.setSidePots(breakdown.contestedPots());
        List<Payout> payouts = potManager.distributePot(
                breakdown.contestedPots(),
                evaluations,
                turnManager.clockwiseIdsFromLeftOfDealer(state)
        );
        state.addEvent("SHOWDOWN", "Hands revealed");
        applyPayouts(payouts, breakdown.uncalledRefund(), true);
    }

    private void applyPayouts(List<Payout> rawContestedPayouts, Payout uncalledRefund, boolean rakeEligible) {
        state.setStatus(GameStatus.PAYOUT);
        Map<String, Integer> combinedPayouts = new LinkedHashMap<>();
        if (uncalledRefund != null && uncalledRefund.amount() > 0) {
            PlayerState uncalledPlayer = requirePlayer(uncalledRefund.playerId());
            uncalledPlayer.credit(uncalledRefund.amount());
            combinedPayouts.merge(uncalledRefund.playerId(), uncalledRefund.amount(), Integer::sum);
            state.addEvent("UNCALLED_BET_REFUND", uncalledPlayer.getUsername() + " refunded uncalled " + uncalledRefund.amount());
        }
        List<Payout> payouts = deductRake(rawContestedPayouts, rakeEligible);
        for (Payout payout : payouts) {
            PlayerState player = requirePlayer(payout.playerId());
            player.credit(payout.amount());
            combinedPayouts.merge(payout.playerId(), payout.amount(), Integer::sum);
            state.addEvent("PAYOUT", player.getUsername() + " collected " + payout.amount());
        }
        for (PlayerState player : state.getPlayers()) {
            player.clearContributions();
        }
        List<Payout> recordedPayouts = combinedPayouts.entrySet().stream()
                .map(entry -> new Payout(entry.getKey(), entry.getValue()))
                .toList();
        state.setPayouts(recordedPayouts);
        state.setCurrentTurnSeat(-1);
        state.setBettingRound(BettingRound.NONE);
        state.setStatus(GameStatus.NEXT_HAND);
    }

    private List<Payout> deductRake(List<Payout> rawPayouts, boolean rakeEligible) {
        if (!rakeEligible || rakeRate <= 0.0 || rawPayouts.isEmpty()) {
            state.setRakeAmount(0);
            return rawPayouts;
        }
        int totalPot = rawPayouts.stream().mapToInt(Payout::amount).sum();
        int totalRake = (int) Math.floor(totalPot * rakeRate);
        if (rakeCap > 0) {
            totalRake = Math.min(totalRake, rakeCap);
        }
        if (totalRake <= 0 || totalRake >= totalPot) {
            state.setRakeAmount(0);
            return rawPayouts;
        }
        int[] adjusted = new int[rawPayouts.size()];
        int deducted = 0;
        for (int i = 0; i < rawPayouts.size(); i++) {
            int raw = rawPayouts.get(i).amount();
            int share = (int) Math.floor((long) raw * totalRake / (double) totalPot);
            adjusted[i] = raw - share;
            deducted += share;
        }
        int remainder = totalRake - deducted;
        for (int i = 0; i < adjusted.length && remainder > 0; i++) {
            if (adjusted[i] > 0) {
                adjusted[i]--;
                remainder--;
            }
        }
        List<Payout> result = new ArrayList<>(rawPayouts.size());
        for (int i = 0; i < rawPayouts.size(); i++) {
            result.add(new Payout(rawPayouts.get(i).playerId(), adjusted[i]));
        }
        state.setRakeAmount(totalRake);
        state.addEvent("RAKE", "Platform rake " + totalRake);
        return List.copyOf(result);
    }

    private void beginBettingRound(BettingRound round, GameStatus status, boolean preflop) {
        state.setBettingRound(round);
        state.setStatus(status);
        if (!preflop) {
            for (PlayerState player : state.getPlayers()) {
                player.resetForBettingRound();
            }
            state.setCurrentBet(0);
            state.setLastRaiseAmount(config.bigBlind());
            state.setMinimumRaise(config.bigBlind());
        }
    }

    private void dealHoleCards(List<PlayerState> eligible) {
        int first = turnManager.nextSeat(state, state.getDealerSeat(), eligible::contains);
        for (int round = 0; round < variant.getInitialHoleCards(); round++) {
            int seat = first;
            for (int i = 0; i < eligible.size(); i++) {
                PlayerState player = state.playerAt(seat);
                player.addHoleCard(deck.draw());
                if (i < eligible.size() - 1) {
                    seat = turnManager.nextSeat(state, seat, eligible::contains);
                }
            }
        }
        state.addEvent("CARDS_DEALT", "Hole cards dealt");
    }

    private void postBlinds() {
        PlayerState small = state.getSmallBlindSeat() >= 0 ? state.playerAt(state.getSmallBlindSeat()) : null;
        PlayerState big = state.playerAt(state.getBigBlindSeat());
        if (small != null) {
            potManager.collectBet(small, Math.min(config.smallBlind(), small.getChipStack()));
        }
        potManager.collectBet(big, Math.min(config.bigBlind(), big.getChipStack()));
        int smallBet = small != null ? small.getBetThisRound() : 0;
        state.setCurrentBet(Math.max(smallBet, big.getBetThisRound()));
        if (big.getBetThisRound() < config.bigBlind() && smallBet > big.getBetThisRound()) {
            state.setCurrentBet(smallBet);
        }
        if (big.getBetThisRound() >= config.bigBlind()) {
            state.setCurrentBet(Math.max(state.getCurrentBet(), config.bigBlind()));
        }
        state.setLastRaiseAmount(config.bigBlind());
        state.setMinimumRaise(config.bigBlind());
        state.addEvent("BLINDS_POSTED", small != null
                ? "SB " + small.getUsername() + ", BB " + big.getUsername()
                : "Dead SB, BB " + big.getUsername());
    }

    private void postAntes(List<PlayerState> eligible) {
        if (config.ante() == 0) return;
        for (var player : eligible) {
            potManager.collectBet(player, Math.min(config.ante(), player.getChipStack()));
            // Antes build the pot without counting toward the current street's live bet.
            player.resetForBettingRound();
        }
        state.addEvent("ANTES_POSTED", "Ante " + config.ante());
    }

    private void moveDealerButton(List<PlayerState> eligible) {
        if (state.getDealerSeat() < 0) {
            state.setDealerSeat(eligible.getFirst().getSeat());
            return;
        }
        int next = turnManager.nextSeat(state, state.getDealerSeat(), eligible::contains);
        state.setDealerSeat(next);
    }

    private void assignDeadButtonAndBlinds(List<PlayerState> eligible) {
        if (state.getLastBigBlindSeat() < 0) {
            int dealer = state.getDealerSeat() >= 0
                    ? turnManager.nextSeat(state, state.getDealerSeat(), eligible::contains)
                    : eligible.getFirst().getSeat();
            state.setDealerSeat(dealer);
            if (eligible.size() == 2) {
                state.setSmallBlindSeat(dealer);
                state.setBigBlindSeat(turnManager.nextSeat(state, dealer, eligible::contains));
            } else {
                int small = turnManager.nextSeat(state, dealer, eligible::contains);
                int big = turnManager.nextSeat(state, small, eligible::contains);
                state.setSmallBlindSeat(small);
                state.setBigBlindSeat(big);
            }
            state.setLastBigBlindSeat(state.getBigBlindSeat());
            return;
        }

        int lastBB = state.getLastBigBlindSeat();
        int big = turnManager.nextSeat(state, lastBB, eligible::contains);
        state.setBigBlindSeat(big);
        if (eligible.size() == 2) {
            int other = turnManager.nextSeat(state, big, eligible::contains);
            state.setDealerSeat(other);
            state.setSmallBlindSeat(other);
        } else {
            boolean lastBBAlive = eligible.stream().anyMatch(p -> p.getSeat() == lastBB) && lastBB != big;
            if (lastBBAlive) {
                state.setSmallBlindSeat(lastBB);
                state.setDealerSeat(prevEligibleSeat(eligible, lastBB));
            } else {
                state.setSmallBlindSeat(-1);
                state.setDealerSeat(prevEligibleSeat(eligible, big));
            }
        }
        state.setLastBigBlindSeat(big);
    }

    private int prevEligibleSeat(List<PlayerState> eligible, int targetSeat) {
        for (int i = 0; i < eligible.size(); i++) {
            if (eligible.get(i).getSeat() == targetSeat) {
                int prevIdx = (i - 1 + eligible.size()) % eligible.size();
                return eligible.get(prevIdx).getSeat();
            }
        }
        return eligible.getFirst().getSeat();
    }

    private void burn() {
        if (variant.burnBeforeCommunityDeals()) {
            deck.draw();
        }
    }

    public void sitIn(String playerId) {
        PlayerState player = requirePlayer(playerId);
        if (!player.isSittingOut()) {
            return;
        }
        player.setSittingOut(false);
        player.setSitOutSince(null);
        player.resetConsecutiveTimeouts();
        if (!variant.requiresStudStreets() && (state.getHandNumber() > 0 || state.getLastBigBlindSeat() >= 0)) {
            player.setWaitingForBigBlind(true);
        }
        state.addEvent("PLAYER_SAT_IN", player.getUsername() + " returned from sit-out");
    }

    private List<PlayerState> resolveEligiblePlayers(List<PlayerState> allWithChips) {
        List<PlayerState> active = allWithChips.stream().filter(p -> !p.isSittingOut()).toList();
        if (variant.requiresStudStreets() || state.getLastBigBlindSeat() < 0) {
            for (PlayerState p : active) {
                p.setWaitingForBigBlind(false);
            }
            return active;
        }
        int nextBB = turnManager.nextSeat(state, state.getLastBigBlindSeat(), active::contains);
        List<PlayerState> ready = new ArrayList<>();
        for (PlayerState p : active) {
            if (!p.isWaitingForBigBlind() || p.getSeat() == nextBB) {
                p.setWaitingForBigBlind(false);
                ready.add(p);
            }
        }
        if (ready.size() < 2) {
            for (PlayerState p : active) {
                p.setWaitingForBigBlind(false);
            }
            return active;
        }
        return ready;
    }

    private List<PlayerState> playersWithChips() {
        return state.getPlayers().stream()
                .filter(player -> player.getChipStack() > 0)
                .sorted((a, b) -> Integer.compare(a.getSeat(), b.getSeat()))
                .toList();
    }

    private int firstEmptySeat() {
        for (int seat = 0; seat < config.maxPlayers(); seat++) {
            if (state.playerAt(seat) == null) {
                return seat;
            }
        }
        return -1;
    }

    private void requireBetweenHands() {
        if (state.isHandInProgress()
                || state.isBettingActive()
                || state.getStatus() == GameStatus.PAYOUT) {
            throw GameActionException.alreadyStarted();
        }
    }

    private PlayerState requirePlayer(String playerId) {
        PlayerState player = state.player(playerId);
        if (player == null) {
            throw GameActionException.playerNotFound();
        }
        return player;
    }

    private static String cards(List<Card> cards) {
        return String.join(" ", cards.stream().map(Card::code).toList());
    }
}
