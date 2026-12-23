package com.poker.game.engine;

import com.poker.game.model.Card;
import com.poker.game.model.Rank;
import com.poker.game.model.Suit;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Isolated Standard Seven-Card Stud Razz rules helper.
 * Preserves Ace-to-Five lowball ranking (Ace = 1 low, King = 13 high).
 */
public final class StudRazzRules {

    public static final int MAX_BETS_PER_STREET = 4;

    private StudRazzRules() {
    }

    public static int anteAmount(TableConfig config) {
        return config.ante() > 0 ? config.ante() : Math.max(1, config.smallBlind() / 5);
    }

    public static int bringInAmount(TableConfig config) {
        return Math.max(1, config.smallBlind() / 2);
    }

    public static int smallBet(TableConfig config) {
        return config.bigBlind();
    }

    public static int bigBet(TableConfig config) {
        return config.bigBlind() * 2;
    }

    public static int streetBet(TableConfig config, BettingRound round) {
        return switch (round) {
            case THIRD_STREET, FOURTH_STREET -> smallBet(config);
            case FIFTH_STREET, SIXTH_STREET, SEVENTH_STREET -> bigBet(config);
            default -> smallBet(config);
        };
    }

    /** In Razz, Ace is low (1) and King is high (13) for both bring-in and showdown. */
    public static int lowRankValue(Rank rank) {
        return rank == Rank.ACE ? 1 : rank.getValue();
    }

    /** Standard Stud suit hierarchy for bring-in tie-break: Spades > Hearts > Diamonds > Clubs. */
    public static int suitStrength(Suit suit) {
        return switch (suit) {
            case SPADES -> 4;
            case HEARTS -> 3;
            case DIAMONDS -> 2;
            case CLUBS -> 1;
        };
    }

    /** Highest exposed 3rd-street card posts the bring-in; ties broken by suit (S > H > D > C). */
    public static PlayerState findBringInPlayer(List<PlayerState> eligible) {
        PlayerState chosen = null;
        Card highestCard = null;
        for (PlayerState player : eligible) {
            List<Card> exposed = player.exposedHoleCards();
            Card upCard = exposed.isEmpty() ? player.getHoleCards().getLast() : exposed.getLast();
            if (chosen == null || compareBringInCard(upCard, highestCard) > 0) {
                chosen = player;
                highestCard = upCard;
            }
        }
        return chosen;
    }

    public static int compareBringInCard(Card a, Card b) {
        int cmp = Integer.compare(lowRankValue(a.rank()), lowRankValue(b.rank()));
        if (cmp != 0) {
            return cmp;
        }
        return Integer.compare(suitStrength(a.suit()), suitStrength(b.suit()));
    }

    /**
     * On 4th through 7th Street, the active player with the lowest exposed up-card hand acts first.
     * Ties are broken clockwise from left of the dealer.
     */
    public static int firstToActAfterThirdStreet(GameState state, TurnManager turnManager) {
        List<String> clockwise = turnManager.clockwiseIdsFromLeftOfDealer(state);
        PlayerState best = null;
        for (String playerId : clockwise) {
            PlayerState player = state.player(playerId);
            if (player == null || !player.canActInHand()) {
                continue;
            }
            if (best == null || compareExposedLow(player.exposedHoleCards(), best.exposedHoleCards()) < 0) {
                best = player;
            }
        }
        return best == null ? -1 : best.getSeat();
    }

    /**
     * Compares two exposed Stud up-card boards (2 to 4 cards) for Razz lowball action order.
     * Returns &lt; 0 if {@code a} is lower (better Razz board) than {@code b}.
     */
    public static int compareExposedLow(List<Card> a, List<Card> b) {
        List<Integer> keyA = exposedLowSortKey(a);
        List<Integer> keyB = exposedLowSortKey(b);
        int len = Math.min(keyA.size(), keyB.size());
        for (int i = 0; i < len; i++) {
            int cmp = Integer.compare(keyA.get(i), keyB.get(i));
            if (cmp != 0) {
                return cmp;
            }
        }
        return Integer.compare(keyA.size(), keyB.size());
    }

    private static List<Integer> exposedLowSortKey(List<Card> cards) {
        Map<Integer, Integer> counts = new HashMap<>();
        for (Card card : cards) {
            counts.merge(lowRankValue(card.rank()), 1, Integer::sum);
        }
        int maxMult = counts.values().stream().mapToInt(Integer::intValue).max().orElse(1);
        int pairCount = (int) counts.values().stream().filter(c -> c == 2).count();
        // Category: 0 = no pairs, 1 = one pair, 2 = two pair, 3 = trips, 4 = quads
        int category;
        if (maxMult >= 4) category = 4;
        else if (maxMult == 3) category = 3;
        else if (pairCount >= 2) category = 2;
        else if (maxMult == 2) category = 1;
        else category = 0;

        List<Integer> key = new ArrayList<>();
        key.add(category);
        // Sort distinct ranks by (multiplicity DESC, rank DESC) so lower high-cards win
        List<Map.Entry<Integer, Integer>> entries = new ArrayList<>(counts.entrySet());
        entries.sort(Comparator.<Map.Entry<Integer, Integer>>comparingInt(Map.Entry::getValue).reversed()
                .thenComparing(Comparator.<Map.Entry<Integer, Integer>>comparingInt(Map.Entry::getKey).reversed()));
        for (var e : entries) {
            key.add(e.getKey());
        }
        return key;
    }
}
