package com.poker.bot;

import com.poker.dto.GameActionRequest;
import com.poker.game.engine.ActionType;
import com.poker.game.engine.GameStatus;
import com.poker.game.engine.LegalActions;
import com.poker.game.engine.PlayerState;
import com.poker.game.evaluator.HandEvaluator;
import com.poker.game.evaluator.HandRank;
import com.poker.game.model.Card;
import com.poker.game.model.Rank;
import com.poker.game.model.Suit;
import com.poker.game.variants.Variants;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Strategically calibrated poker bot using only legal observable state:
 * variant-exact hand evaluation, board texture & kicker awareness,
 * stack/pot-commitment discipline against shoves, and heads-up positional aggression.
 */
public class BotBrain {

    private final HandEvaluator evaluator = new HandEvaluator();

    public GameActionRequest choose(PlayerState self, LegalActions legal, GameStatus status, List<Card> board, int pot) {
        return choose(self, legal, status, board, pot, null);
    }

    public GameActionRequest choose(
            PlayerState self,
            LegalActions legal,
            GameStatus status,
            List<Card> board,
            int pot,
            String variant
    ) {
        return choose(self, legal, status, board, pot, variant, false);
    }

    public GameActionRequest choose(
            PlayerState self,
            LegalActions legal,
            GameStatus status,
            List<Card> board,
            int pot,
            String variant,
            boolean headsUp
    ) {
        if (legal == null || legal.actions().isEmpty()) {
            throw new IllegalStateException("No legal actions for bot");
        }
        if (legal.allows(ActionType.DISCARD)) {
            return chooseDiscardOrDraw(self, legal, status);
        }
        return chooseBetting(self, legal, status, board, pot, variant, headsUp);
    }

    private GameActionRequest chooseDiscardOrDraw(PlayerState self, LegalActions legal, GameStatus status) {
        List<Card> holes = self.getHoleCards();
        if (status == GameStatus.DISCARD) {
            int worst = bestPineappleDiscardIndex(holes);
            return new GameActionRequest("DISCARD", worst, null, requestId());
        }
        int maxDraw = legal.maxBetOrRaiseTo();
        List<Integer> discard = drawDiscardIndices(holes, maxDraw);
        return new GameActionRequest("DISCARD", null, discard, requestId());
    }

