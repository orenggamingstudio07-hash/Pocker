# Royal Poker — Standard Poker Rules Audit

**Project Path:** `E:\Pocker`  
**Audit Mode:** Independent Rules Compliance Audit (Read-Only Assessment + Non-Production Audit Tests)  
**Execution Gate Status:** **STOPPED AT REVIEW GATE** — Zero production gameplay files modified.

---

## 1. Executive Summary

An independent rules compliance audit was conducted across all five poker variants (`TEXAS_HOLDEM`, `OMAHA`, `PINEAPPLE`, `FIVE_CARD_DRAW`, `RAZZ`) and the shared game engine, pot manager, turn manager, and hand evaluator in `E:\Pocker`.

### Headline Findings

| Variant / Subsystem | Overall Classification | Summary |
|---|---|---|
| **Texas Hold'em** (`TEXAS_HOLDEM`) | `PASS` | Fully compliant with standard No-Limit Texas Hold'em rules (dealing, blinds, heads-up order, 4 betting rounds, min-raise, short all-in non-reopening, side pots, odd-chip distribution, 0/1/2 hole card evaluation). |
| **Omaha** (`OMAHA`) | `CUSTOM_VARIATION` (`PASS` as No-Limit Omaha) | Strict 4 hole cards + 5 community cards, exact 2-hole + 3-board (60-combo) evaluation via `HandEvaluator.evaluateOmaha`. Currently uses No-Limit betting (no pot-sized raise cap in `legalActions()`), so it **must not** be labeled Pot-Limit Omaha (PLO) without adding a pot-limit cap. |
| **Pineapple** (`PINEAPPLE`) | `CUSTOM_VARIATION` (`PASS` as documented) | Pre-flop discard variation: 3 hole cards dealt, mandatory 1-card discard in `DISCARD` phase before `PRE_FLOP` betting, betting blocked until discards complete, discarded cards cannot return. |
| **Five-Card Draw** (`FIVE_CARD_DRAW`) | `FAIL` (Extreme Deck Exhaustion) | Standard 5-card deal, initial betting, single `0..5` draw, final betting pass on `2–6` player tables. **Fails** on extreme deck exhaustion (e.g., `8–10` player tables where `maxPlayers` up to `10` in `CreateTableRequest`): `TexasHoldemEngine.applyDraw` fallback (lines 457–460) can shuffle the active player's **own** `removed` cards back into `deck` when `deck.remainingCards() == 0 && discardPile.isEmpty()`. |
| **Razz** (`RAZZ`) | `FAIL` (Structure) / `PASS` (Evaluator) | `HandEvaluator.evaluateRazz` accurately implements Ace-to-Five lowball (ignores straights/flushes, no 8-or-better qualifier, handles `< 5` distinct ranks and paired hands). However, game structure is a custom all-private SB/BB No-Limit lowball variant rather than standard 7-Card Stud Razz (lacks ante, 2-down+1-up 3rd street, exposed-card bring-in with suit tie-break, exposed 4th/5th/6th street up-cards, exposed low-board action order, Fixed Limit small/big bets, and `TableMapper` up-card visibility). |
| **Shared Engine & Settlement** | `PASS` (with 1 Rake Edge-Case Finding) | Card conservation (`52` unique cards), chip conservation, legal actions, short all-in reopening (`reopenForUnmatchedOnly`), side pots, odd-chip allocation, and `rakeRate = 0.15` verified. **Finding:** `TexasHoldemEngine.deductRake` (lines 883–918) operates on `rawPayouts` returned by `PotManager.distributePot`; if a single-eligible `SidePot` returns an uncalled bet excess, `deductRake` currently includes that uncalled excess in `totalPot`. |
| **Docker/Mongo Integration Suite** | `NOT_VERIFIED` | `40` `*IntegrationTest` tests extending `AbstractMongoTest` errored in this environment because the Docker daemon is not running for Testcontainers. |

---

## 2. Variant-by-Variant Audit Details

### 2.1 Texas Hold'em (`TEXAS_HOLDEM`) — `PASS`
- **Source Files:** `TexasHoldemVariant.java`, `TexasHoldemEngine.java`, `TurnManager.java`, `PotManager.java`, `HandEvaluator.java`
- **Verified Rules:**
  - 2 private hole cards + 5 community cards (`3` flop, `1` turn, `1` river) with burn card before community cards.
  - 4 betting rounds (`PRE_FLOP`, `FLOP`, `TURN`, `RIVER`).
  - Best 5-card hand from 7 cards using 0, 1, or 2 hole cards (`HandEvaluator.evaluate` / `evaluateFive`). Verified by `StandardPokerRulesAuditTest` (0-hole board Royal Flush tie).
  - Heads-up (2P) blinds and action order: Dealer/Button posts Small Blind and acts first pre-flop (`TurnManager.firstToActPreFlop`); Big Blind acts first post-flop (`TurnManager.firstToActPostFlop`).
  - Minimum raise increments and short all-in non-reopening (`TexasHoldemEngine.putRaise`, `reopenForUnmatchedOnly`).
  - Side pots and odd-chip allocation clockwise from left of dealer (`PotManager.calculateSidePots`, `PotManager.distributePot`, `PotManager.split`).

