package com.poker.game.engine;

import com.poker.game.model.Card;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class PlayerState {
    public record Snapshot(String playerId, String username, int seat, int chipStack, List<Card> holeCards,
                           List<Boolean> cardExposed,
                           int betThisRound, int lastActionBet, int handContribution, boolean folded, boolean allIn,
                           boolean actedThisRound, boolean raiseAllowed, boolean connected, boolean drawCompleted,
                           boolean waitingForBigBlind, boolean disconnectGraceUsedThisHand,
                           int consecutiveTimeouts, boolean sittingOut, java.time.Instant sitOutSince) {
        public Snapshot {
            holeCards = List.copyOf(holeCards);
            cardExposed = cardExposed == null ? List.of() : List.copyOf(cardExposed);
        }
    }
    public Snapshot snapshot() {
        return new Snapshot(playerId, username, seat, chipStack, holeCards, cardExposed, betThisRound, lastActionBet,
                handContribution, folded, allIn, actedThisRound, raiseAllowed, connected, drawCompleted,
                waitingForBigBlind, disconnectGraceUsedThisHand, consecutiveTimeouts, sittingOut, sitOutSince);
    }
    public static PlayerState restore(Snapshot s) {
        PlayerState p = new PlayerState(s.playerId(), s.username(), s.seat(), s.chipStack());
        p.holeCards.addAll(s.holeCards());
        for (int i = 0; i < s.holeCards().size(); i++) {
            boolean exposed = s.cardExposed() != null && i < s.cardExposed().size() && Boolean.TRUE.equals(s.cardExposed().get(i));
            p.cardExposed.add(exposed);
        }
        p.betThisRound = s.betThisRound(); p.lastActionBet = s.lastActionBet(); p.handContribution = s.handContribution();
        p.folded = s.folded(); p.allIn = s.allIn(); p.actedThisRound = s.actedThisRound();
        p.raiseAllowed = s.raiseAllowed(); p.connected = s.connected(); p.drawCompleted = s.drawCompleted();
        p.waitingForBigBlind = s.waitingForBigBlind();
        p.disconnectGraceUsedThisHand = s.disconnectGraceUsedThisHand();
        p.consecutiveTimeouts = s.consecutiveTimeouts();
        p.sittingOut = s.sittingOut();
        p.sitOutSince = s.sitOutSince();
        return p;
    }

    private final String playerId;
    private final String username;
    private final int seat;
    private int chipStack;
    private final List<Card> holeCards = new ArrayList<>();
    private final List<Boolean> cardExposed = new ArrayList<>();
    private int betThisRound;
    private int lastActionBet;
    private int handContribution;
    private boolean folded;
    private boolean allIn;
    private boolean actedThisRound;
    private boolean raiseAllowed = true;
    private boolean connected = true;
    private boolean drawCompleted;
    private boolean waitingForBigBlind;
    private boolean disconnectGraceUsedThisHand;
    private int consecutiveTimeouts;
    private boolean sittingOut;
    private java.time.Instant sitOutSince;

    public PlayerState(String playerId, String username, int seat, int chipStack) {
        this.playerId = Objects.requireNonNull(playerId, "playerId is required");
        this.username = Objects.requireNonNull(username, "username is required");
        this.seat = seat;
        this.chipStack = chipStack;
    }

    public String getPlayerId() {
        return playerId;
    }

    public String getUsername() {
        return username;
    }

    public int getSeat() {
        return seat;
    }

    public int getChipStack() {
        return chipStack;
    }

    public List<Card> getHoleCards() {
        return List.copyOf(holeCards);
    }

    public int getBetThisRound() {
        return betThisRound;
    }

    public int getHandContribution() {
        return handContribution;
    }

    public boolean isFolded() {
        return folded;
    }

    public boolean isAllIn() {
        return allIn;
    }

    public boolean hasActedThisRound() {
        return actedThisRound;
    }

    public boolean isRaiseAllowed() {
        return raiseAllowed;
    }

    public boolean isConnected() {
        return connected;
    }

    public boolean hasCompletedDraw() {
        return drawCompleted;
    }

    public PlayerStatus getStatus(boolean handInProgress) {
        if (sittingOut) {
            return PlayerStatus.SITTING_OUT;
        }
        if (chipStack == 0 && !handInProgress) {
            return PlayerStatus.SITTING_OUT;
        }
        if (!handInProgress) {
            return PlayerStatus.WAITING;
        }
        if (folded) {
            return PlayerStatus.FOLDED;
        }
        if (allIn) {
            return PlayerStatus.ALL_IN;
        }
        return PlayerStatus.ACTIVE;
    }

    public boolean isInHand() {
        return !folded && !holeCards.isEmpty();
    }

    public boolean canAct() {
        return !folded && !allIn && chipStack > 0;
    }

    public boolean canActInHand() {
        return isInHand() && canAct();
    }

    void addHoleCard(Card card) {
        addHoleCard(card, false);
    }

    void addHoleCard(Card card, boolean exposed) {
        holeCards.add(card);
        cardExposed.add(exposed);
    }

    public boolean isCardExposed(int index) {
        return index >= 0 && index < cardExposed.size() && Boolean.TRUE.equals(cardExposed.get(index));
    }

    public List<Card> exposedHoleCards() {
        List<Card> exposed = new ArrayList<>();
        for (int i = 0; i < holeCards.size(); i++) {
            if (isCardExposed(i)) {
                exposed.add(holeCards.get(i));
            }
        }
        return List.copyOf(exposed);
    }

    void collectAnte(int amount) {
        if (amount < 0) {
            throw new IllegalArgumentException("Cannot collect a negative amount");
        }
        if (amount > chipStack) {
            throw GameActionException.insufficientChips();
        }
        chipStack -= amount;
        handContribution += amount;
        if (chipStack == 0) {
            allIn = true;
        }
    }

    Card discardHoleCard(int index) {
        if (index < 0 || index >= holeCards.size()) {
            throw GameActionException.invalid("Choose one of your hole cards to discard.");
        }
        return holeCards.remove(index);
    }

    void markDrawCompleted() {
        drawCompleted = true;
    }

    void collect(int amount) {
        if (amount < 0) {
            throw new IllegalArgumentException("Cannot collect a negative amount");
        }
        if (amount > chipStack) {
            throw GameActionException.insufficientChips();
        }
        chipStack -= amount;
        betThisRound += amount;
        handContribution += amount;
        if (chipStack == 0) {
            allIn = true;
        }
    }

    void credit(int amount) {
        if (amount < 0) {
            throw new IllegalArgumentException("Cannot credit a negative amount");
        }
        chipStack += amount;
    }

    void fold() {
        folded = true;
        actedThisRound = true;
    }

    void markActed() {
        actedThisRound = true;
    }

    int getLastActionBet() {
        return lastActionBet;
    }

    void setLastActionBet(int lastActionBet) {
        this.lastActionBet = lastActionBet;
    }

    public boolean isWaitingForBigBlind() {
        return waitingForBigBlind;
    }

    void setWaitingForBigBlind(boolean waitingForBigBlind) {
        this.waitingForBigBlind = waitingForBigBlind;
    }

    public boolean isDisconnectGraceUsedThisHand() {
        return disconnectGraceUsedThisHand;
    }

    public void setDisconnectGraceUsedThisHand(boolean disconnectGraceUsedThisHand) {
        this.disconnectGraceUsedThisHand = disconnectGraceUsedThisHand;
    }

    public int getConsecutiveTimeouts() {
        return consecutiveTimeouts;
    }

    public void incrementConsecutiveTimeouts() {
        this.consecutiveTimeouts++;
    }

    public void setConsecutiveTimeouts(int consecutiveTimeouts) {
        this.consecutiveTimeouts = consecutiveTimeouts;
    }

    public void resetConsecutiveTimeouts() {
        this.consecutiveTimeouts = 0;
    }

    public boolean isSittingOut() {
        return sittingOut;
    }

    public void setSittingOut(boolean sittingOut) {
        this.sittingOut = sittingOut;
    }

    public java.time.Instant getSitOutSince() {
        return sitOutSince;
    }

    public void setSitOutSince(java.time.Instant sitOutSince) {
        this.sitOutSince = sitOutSince;
    }

    void setRaiseAllowed(boolean raiseAllowed) {
        this.raiseAllowed = raiseAllowed;
    }

    void clearActed() {
        actedThisRound = false;
    }

    void clearContributions() {
        betThisRound = 0;
        handContribution = 0;
    }

    void resetForBettingRound() {
        betThisRound = 0;
        lastActionBet = 0;
        actedThisRound = false;
        raiseAllowed = true;
    }

    void resetForNewHand() {
        holeCards.clear();
        cardExposed.clear();
        betThisRound = 0;
        lastActionBet = 0;
        handContribution = 0;
        folded = false;
        allIn = false;
        actedThisRound = false;
        raiseAllowed = true;
        drawCompleted = false;
        disconnectGraceUsedThisHand = false;
    }

    void setConnected(boolean connected) {
        this.connected = connected;
    }
}