    private GameActionRequest chooseBetting(
            PlayerState self,
            LegalActions legal,
            GameStatus status,
            List<Card> board,
            int pot,
            String variant,
            boolean headsUp
    ) {
        boolean isRazz = isRazzGame(variant, status);
        boolean preflop = isPreCommunity(status) && (board == null || board.isEmpty());
        double strength = isRazz
                ? razzStrength(self.getHoleCards())
                : handStrength(self.getHoleCards(), board, status, variant);

        if (headsUp && !isRazz && preflop && self.getHoleCards().size() < 5 && strength >= 0.42) {
            strength = Math.min(0.96, strength + 0.05);
        }

        boolean facingBet = legal.callAmount() > 0;
        int callAmount = legal.callAmount();
        double potOdds = facingBet ? callAmount / (double) Math.max(1, pot + callAmount) : 0.0;
        double stackCommitment = facingBet ? callAmount / (double) Math.max(1, self.getChipStack() + callAmount) : 0.0;
        double overbetRatio = facingBet && pot > 0 ? callAmount / (double) pot : 0.0;
        ThreadLocalRandom rng = ThreadLocalRandom.current();

        if (!facingBet) {
            String openAction = legal.allows(ActionType.BET) ? "BET" : (legal.allows(ActionType.RAISE) ? "RAISE" : null);
            ActionType openType = "BET".equals(openAction) ? ActionType.BET : ("RAISE".equals(openAction) ? ActionType.RAISE : null);
            if (openType != null) {
                if (strength >= 0.72) {
                    int to = sizedPotBet(legal, pot, headsUp ? (0.65 + rng.nextDouble() * 0.25) : (0.65 + rng.nextDouble() * 0.30));
                    return new GameActionRequest(openAction, to, null, requestId());
                }
                if (strength >= 0.56 && rng.nextDouble() < (headsUp ? 0.78 : 0.55)) {
                    int to = sizedPotBet(legal, pot, 0.50 + rng.nextDouble() * 0.20);
                    return new GameActionRequest(openAction, to, null, requestId());
                }
                if (headsUp && strength >= 0.45 && (preflop || status == GameStatus.FLOP) && rng.nextDouble() < 0.52) {
                    int to = sizedPotBet(legal, pot, preflop ? 0.65 : 0.45);
                    return new GameActionRequest(openAction, to, null, requestId());
                }
                if (!headsUp && status == GameStatus.FLOP && strength >= 0.44 && rng.nextDouble() < 0.26) {
                    int to = sizedPotBet(legal, pot, 0.42);
                    return new GameActionRequest(openAction, to, null, requestId());
                }
                // Controlled heads-up continuation / steal bluff only on early streets, never empty air all-in
                if (headsUp && (status == GameStatus.FLOP || preflop) && pot > 0 && rng.nextDouble() < 0.14) {
                    int to = sizedPotBet(legal, pot, 0.45);
                    return new GameActionRequest(openAction, to, null, requestId());
                }
            }
            if (legal.allows(ActionType.CHECK)) {
                return new GameActionRequest("CHECK", null, null, requestId());
            }
            if (openAction != null) {
                return new GameActionRequest(openAction, legal.minBetOrRaiseTo(), null, requestId());
            }
        } else {
            double callThreshold = computeCallThreshold(potOdds, stackCommitment, overbetRatio, preflop, headsUp, isRazz, status);
            boolean raiseWorthy = strength >= Math.max(headsUp ? 0.66 : 0.72, potOdds + 0.18);
            boolean canCall = strength >= callThreshold;

            if (raiseWorthy && legal.allows(ActionType.RAISE)) {
                double raiseFreq = strength >= 0.80 ? 0.82 : (headsUp ? 0.62 : 0.48);
                if (rng.nextDouble() < raiseFreq) {
                    int to = sizedPotRaise(self, legal, pot, 0.70 + rng.nextDouble() * 0.30);
                    return new GameActionRequest("RAISE", to, null, requestId());
                }
            }

            if (canCall && legal.allows(ActionType.CALL)) {
                return new GameActionRequest("CALL", null, null, requestId());
            }

            // When facing an all-in (CALL is unavailable and only ALL_IN/FOLD exist) or with monster hands
            boolean strongAllIn = strength >= (headsUp ? 0.74 : 0.80)
                    || (canCall && !legal.allows(ActionType.CALL) && strength >= callThreshold);
            if (legal.allows(ActionType.ALL_IN) && strongAllIn) {
                return new GameActionRequest("ALL_IN", null, null, requestId());
            }

            if (legal.allows(ActionType.FOLD)) {
                return new GameActionRequest("FOLD", null, null, requestId());
            }
            if (legal.allows(ActionType.CALL)) {
                return new GameActionRequest("CALL", null, null, requestId());
            }
            if (legal.allows(ActionType.ALL_IN)) {
                return new GameActionRequest("ALL_IN", null, null, requestId());
            }
        }

        if (legal.allows(ActionType.CHECK)) {
            return new GameActionRequest("CHECK", null, null, requestId());
        }
        if (legal.allows(ActionType.CALL)) {
            return new GameActionRequest("CALL", null, null, requestId());
        }
        if (legal.allows(ActionType.FOLD)) {
            return new GameActionRequest("FOLD", null, null, requestId());
        }
        ActionType any = legal.actions().iterator().next();
        return new GameActionRequest(any.name(), null, null, requestId());
    }

