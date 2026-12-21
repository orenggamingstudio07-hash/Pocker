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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Heuristic "trained" bot: pot-odds aware calling, Chen-style preflop strength,
 * made-hand aggression postflop, and sensible discard/draw choices.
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
            // Pineapple: discard exactly one — drop the weakest singleton
            int worst = weakestIndex(holes);
            return new GameActionRequest("DISCARD", worst, null, requestId());
        }
        // 5-Card Draw: discard 0..max of the weakest unpaired / low cards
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
        double strength = isRazz
                ? razzStrength(self.getHoleCards())
                : handStrength(self.getHoleCards(), board, status);
        if (headsUp && !isRazz && isPreCommunity(status) && (board == null || board.isEmpty()) && self.getHoleCards().size() < 5 && strength >= 0.26) {
            strength = Math.min(0.96, strength + 0.10);
        }
        boolean facingBet = legal.callAmount() > 0;
        double potOdds = facingBet ? legal.callAmount() / (double) Math.max(1, pot + legal.callAmount()) : 0;
        ThreadLocalRandom rng = ThreadLocalRandom.current();

        if (!facingBet) {
            if (strength >= 0.70 && legal.allows(ActionType.BET)) {
                int to = sizedPotBet(legal, pot, 0.65 + rng.nextDouble() * 0.3);
                return new GameActionRequest("BET", to, null, requestId());
            }
            if (strength >= 0.52 && legal.allows(ActionType.BET) && rng.nextDouble() < (headsUp ? 0.68 : 0.48)) {
                int to = sizedPotBet(legal, pot, 0.45 + rng.nextDouble() * 0.25);
                return new GameActionRequest("BET", to, null, requestId());
            }
            if (headsUp && strength >= 0.34 && legal.allows(ActionType.BET) && rng.nextDouble() < 0.36) {
                int to = sizedPotBet(legal, pot, 0.45);
                return new GameActionRequest("BET", to, null, requestId());
            }
            if (!headsUp && status == GameStatus.FLOP && strength >= 0.40 && legal.allows(ActionType.BET) && rng.nextDouble() < 0.24) {
                int to = sizedPotBet(legal, pot, 0.42);
                return new GameActionRequest("BET", to, null, requestId());
            }
            if (headsUp && pot > 0 && legal.allows(ActionType.BET) && rng.nextDouble() < 0.14) {
                int to = sizedPotBet(legal, pot, 0.50);
                return new GameActionRequest("BET", to, null, requestId());
            }
            if (legal.allows(ActionType.CHECK)) {
                return new GameActionRequest("CHECK", null, null, requestId());
            }
            if (legal.allows(ActionType.BET)) {
                return new GameActionRequest("BET", legal.minBetOrRaiseTo(), null, requestId());
            }
        } else {
            boolean strong = strength >= potOdds + (headsUp ? 0.05 : 0.08) || strength >= (headsUp ? 0.62 : 0.68);
            boolean medium = strength >= potOdds - (headsUp ? 0.08 : 0.02) || strength >= (headsUp ? 0.34 : 0.42);
            if (strong && legal.allows(ActionType.RAISE) && rng.nextDouble() < (headsUp ? 0.65 : 0.52)) {
                int to = sizedPotRaise(legal, pot, 0.75 + rng.nextDouble() * 0.35);
                return new GameActionRequest("RAISE", to, null, requestId());
            }
            if ((strong || medium) && legal.allows(ActionType.CALL)) {
                return new GameActionRequest("CALL", null, null, requestId());
            }
            if (legal.allows(ActionType.ALL_IN) && (strength >= 0.72 || (headsUp && strength >= Math.max(0.58, potOdds + 0.06)))) {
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

    int sizedPotBet(LegalActions legal, int pot, double potFraction) {
        int min = legal.minBetOrRaiseTo();
        int max = legal.maxBetOrRaiseTo();
        if (max <= min) {
            return min;
        }
        int basePot = Math.max(min, pot);
        int target = (int) Math.round(basePot * Math.max(0.25, potFraction));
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

    double handStrength(List<Card> holes, List<Card> board, GameStatus status) {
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
            var evaluation = evaluator.evaluate(combined);
            double base = rankToStrength(evaluation.getRank());
            if (evaluation.getRank() == HandRank.ONE_PAIR) {
                base += pairQualityAdjustment(holes, board);
            }
            if (evaluation.getRank().ordinal() <= HandRank.ONE_PAIR.ordinal()) {
                base = Math.min(0.76, base + drawBonus(holes, board, status));
            }
            return Math.max(0.18, base);
        } catch (RuntimeException ex) {
            return preflopStrength(holes) * 0.6;
        }
    }

    private static double pairQualityAdjustment(List<Card> holes, List<Card> board) {
        int maxBoard = board.stream().mapToInt(c -> rankValue(c.rank())).max().orElse(0);
        boolean pocketPair = holes.size() >= 2 && rankValue(holes.get(0).rank()) == rankValue(holes.get(1).rank());
        if (pocketPair && rankValue(holes.get(0).rank()) > maxBoard) {
            return 0.11;
        }
        for (Card hole : holes) {
            int hv = rankValue(hole.rank());
            for (Card b : board) {
                if (hv == rankValue(b.rank())) {
                    return hv == maxBoard ? 0.09 : 0.02;
                }
            }
        }
        // Only the board is paired, not the bot's hole cards.
        return -0.08;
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
            return Math.max(0.12, base - pairs * 0.22);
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
            case 6 -> 0.90;
            case 7 -> 0.82;
            case 8 -> 0.72;
            case 9 -> 0.58;
            case 10 -> 0.42;
            default -> 0.26;
        };
    }

    private static double drawBonus(List<Card> holes, List<Card> board, GameStatus status) {
        if (board.size() != 3 && board.size() != 4) {
            return 0.0;
        }
        boolean onFlop = status == GameStatus.FLOP || board.size() == 3;
        double bonus = 0.0;

        // Flush draw: 4 cards of the same suit with at least one hole card contributing
        Map<com.poker.game.model.Suit, Integer> suitCounts = new EnumMap<>(com.poker.game.model.Suit.class);
        Map<com.poker.game.model.Suit, Integer> holeSuits = new EnumMap<>(com.poker.game.model.Suit.class);
        for (Card c : holes) {
            suitCounts.merge(c.suit(), 1, Integer::sum);
            holeSuits.merge(c.suit(), 1, Integer::sum);
        }
        for (Card c : board) {
            suitCounts.merge(c.suit(), 1, Integer::sum);
        }
        for (var entry : suitCounts.entrySet()) {
            if (entry.getValue() == 4 && holeSuits.getOrDefault(entry.getKey(), 0) >= 1) {
                bonus += onFlop ? 0.17 : 0.10;
                break;
            }
        }

        // Open-ended straight draw: 4 consecutive distinct ranks
        TreeSet<Integer> ranks = new TreeSet<>();
        for (Card c : holes) ranks.add(rankValue(c.rank()));
        for (Card c : board) ranks.add(rankValue(c.rank()));
        int run = 1;
        int prev = -10;
        for (int r : ranks) {
            if (r == prev + 1) {
                run++;
                if (run >= 4) {
                    bonus += onFlop ? 0.14 : 0.08;
                    break;
                }
            } else {
                run = 1;
            }
            prev = r;
        }

        // Two overcards on flop
        if (onFlop && holes.size() >= 2) {
            int maxBoard = board.stream().mapToInt(c -> rankValue(c.rank())).max().orElse(0);
            long overs = holes.stream().filter(c -> rankValue(c.rank()) > maxBoard).count();
            if (overs >= 2) {
                bonus += 0.07;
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
            case HIGH_CARD -> 0.28;
            case ONE_PAIR -> 0.48;
            case TWO_PAIR -> 0.62;
            case THREE_OF_A_KIND -> 0.74;
            case STRAIGHT -> 0.82;
            case FLUSH -> 0.86;
            case FULL_HOUSE -> 0.92;
            case FOUR_OF_A_KIND -> 0.97;
            case STRAIGHT_FLUSH, ROYAL_FLUSH -> 0.99;
            case RAZZ_LOW -> 0.5;
        };
    }

    /** Chen-inspired score normalized to 0..1 for 2+ hole cards. */
    public double preflopStrength(List<Card> holes) {
        if (holes.size() == 1) {
            return rankValue(holes.getFirst().rank()) / 14.0;
        }
        List<Card> sorted = holes.stream()
                .sorted(Comparator.comparingInt((Card c) -> rankValue(c.rank())).reversed())
                .toList();
        Card a = sorted.get(0);
        Card b = sorted.get(1);
        double score = rankValue(a.rank());
        if (a.rank() == b.rank()) {
            score *= 2;
            score = Math.max(score, 5);
        } else {
            score += rankValue(b.rank()) / 2.0;
            if (a.suit() == b.suit()) {
                score += 2;
            }
            int gap = Math.abs(rankValue(a.rank()) - rankValue(b.rank())) - 1;
            if (gap == 1) {
                score -= 1;
            } else if (gap == 2) {
                score -= 2;
            } else if (gap == 3) {
                score -= 4;
            } else if (gap >= 4) {
                score -= 5;
            }
            if (gap <= 1 && rankValue(a.rank()) < Rank.QUEEN.getValue()) {
                score += 1;
            }
        }
        // Extra hole cards (Omaha/Pineapple/Draw/Razz): boost by next best ranks
        for (int i = 2; i < Math.min(sorted.size(), 4); i++) {
            score += rankValue(sorted.get(i).rank()) * 0.15;
        }
        return Math.max(0.05, Math.min(0.98, score / 20.0));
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
        int[] counts = new int[15];
        for (Card card : holes) {
            counts[rankValue(card.rank())]++;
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
