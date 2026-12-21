# Phase 3 — Uncalled Bet & Rake Settlement Correction Report

**Project Path:** `E:\Pocker`  
**Git Checkpoint:** Tag `phase3-uncalled-rake-complete`  
**Status:** `PASS`

---

## 1. Before vs. After Settlement Behavior

### Before
- `TexasHoldemEngine.showdown()` passed `potManager.calculateSidePots(...)` directly to `distributePot` and `deductRake`, and `winByFold()` passed `potManager.awardEntirePot(...)` directly to `deductRake`.
- Any uncalled excess (e.g., Player A betting `1,000` when Player B only contributed `400`) was included in `rawPayouts` and taxed by `deductRake` at `15%`.

### After
- Added `PotManager.analyzePots(Iterable<PlayerState>)` returning `PotBreakdown(List<SidePot> contestedPots, Payout uncalledRefund, int contestedTotal)`.
- **Explicit Separation:**
  1. **Uncalled Bet Refund:** `max1 - max2` (where `max1 > max2` across all contributors including folded players) is refunded directly and unraked to its original contributor (`UNCALLED_BET_REFUND` event).
  2. **Matched / Contested Pots:** Computed over `min(player.handContribution, max2)`, ensuring every pot layer has `>= 2` matched contributors. Single-eligible side pots where `>= 2` players matched before one folded remain **contested and rake-eligible** (not misclassified as uncalled).
  3. **Platform Rake (`WALLET_RAKE_RATE = 0.15`):** `deductRake` operates **solely** on `rawContestedPayouts`, preserving `Math.floor(totalPot * rakeRate)` and split-pot odd-chip rules.
  4. **Recorded Payouts & Treasury:** `state.setPayouts(...)` records combined chips returned per player, `state.setRakeAmount(...)` records only contested-pot rake, and `TableService.settleHandTreasury` preserves idempotent `RAKE_<tableId>_<handNumber>` settlement and tournament isolation (`if (table.isTournament()) return;`).

---

## 2. Example Regression Scenario Verified

- **Inputs:** Player A contributes `1,000`, Player B contributes `400`, `rakeRate = 0.15`.
- **Measured Results (both winners tested):**
  - Uncalled refund to Player A: `600`
  - Contested pot: `800`
  - Platform rake (`15%` of `800`): `120`
  - Contested winner payout: `680`
  - Total chips conserved (`stacks + rake`): `1,400`

---

## 3. Verification

- Added [UncalledBetRakeCorrectionTest.java](file:///E:/Pocker/backend/src/test/java/com/poker/game/engine/UncalledBetRakeCorrectionTest.java) (`5` tests: both winners of `1,000 vs 400`, single-eligible contested side pot after fold, uncalled excess following fold, split pot + zero-rake config).
- **Test Run:** `UncalledBetRakeCorrectionTest`, `TableServiceDurableSettlementTest` (16 durable/restart/wallet-idempotency tests), `TexasHoldemEngine*Test`, `StandardPokerRulesAuditTest` -> **60 run, 0 failures, 0 errors, 0 skipped**.