    private static double computeCallThreshold(
            double potOdds,
            double stackCommitment,
            double overbetRatio,
            boolean preflop,
            boolean headsUp,
            boolean isRazz,
            GameStatus status
    ) {
        if (isRazz) {
            boolean lateStreet = status == GameStatus.SIXTH_STREET || status == GameStatus.SEVENTH_STREET;
            double base = potOdds + (lateStreet ? 0.24 : 0.14);
            return Math.min(0.80, Math.max(lateStreet ? 0.56 : 0.42, base));
        }

        // Massive shove / overbet: demand genuine showdown value or premium equity
        if (stackCommitment >= 0.45 || overbetRatio >= 1.35) {
            double floor = preflop ? (headsUp ? 0.62 : 0.70) : (headsUp ? 0.58 : 0.66);
            return Math.min(0.88, Math.max(floor, potOdds * 0.85));
        }

        // Medium bet (0.65x..1.35x pot or 20%..45% stack)
        if (stackCommitment >= 0.20 || overbetRatio >= 0.65) {
            double floor = preflop ? (headsUp ? 0.46 : 0.54) : (headsUp ? 0.48 : 0.54);
            return Math.min(0.82, Math.max(floor, potOdds + (headsUp ? 0.04 : 0.08)));
        }

        // Standard small/min bet: defend wider in heads-up using pot odds
        double floor = headsUp ? 0.34 : 0.42;
        return Math.min(0.75, Math.max(floor, potOdds + (headsUp ? 0.01 : 0.05)));
    }

    int sizedPotBet(LegalActions legal, int pot, double potFraction) {
        int min = legal.minBetOrRaiseTo();
        int max = legal.maxBetOrRaiseTo();
        if (max <= min) {
            return min;
        }
        int basePot = Math.max(min, pot);
        int target = (int) Math.round(basePot * Math.max(0.30, potFraction));
        return Math.max(min, Math.min(max, target));
    }

    int sizedPotRaise(LegalActions legal, int pot, double potFraction) {
        int min = legal.minBetOrRaiseTo();
        int max = legal.maxBetOrRaiseTo();
        if (max <= min) {
            return min;
        }
        int effectivePot = Math.max(min, pot + legal.callAmount() * 2);
        int target = (int) Math.round(legal.callAmount() + effectivePot * Math.max(0.4, potFraction));
        return Math.max(min, Math.min(max, target));
    }

    int sizedPotRaise(PlayerState self, LegalActions legal, int pot, double potFraction) {
        int min = legal.minBetOrRaiseTo();
        int max = legal.maxBetOrRaiseTo();
        if (max <= min) {
            return min;
        }
        int currentTo = (self != null ? self.getBetThisRound() : 0) + legal.callAmount();
        int effectivePot = Math.max(min, pot + legal.callAmount());
        int target = (int) Math.round(currentTo + effectivePot * Math.max(0.45, potFraction));
        return Math.max(min, Math.min(max, target));
    }

    double handStrength(List<Card> holes, List<Card> board, GameStatus status) {
        return handStrength(holes, board, status, null);
    }

