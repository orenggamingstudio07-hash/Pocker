# Razz Standard Rules Migration Plan

**Project Path:** `E:\Pocker`  
**Current Status:** `FAIL` on Standard 7-Card Stud Razz Structure | `PASS` on `HandEvaluator.evaluateRazz`  
**Gate Constraint:** Do **not** modify `TexasHoldemEngine` or other 4 variants (`TEXAS_HOLDEM`, `OMAHA`, `PINEAPPLE`, `FIVE_CARD_DRAW`) until this migration plan is approved.

---

## 1. Current State vs. Standard 7-Card Stud Razz

| Component | Current Implementation | Standard 7-Card Stud Razz |
|---|---|---|
| **Evaluator (`HandEvaluator.evaluateRazz`)** | Ace-to-Five lowball, straights/flushes ignored, no 8-or-better qualifier, handles `< 5` distinct ranks & pairs | **Compliant (`PASS`)** — preserve `HandEvaluator.evaluateRazz` & `evaluateRazzFive` |
| **Entry & Forced Bets** | Shared SB/BB (`postBlinds`, `assignBlinds`) | **Ante** by all active players + **Bring-in** by highest exposed 3rd Street up-card (suit tie-break: Spades > Hearts > Diamonds > Clubs) |
| **Dealing Sequence** | All-private `3 + 4` cards | **3rd Street:** 2 down + 1 up<br>**4th, 5th, 6th Streets:** 1 up each<br>**7th Street:** 1 down |
| **Betting Rounds** | Shared 4-round flop/turn/river model | **5 betting rounds** (3rd, 4th, 5th, 6th, 7th Street) |
| **Action Order** | Dealer-clockwise (`TurnManager`) | **3rd Street:** Bring-in posts, action proceeds clockwise.<br>**4th–7th Streets:** Player with the **lowest** exposed up-card hand acts first |
| **Betting Structure** | No-Limit | **Fixed Limit** (Small Bet on 3rd & 4th Streets; Big Bet on 5th, 6th, & 7th Streets; standard raise cap per street) |
| **Card Visibility (`TableMapper`)** | Masks all opponent hole cards | Exposes opponent **up-cards** (3rd–6th street exposed cards) while masking **down-cards** (2 initial + 7th street) and all folded private cards |

---

## 2. Isolated Migration Architecture (Zero Impact on Other 4 Variants)

To guarantee `TEXAS_HOLDEM`, `OMAHA`, `PINEAPPLE`, and `FIVE_CARD_DRAW` remain untouched:

1. **Dedicated Stud/Razz Engine or Strategy Delegate:**
   - Route `RAZZ` tables through an isolated `StudRazzEngine` (or `PokerVariant` strategy hooks dedicated to Stud streets) rather than branching `TexasHoldemEngine` with Razz-specific `if/else` flags.
   - Preserve `PokerVariant` contract, `PotManager` side-pot/split-pot logic, and `HandEvaluator.evaluateRazz`.

2. **Per-Card Visibility Metadata (`CardVisibility` / Up-Card vs. Down-Card):**
   - Track each dealt card's visibility (`DOWN` vs. `UP`) per seat in Razz state.
   - Update `TableMapper` solely for `RAZZ` so `UP` cards are serialized to all observers, while `DOWN` cards and folded hands remain masked until showdown.

3. **Ante + Bring-In & Fixed-Limit Betting:**
   - Collect antes via `postAntes` before 3rd Street deal.
   - Compute 3rd Street bring-in using highest exposed rank (`A` high for bring-in) with suit tie-break (`S > H > D > C`).
   - Enforce Fixed Limit bet/raise sizes (`smallBet` on 3rd/4th, `bigBet` on 5th/6th/7th) and optional completion of the bring-in to a full small bet.

4. **7th Street Deck Exhaustion Guard (8-Player Stud Edge Case):**
   - Standard 7-Card Stud Razz is max `8` players (`8 × 7 = 56 > 52`). If `7` or `8` active players reach 7th Street and `deck` runs short, standard Stud rules deal a single shared **community 7th Street card** face-up. Enforce `maxPlayers <= 8` (or `<= 7` to avoid community 7th street) and implement the community-card fallback if `8` players are allowed.

5. **Frontend & Bot Compatibility:**
   - Update frontend Razz seat card renderer to distinguish face-up vs. face-down opponent cards cleanly without altering the other 4 variant builds.
   - Update `BotBrain` Razz evaluation to read visible opponent up-cards + own 7-card lowball potential only after rules compliance is verified.