### 2.2 Omaha (`OMAHA`) — `CUSTOM_VARIATION` (`PASS` as No-Limit Omaha)
- **Source Files:** `OmahaVariant.java`, `HandEvaluator.java` (`evaluateOmaha`), `TexasHoldemEngine.java`
- **Verified Rules:**
  - 4 private hole cards + 5 community cards.
  - Strictly uses **exactly 2 hole cards + 3 community cards** (`60` combinations in `HandEvaluator.evaluateOmaha`).
  - Board-only flushes/straights/full houses cannot be claimed unless supported by 2 matching hole cards (verified in `StandardPokerRulesAuditTest`).
- **Betting Structure Finding:**
  - Currently uses **No-Limit** betting (`legalActions()` imposes no pot-sized raise cap).
  - **Rule Classification:** `CUSTOM_VARIATION` (No-Limit Omaha). **Do not label as Pot-Limit Omaha (PLO)** unless maximum pot-sized raise enforcement is implemented.

### 2.3 Pineapple (`PINEAPPLE`) — `CUSTOM_VARIATION` (`PASS` as documented)
- **Source Files:** `PineappleVariant.java`, `TexasHoldemEngine.java` (`applyDiscard`)
- **Verified Rules:**
  - 3 initial private hole cards dealt.
  - Mandatory 1-card discard in `DISCARD` phase prior to `PRE_FLOP` betting.
  - Betting actions are rejected during `DISCARD` until all required discards complete (`StandardPokerRulesAuditTest`).
  - Discarded card is removed from the player's hand and cannot return to the same hand.
  - Preserved as documented pre-flop discard Pineapple (not converted to Crazy Pineapple).

### 2.4 Five-Card Draw (`FIVE_CARD_DRAW`) — `FAIL` (Extreme Deck Exhaustion Edge Case)
- **Source Files:** `FiveCardDrawVariant.java`, `TexasHoldemEngine.java` (`applyDraw`, lines 449–466)
- **Verified Rules (`PASS` on 2–6P):**
  - 5 initial private hole cards, initial betting round, single draw phase (`0..5` replacement cards), final betting round.
  - On `2–6` player tables (maximum `30` initial cards dealt, `22` remaining in stub), `deck + other players' discards` always covers any single player's `0..5` draw without self-discards or duplicates (`StandardPokerRulesAuditTest` 6-player max-5-card draw test passes).
- **Defect (`FAIL` on 8–10P Extreme Exhaustion):**
  - `CreateTableRequest` allows `maxPlayers` up to `10`. At `10` players × `5` cards = `50` cards dealt (`2` cards left in `deck`).
  - In `TexasHoldemEngine.applyDraw` (lines 457–460), if `deck.remainingCards() == 0 && discardPile.isEmpty()`, the fallback shuffles `removed` (the active player's **own** discarded cards) back into `deck` and deals them to `actor`.
  - See `FIVE_CARD_DRAW_EDGE_CASE_REPORT.md` for full analysis and remediation options.

### 2.5 Razz (`RAZZ`) — `FAIL` (Standard 7-Card Stud Structure) / `PASS` (Evaluator)
- **Source Files:** `RazzVariant.java`, `HandEvaluator.java` (`evaluateRazz`, `evaluateRazzFive`), `TexasHoldemEngine.java`, `TableMapper`
- **Evaluator (`PASS`):**
  - `HandEvaluator.evaluateRazz` correctly evaluates Ace-to-Five lowball, ignores straights and flushes, enforces no 8-or-better qualifier, handles `< 5` distinct ranks and paired hands, and resolves wheel (`A-2-3-4-5`) vs `6`-low and ties (`RazzEvaluatorTest` + `StandardPokerRulesAuditTest`).
- **Structure (`FAIL` vs Standard 7-Card Stud Razz):**
  - Currently uses shared SB/BB blinds, all-private `3+4` dealing, No-Limit betting, dealer-clockwise action order, and full opponent hole-card masking in `TableMapper`.
  - Standard Razz requires: Ante-based entry, 3rd Street (`2` down + `1` up), highest exposed card posts Bring-in (with suit tie-break), 4th/5th/6th Streets (`1` up each), 7th Street (`1` down), exposed low-board action order from 4th Street onward, 5 betting rounds, Fixed Limit small-bet/big-bet structure, and frontend visibility of exposed up-cards while protecting down/folded cards.
  - See `RAZZ_STANDARD_RULES_MIGRATION_PLAN.md` for the isolated migration plan.

---

## 3. Risks & Execution Gate

1. **Razz Migration Risk:** Modifying `TexasHoldemEngine` and `TableMapper` directly for Stud streets, up-cards, bring-in, and Fixed Limit risks regressing Hold'em, Omaha, Pineapple, and Five-Card Draw. An isolated Stud/Razz street & visibility path is required.
2. **Rake on Uncalled Side-Pot Excess:** `deductRake` operating on `rawPayouts` from `distributePot` can rake an uncalled single-eligible `SidePot` excess; should be reviewed before modifying settlement logic.
3. **Docker/Mongo Integration Gap:** `40` integration tests (`BotFillIntegrationTest`, `Tournament*IntegrationTest`) could not be verified without a running Docker daemon.

**Review Gate:** Awaiting manual review and approval of these audit reports before making any production gameplay changes (Razz, Five-Card Draw, or shared betting/rake) or starting the Advanced Bot AI upgrade.