    double handStrength(List<Card> holes, List<Card> board, GameStatus status, String variant) {
        if (holes == null || holes.isEmpty()) {
            return 0.2;
        }
        boolean hasBoard = board != null && !board.isEmpty();
        if (!hasBoard && holes.size() >= 5) {
            try {
                var evaluation = evaluator.evaluate(holes);
                return Math.min(0.99, rankToStrength(evaluation.getRank()));
            } catch (RuntimeException ex) {
                return preflopStrength(holes);
            }
        }
        if (!hasBoard || isPreCommunity(status)) {
            return preflopStrength(holes);
        }
        try {
            List<Card> combined = new ArrayList<>(holes.size() + board.size());
            combined.addAll(holes);
            combined.addAll(board);
            if (combined.size() < 5) {
                return preflopStrength(holes) * 0.7 + 0.15;
            }
            var evaluation = (variant != null && !variant.isBlank() && board.size() >= 3)
                    ? Variants.create(variant).evaluateHand(holes, board)
                    : evaluator.evaluate(combined);
            double base = rankToStrength(evaluation.getRank());
            if (evaluation.getRank() == HandRank.HIGH_CARD) {
                int maxHole = holes.stream().mapToInt(c -> rankValue(c.rank())).max().orElse(0);
                base += maxHole >= 13 ? 0.04 : 0.0;
            } else if (evaluation.getRank() == HandRank.ONE_PAIR) {
                base += pairQualityAdjustment(holes, board);
            } else if (evaluation.getRank() == HandRank.TWO_PAIR) {
                base += twoPairQualityAdjustment(holes, board);
            }
            if (evaluation.getRank().ordinal() <= HandRank.TWO_PAIR.ordinal()) {
                base -= boardDangerPenalty(holes, board, evaluation.getRank());
            }
            if (evaluation.getRank().ordinal() <= HandRank.ONE_PAIR.ordinal()) {
                base = Math.min(0.76, base + drawBonus(holes, board, status, variant));
            }
            return Math.max(0.14, Math.min(0.99, base));
        } catch (RuntimeException ex) {
            return preflopStrength(holes) * 0.6;
        }
    }

    private static double pairQualityAdjustment(List<Card> holes, List<Card> board) {
        int maxBoard = board.stream().mapToInt(c -> rankValue(c.rank())).max().orElse(0);
        int secondBoard = board.stream().mapToInt(c -> rankValue(c.rank()))
                .boxed().sorted(Comparator.reverseOrder()).skip(1).findFirst().orElse(0);

        // Check pocket pairs (even in 4-card Omaha)
        for (int i = 0; i < holes.size(); i++) {
            for (int j = i + 1; j < holes.size(); j++) {
                int r = rankValue(holes.get(i).rank());
                if (r == rankValue(holes.get(j).rank())) {
                    if (r > maxBoard) return 0.13; // Overpair
                    if (r > secondBoard) return 0.01;
                    return -0.09; // Low underpair
                }
            }
        }

        // Check hole card pairing with board
        int bestMatchedRank = 0;
        int bestKicker = 0;
        for (Card hole : holes) {
            int hv = rankValue(hole.rank());
            for (Card b : board) {
                if (hv == rankValue(b.rank()) && hv > bestMatchedRank) {
                    bestMatchedRank = hv;
                }
            }
        }
        if (bestMatchedRank > 0) {
            for (Card hole : holes) {
                int hv = rankValue(hole.rank());
                if (hv != bestMatchedRank && hv > bestKicker) {
                    bestKicker = hv;
                }
            }
            if (bestMatchedRank == maxBoard) {
                return bestKicker >= Rank.JACK.getValue() ? 0.12 : 0.07; // Top pair
            }
            if (bestMatchedRank >= secondBoard) {
                return 0.00; // Middle pair
            }
            return -0.08; // Bottom pair
        }

        // Only the board is paired — bot holds no real pair of its own
        return -0.14;
    }

    private static double twoPairQualityAdjustment(List<Card> holes, List<Card> board) {
        int holeHits = 0;
        for (Card hole : holes) {
            int hv = rankValue(hole.rank());
            if (board.stream().anyMatch(b -> rankValue(b.rank()) == hv)) {
                holeHits++;
            }
        }
        // True two-pair using 2 hole cards vs board-paired single pair
        return holeHits >= 2 ? 0.04 : -0.06;
    }

    private static double boardDangerPenalty(List<Card> holes, List<Card> board, HandRank rank) {
        if (board.size() < 4) return 0.0;
        Map<Suit, Integer> boardSuits = new EnumMap<>(Suit.class);
        for (Card c : board) boardSuits.merge(c.suit(), 1, Integer::sum);
        boolean fourFlushOnBoard = boardSuits.values().stream().anyMatch(count -> count >= 4);
        boolean threeFlushOnBoard = boardSuits.values().stream().anyMatch(count -> count >= 3);
        double penalty = 0.0;
        if (fourFlushOnBoard && rank.ordinal() < HandRank.FLUSH.ordinal()) {
            penalty += 0.10;
        } else if (threeFlushOnBoard && board.size() == 5 && rank == HandRank.ONE_PAIR) {
            penalty += 0.04;
        }
        return penalty;
    }

