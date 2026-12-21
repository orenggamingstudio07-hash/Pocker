# Phase 2 — Five-Card Draw Correction Report

**Project Path:** `E:\Pocker`  
**Git Checkpoint:** Tag `phase2-five-card-draw-complete`  
**Status:** `PASS`

---

## 1. Root Cause Fixed

1. **Table Capacity (`maxPlayers`):** `CreateTableRequest`, `TableService`, `MatchmakingService`, `BotService`, and `DefaultTournamentService` previously permitted up to `10` players on `FIVE_CARD_DRAW` tables (`10 × 5 = 50` initial cards dealt, leaving only `2` cards in `deck`).
2. **Self-Discard Leakage (`TexasHoldemEngine.applyDraw`):** When `deck.remainingCards() == 0` and `discardPile.isEmpty()`, `applyDraw` previously shuffled `removed` (the active player's own discarded cards) back into `deck` and dealt them to the same player.

---

## 2. Changes Implemented

- **`PokerVariant.java` & `FiveCardDrawVariant.java`:** Added `default int maxPlayers() { return 10; }` on `PokerVariant` and overrode `maxPlayers() { return 6; }` in `FiveCardDrawVariant` (other variants remain at `10`).
- **`TableService.java` (`prepareTable`):** Enforces `2 <= maxPlayers <= pokerVariant.maxPlayers()` and defaults to `Math.min(tableProperties.getMaxPlayers(), pokerVariant.maxPlayers())`.
- **`MatchmakingService.java` (`config`):** Rejects `maxPlayers > variant.maxPlayers()` with `InvalidGameActionException`.
- **`BotService.java` (`fillAndMaybeStart`):** Caps bot filling at `Math.min(table.getMaxPlayers(), Variants.create(table.getVariant()).maxPlayers())`.
- **`DefaultTournamentService.java` (`create`):** Rejects `seatsPerTable > pokerVariant.maxPlayers()`.
- **`TexasHoldemEngine.java` (`applyDraw`):**
  - Validates `deck.remainingCards() + discardPile.size() >= indices.size()` **before** removing any cards from `actor` (atomic draw transition).
  - Reshuffles `discardPile` when `deck.remainingCards() == 0`.
  - Adds `actor`'s `removed` cards to `discardPile` **only after** `actor` finishes drawing replacements, guaranteeing `actor` never receives their own discards.
- **Safe Migration Policy for Persisted Tables:** Existing persisted `FIVE_CARD_DRAW` tables with `maxPlayers > 6` are not deleted, active players are not ejected, and wallet balances are untouched; `BotService` caps bot fill at `6` seats and new `> 6` seat creation is rejected.

---

## 3. Verification

- Added [FiveCardDrawCorrectionTest.java](file:///E:/Pocker/backend/src/test/java/com/poker/game/engine/FiveCardDrawCorrectionTest.java) (`9` tests):
  - `FiveCardDrawVariant.maxPlayers() == 6` vs `TexasHoldemVariant.maxPlayers() == 10`.
  - `2P` through `6P` tables with `0`-card stand-pat and `5`-card draws, zero self-discards, zero duplicates, `52`-card conservation.
  - Legacy `10P` extreme deck exhaustion fails atomically without mutating hand or returning own discards.
  - `MatchmakingService` and `DefaultTournamentService` reject `7–10` players for `FIVE_CARD_DRAW`.
  - `TexasHoldemEngine.Snapshot` save/restore preserves draw progress and card conservation.
- **Test Run:** `FiveCardDrawCorrectionTest`, `FiveCardDrawEngineTest`, `FiveCardDrawVariantTest`, `StandardPokerRulesAuditTest`, `MatchmakingServiceTest`, `TournamentServiceTest`, `TexasHoldemEngine*Test` -> **61 run, 0 failures, 0 errors, 0 skipped**.
