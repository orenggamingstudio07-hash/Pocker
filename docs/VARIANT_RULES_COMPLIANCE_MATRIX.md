# Variant Rules Compliance Matrix

**Project Path:** `E:\Pocker`  
**Classifications:** `PASS` | `FAIL` | `CUSTOM_VARIATION` | `NOT_VERIFIED`

---

## 1. Texas Hold'em (`TEXAS_HOLDEM`)

| Rule Area | Standard Rule | Current Implementation / Source | Status |
|---|---|---|---|
| Hole & Community Cards | 2 private cards, 5 community cards (3+1+1) | `TexasHoldemVariant.java`, `TexasHoldemEngine.java` | `PASS` |
| Betting Rounds | 4 rounds (`PRE_FLOP`, `FLOP`, `TURN`, `RIVER`) | `TexasHoldemVariant.java`, `advanceFromCompletedRound` | `PASS` |
| Showdown Evaluation | Best 5 of 7 using 0, 1, or 2 hole cards | `HandEvaluator.evaluate`, `StandardPokerRulesAuditTest` | `PASS` |
| Heads-Up Blinds & Order | Dealer = SB acts first pre-flop; BB acts first post-flop | `TurnManager.firstToActPreFlop`, `firstToActPostFlop` | `PASS` |
| Min-Raise & Short All-In | Min-raise enforced; short all-in does not reopen betting | `TexasHoldemEngine.putRaise`, `reopenForUnmatchedOnly` | `PASS` |
| Side Pots & Split Pots | Eligible side pots + odd-chip clockwise from left of dealer | `PotManager.calculateSidePots`, `distributePot`, `split` | `PASS` |

---

## 2. Omaha (`OMAHA`)

| Rule Area | Standard Rule | Current Implementation / Source | Status |
|---|---|---|---|
| Hole & Community Cards | 4 private cards, 5 community cards | `OmahaVariant.java`, `TexasHoldemEngine.java` | `PASS` |
| Showdown Evaluation | Strictly 2 hole cards + 3 community cards (60 combos) | `HandEvaluator.evaluateOmaha`, `OmahaEngineTest` | `PASS` |
| Board-Only / Flush Edge Cases | Board-only flush/straight/full house cannot win without 2 matching hole cards | `HandEvaluator.evaluateOmaha`, `StandardPokerRulesAuditTest` | `PASS` |
| Betting Limit Structure | Pot-Limit Omaha (PLO) caps raise at pot size; No-Limit has no cap | `TexasHoldemEngine` (`legalActions()` has no pot-size cap — No-Limit Omaha) | `CUSTOM_VARIATION` |

> **Labeling Rule:** Do not label the current game as **Pot-Limit Omaha (PLO)** unless maximum pot-sized raise enforcement is added.

---

## 3. Pineapple (`PINEAPPLE`)

| Rule Area | Standard / Documented Rule | Current Implementation / Source | Status |
|---|---|---|---|
| Initial Deal | 3 private hole cards | `PineappleVariant.java` | `PASS` |
| Mandatory Discard | Exactly 1 mandatory discard before pre-flop betting (`DISCARD` phase) | `PineappleVariant.java`, `TexasHoldemEngine.applyDiscard` | `CUSTOM_VARIATION` |
| Pre-Discard Betting Block | No betting allowed until required discards complete | `TexasHoldemEngine`, `StandardPokerRulesAuditTest` | `PASS` |
| Discard Isolation | Discarded card cannot return to the same hand | `TexasHoldemEngine.applyDiscard` | `PASS` |
| Timeout & Disconnect | Handled via shared turn/disconnect timer infrastructure | `TexasHoldemEngine`, `PineappleEngineTest` | `PASS` |

---

## 4. Five-Card Draw (`FIVE_CARD_DRAW`)

| Rule Area | Standard Rule | Current Implementation / Source | Status |
|---|---|---|---|
| Initial Deal & Betting | 5 private cards, initial betting round | `FiveCardDrawVariant.java`, `FiveCardDrawEngineTest` | `PASS` |
| Draw & Final Betting | Single draw phase (`0..5` cards), final betting round | `FiveCardDrawVariant.java`, `TexasHoldemEngine.applyDraw` | `PASS` |
| 6-Player Max Draw | 6 players drawing up to 5 cards (`<= 30` dealt) | `StandardPokerRulesAuditTest` (no self-discards, no duplicates) | `PASS` |
| Extreme Deck Exhaustion (`8–10P`) | Active player's own discards must never be dealt back to them | `TexasHoldemEngine.applyDraw` lines 457–460 shuffle `removed` back into `deck` when `deck` & `discardPile` are empty | `FAIL` |

---

## 5. Razz (`RAZZ`)

| Rule Area | Standard 7-Card Stud Razz Rule | Current Implementation / Source | Status |
|---|---|---|---|
| Lowball Hand Evaluation | Ace-to-Five lowball, straights/flushes ignored, no 8-or-better qualifier | `HandEvaluator.evaluateRazz`, `evaluateRazzFive`, `RazzEvaluatorTest` | `PASS` |
| `< 5` Distinct Ranks & Ties | Correct paired-hand comparison and split pots | `HandEvaluator.evaluateRazz`, `StandardPokerRulesAuditTest` | `PASS` |
| Entry & Blinds | Ante-based entry + highest exposed card Bring-in (suit tie-break) | Currently uses SB/BB (`postBlinds`, `assignBlinds`) | `FAIL` |
| Street Dealing | 3rd: 2 down + 1 up; 4th/5th/6th: 1 up; 7th: 1 down (5 betting rounds) | Currently deals all-private `3+4` cards | `FAIL` |
| Action Order | 3rd: bring-in then clockwise; 4th–7th: lowest exposed board acts first | Currently uses dealer-clockwise order (`TurnManager`) | `FAIL` |
| Betting Structure | Fixed Limit (small bet 3rd/4th, big bet 5th/6th/7th) | Currently uses No-Limit betting | `FAIL` |
| Frontend Card Visibility | Opponent up-cards visible; down-cards & folded cards hidden | `TableMapper` hides all opponent hole cards | `FAIL` |

---

## 6. Shared Engine & Environment

| Area | Status | Notes |
|---|---|---|
| Card & Chip Conservation | `PASS` | `Deck` 52-card uniqueness + `PotManager` chip conservation verified |
| Short All-In & Side Pots | `PASS` | `reopenForUnmatchedOnly` & `PotManager.calculateSidePots` verified |
| Rake on Uncalled Side-Pot Excess | `FAIL` | `deductRake` (`TexasHoldemEngine` lines 883–918) operates on `rawPayouts` from `distributePot`, which can include single-eligible `SidePot` uncalled excess |
| Docker/Mongo Integration Tests | `NOT_VERIFIED` | 40 `*IntegrationTest` cases errored (Docker daemon not running) |