    private static boolean isRazzGame(String variant, GameStatus status) {
        if ("RAZZ".equalsIgnoreCase(variant)) {
            return true;
        }
        return status == GameStatus.THIRD_STREET
                || status == GameStatus.FOURTH_STREET
                || status == GameStatus.FIFTH_STREET
                || status == GameStatus.SIXTH_STREET
                || status == GameStatus.SEVENTH_STREET;
    }

    /** Evaluates 7-card stud lowball (Aces low, unpaired lower 5 cards = higher strength). */
    public double razzStrength(List<Card> holes) {
        if (holes == null || holes.isEmpty()) {
            return 0.2;
        }
        TreeSet<Integer> unique = new TreeSet<>();
        int pairs = 0;
        for (Card c : holes) {
            int low = c.rank() == Rank.ACE ? 1 : rankValue(c.rank());
            if (!unique.add(low)) {
                pairs++;
            }
        }
        if (holes.size() < 5) {
            int count = Math.min(3, unique.size());
            int sum = 0;
            int seen = 0;
            for (int v : unique) {
                sum += v;
                if (++seen >= count) break;
            }
            double avg = count == 0 ? 10.0 : (double) sum / count;
            double base = Math.max(0.18, Math.min(0.92, 1.05 - avg * 0.065));
            return Math.max(0.12, base - pairs * 0.24);
        }
        if (unique.size() < 5) {
            return 0.15;
        }
        int highFive = 0;
        int idx = 0;
        for (int v : unique) {
            highFive = v;
            if (++idx == 5) break;
        }
        return switch (highFive) {
            case 5 -> 0.96;
            case 6 -> 0.91;
            case 7 -> 0.85;
            case 8 -> 0.76;
            case 9 -> 0.60;
            case 10 -> 0.40;
            default -> 0.22;
        };
    }

    private static double drawBonus(List<Card> holes, List<Card> board, GameStatus status, String variant) {
        if (board.size() != 3 && board.size() != 4) {
            return 0.0;
        }
        boolean onFlop = status == GameStatus.FLOP || board.size() == 3;
        boolean isOmaha = "OMAHA".equalsIgnoreCase(variant);
        double bonus = 0.0;

        // Flush draw: in Omaha requires >=2 hole cards of the suit + >=2 board cards of the suit
        Map<Suit, Integer> boardSuits = new EnumMap<>(Suit.class);
        Map<Suit, Integer> holeSuits = new EnumMap<>(Suit.class);
        for (Card c : holes) holeSuits.merge(c.suit(), 1, Integer::sum);
        for (Card c : board) boardSuits.merge(c.suit(), 1, Integer::sum);
        for (Suit s : Suit.values()) {
            int hs = holeSuits.getOrDefault(s, 0);
            int bs = boardSuits.getOrDefault(s, 0);
            boolean flushDraw = isOmaha ? (hs >= 2 && bs >= 2 && hs + bs >= 4) : (hs >= 1 && hs + bs == 4);
            if (flushDraw) {
                bonus += onFlop ? 0.18 : 0.10;
                break;
            }
        }

        // Open-ended straight draw: 4 consecutive distinct ranks (non-Omaha or simplified)
        if (!isOmaha) {
            TreeSet<Integer> ranks = new TreeSet<>();
            for (Card c : holes) ranks.add(rankValue(c.rank()));
            for (Card c : board) ranks.add(rankValue(c.rank()));
            int run = 1;
            int prev = -10;
            for (int r : ranks) {
                if (r == prev + 1) {
                    run++;
                    if (run >= 4) {
                        bonus += onFlop ? 0.15 : 0.08;
                        break;
                    }
                } else {
                    run = 1;
                }
                prev = r;
            }
        }

        // Two overcards on flop
        if (onFlop && holes.size() >= 2) {
            int maxBoard = board.stream().mapToInt(c -> rankValue(c.rank())).max().orElse(0);
            long overs = holes.stream().filter(c -> rankValue(c.rank()) > maxBoard).count();
            if (overs >= 2) {
                bonus += 0.06;
            }
        }
        return bonus;
    }

