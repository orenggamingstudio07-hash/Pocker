# Five-Card Draw Edge Case Report

**Project Path:** `E:\Pocker`  
**Audited Code:** `E:\Pocker\backend\src\main\java\com\poker\game\engine\TexasHoldemEngine.java` (`applyDraw`, lines 449–466)  
**Audit Test:** `E:\Pocker\backend\src\test\java\com\poker\game\engine\StandardPokerRulesAuditTest.java`

---

## 1. Current Draw Mechanics

In `TexasHoldemEngine.applyDraw` (lines 449–466):
1. The active player (`actor`) discards `0` to `5` cards into a local list `removed`.
2. For each replacement card needed:
   - If `deck.remainingCards() == 0`, it reshuffles `discardPile` (other players' previously discarded cards) into `deck`.
   - **Fallback (lines 457–460):** If `deck.remainingCards() == 0` is *still* true (meaning both `deck` and `discardPile` are empty), it shuffles `removed` (the active player's **own** discarded cards from this draw) back into `deck` and deals from it.

---

## 2. Deterministic Edge-Case Analysis

### Case A: 2–6 Player Tables (`PASS`)
- Maximum initial cards dealt: `6 players × 5 cards = 30 cards`.
- Remaining stub in `deck`: `52 - 30 = 22 cards`.
- Since any single player can draw at most `5` cards, `deck + discardPile` (other players' discards) always holds at least `22` cards before `removed` would ever be needed.
- **Verified:** `StandardPokerRulesAuditTest` includes a deterministic 6-player test where all 6 players draw the maximum `5` cards (`30` total replacements), forcing a `discardPile` reshuffle while asserting **zero self-discards** returned to any player and **zero duplicate cards** across all hands, deck, and discards. Result: **PASS**.

### Case B: 8–10 Player Tables / Extreme Deck Exhaustion (`FAIL`)
- `CreateTableRequest` allows `maxPlayers` up to `10`.
- At `10` players × `5` cards = `50` initial cards dealt, only `2` cards remain in `deck`.
- **Scenario:**
  - Player 1 (first to draw) discards `5` cards and requests `5` replacements.
  - `deck` provides `2` cards, then `deck.remainingCards() == 0` and `discardPile` is **empty** (no prior player has discarded yet).
  - Lines 457–460 trigger: Player 1's own `removed` cards are shuffled into `deck` and dealt back to Player 1.
- **Rule Violation:** Under standard Five-Card Draw rules, a player must **never** receive their own discarded cards back on the same draw, even when the stub is exhausted.

---

## 3. Recommended Remediation (For Post-Gate Implementation)

1. **Cap Five-Card Draw `maxPlayers` at `6` (or `7`):** Standard Five-Card Draw is played 2–6 handed so `6 × 5 = 30` dealt leaves `22` cards in the stub, guaranteeing `deck + other players' discards` always satisfies any draw without touching `removed`.
2. **Enforce Burn/Exclusion Guard in `applyDraw`:** Never push `removed` into `deck` before drawing replacements for `actor`. Only add `removed` to `discardPile` *after* `actor` has finished drawing from `deck` (and if `deck` runs out while `discardPile` is non-empty, reshuffle `discardPile` excluding `removed`).
3. **Explicit Exhaustion Handling:** If a table configuration ever allows `> 6` players and `deck + discardPile` is genuinely exhausted mid-draw, cap replacement count or throw/prevent `> 6` seat creation for `FIVE_CARD_DRAW` at table creation time.