    private static boolean isPreCommunity(GameStatus status) {
        return status == GameStatus.PRE_FLOP
                || status == GameStatus.DISCARD
                || status == GameStatus.THIRD_STREET
                || status == GameStatus.DRAW
                || status == GameStatus.STARTING;
    }

    private static double rankToStrength(HandRank rank) {
        return switch (rank) {
            case HIGH_CARD -> 0.22;
            case ONE_PAIR -> 0.48;
            case TWO_PAIR -> 0.66;
            case THREE_OF_A_KIND -> 0.78;
            case STRAIGHT -> 0.85;
            case FLUSH -> 0.89;
            case FULL_HOUSE -> 0.94;
            case FOUR_OF_A_KIND -> 0.98;
            case STRAIGHT_FLUSH, ROYAL_FLUSH -> 0.99;
            case RAZZ_LOW -> 0.5;
        };
    }

    /** Chen-inspired score normalized to 0..1 for 2+ hole cards (calibrated against ragged offsuit traps). */
    public double preflopStrength(List<Card> holes) {
        if (holes.size() == 1) {
            return rankValue(holes.getFirst().rank()) / 14.0;
        }
        if (holes.size() == 4) {
            return omahaPreflopStrength(holes);
        }
        return twoCardPreflopStrength(holes);
    }

    private static double twoCardPreflopStrength(List<Card> holes) {
        List<Card> sorted = holes.stream()
                .sorted(Comparator.comparingInt((Card c) -> rankValue(c.rank())).reversed())
                .toList();
        Card a = sorted.get(0);
        Card b = sorted.get(1);
        double score = rankValue(a.rank());
        if (a.rank() == b.rank()) {
            score *= 2;
            score = Math.max(score, 10); // Any pocket pair starts playable
        } else {
            score += rankValue(b.rank()) * 0.45;
            if (a.suit() == b.suit()) {
                score += 2.2;
            }
            int gap = Math.abs(rankValue(a.rank()) - rankValue(b.rank())) - 1;
            if (gap == 0) {
                score += 1.0;
            } else if (gap == 1) {
                score -= 1.0;
            } else if (gap == 2) {
                score -= 2.5;
            } else if (gap == 3) {
                score -= 4.5;
            } else {
                score -= 6.5;
            }
            if (gap <= 1 && rankValue(a.rank()) < Rank.QUEEN.getValue()) {
                score += 1.0;
            }
            // Extra penalty for rag kicker (<=5) with wide gap
            if (rankValue(b.rank()) <= 5 && gap >= 4) {
                score -= 1.5;
            }
        }
        if (sorted.size() == 3) {
            // Pineapple 3rd card: evaluate best 2-card pair inside the 3 hole cards
            double best2 = score;
            for (int skip = 0; skip < 3; skip++) {
                List<Card> pair = new ArrayList<>(2);
                for (int i = 0; i < 3; i++) {
                    if (i != skip) pair.add(sorted.get(i));
                }
                best2 = Math.max(best2, twoCardPreflopStrength(pair) * 24.0);
            }
            score = best2;
        }
        return Math.max(0.05, Math.min(0.98, score / 24.0));
    }

    private static double omahaPreflopStrength(List<Card> holes) {
        double bestPairScore = 0.0;
        for (int i = 0; i < holes.size(); i++) {
            for (int j = i + 1; j < holes.size(); j++) {
                bestPairScore = Math.max(bestPairScore, twoCardPreflopStrength(List.of(holes.get(i), holes.get(j))));
            }
        }
        Map<Suit, Integer> suits = new EnumMap<>(Suit.class);
        for (Card c : holes) suits.merge(c.suit(), 1, Integer::sum);
        long suitPairs = suits.values().stream().filter(cnt -> cnt >= 2).count();
        double synergy = suitPairs >= 2 ? 0.12 : (suitPairs == 1 ? 0.05 : -0.06);
        return Math.max(0.10, Math.min(0.98, bestPairScore + synergy));
    }

    int bestPineappleDiscardIndex(List<Card> holes) {
        if (holes.size() != 3) {
            return weakestIndex(holes);
        }
        int bestDiscard = 0;
        double bestKeepScore = -1.0;
        for (int drop = 0; drop < 3; drop++) {
            List<Card> kept = new ArrayList<>(2);
            for (int i = 0; i < 3; i++) {
                if (i != drop) kept.add(holes.get(i));
            }
            double score = twoCardPreflopStrength(kept);
            if (score > bestKeepScore) {
                bestKeepScore = score;
                bestDiscard = drop;
            }
        }
        return bestDiscard;
    }

    static int weakestIndex(List<Card> holes) {
        int worst = 0;
        int worstScore = Integer.MAX_VALUE;
        for (int i = 0; i < holes.size(); i++) {
            int score = rankValue(holes.get(i).rank());
            if (score < worstScore) {
                worstScore = score;
                worst = i;
            }
        }
        return worst;
    }

    public static List<Integer> drawDiscardIndices(List<Card> holes, int maxDraw) {
        if (holes.size() == 5) {
            try {
                var eval = new HandEvaluator().evaluate(holes);
                if (eval.getRank().ordinal() >= HandRank.STRAIGHT.ordinal()) {
                    return List.of(); // Stand pat on made Straight or better
                }
            } catch (RuntimeException ignored) {
            }
        }
        int[] counts = new int[15];
        for (Card card : holes) {
            counts[rankValue(card.rank())]++;
        }
        boolean hasPairs = false;
        for (int c : counts) {
            if (c >= 2) {
                hasPairs = true;
                break;
            }
        }
        // Without a pair, check 4-card flush draw or 4-card open-ended straight draw -> draw 1!
        if (!hasPairs && holes.size() == 5 && maxDraw >= 1) {
            Map<Suit, List<Integer>> bySuit = new EnumMap<>(Suit.class);
            for (int i = 0; i < holes.size(); i++) {
                bySuit.computeIfAbsent(holes.get(i).suit(), k -> new ArrayList<>()).add(i);
            }
            for (List<Integer> suitIdx : bySuit.values()) {
                if (suitIdx.size() == 4) {
                    for (int i = 0; i < holes.size(); i++) {
                        if (!suitIdx.contains(i)) return List.of(i);
                    }
                }
            }
            // Check 4 consecutive ranks -> discard the odd card
            for (int skip = 0; skip < holes.size(); skip++) {
                TreeSet<Integer> r4 = new TreeSet<>();
                for (int i = 0; i < holes.size(); i++) {
                    if (i != skip) r4.add(rankValue(holes.get(i).rank()));
                }
                if (r4.size() == 4 && r4.last() - r4.first() == 3) {
                    return List.of(skip);
                }
            }
        }

        List<Integer> candidates = new ArrayList<>();
        for (int i = 0; i < holes.size(); i++) {
            int value = rankValue(holes.get(i).rank());
            if (counts[value] == 1 && value < Rank.JACK.getValue()) {
                candidates.add(i);
            }
        }
        candidates.sort(Comparator.comparingInt(i -> rankValue(holes.get(i).rank())));
        int take = Math.min(maxDraw, Math.min(candidates.size(), 3));
        return List.copyOf(candidates.subList(0, take));
    }

    private static int rankValue(Rank rank) {
        return rank.getValue();
    }

    private static String requestId() {
        return "bot-" + Long.toHexString(ThreadLocalRandom.current().nextLong());
    }
}
