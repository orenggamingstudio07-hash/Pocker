# Shared Engine & Settlement Verification Report

**Project Path:** `E:\Pocker`  
**Audited Files:** `TexasHoldemEngine.java`, `TurnManager.java`, `PotManager.java`, `HandEvaluator.java`

---

## 1. Verification Summary

| Mechanism | Status | Verification Details |
|---|---|---|
| **Card Conservation** | `PASS` | `Deck` creates 52 unique cards; verified in `StandardPokerRulesAuditTest` across full deals. (Note: `Card.parse` expects 2-char codes like `TS`/`TH`, not `10S`/`10H`.) |
| **Chip Conservation** | `PASS` | Total chips across player stacks + pot + rake remain conserved across blinds, antes, calls, raises, side pots, and payouts. |
| **Legal Action Validation** | `PASS` | Turn order, check/call/bet/raise/fold legality, and `DISCARD`-phase betting block enforced by `TexasHoldemEngine` and `TurnManager`. |
| **Minimum Raise & Short All-In** | `PASS` | `putRaise` and `reopenForUnmatchedOnly` ensure a full raise reopens betting while a short all-in does not reopen betting for players who have already acted. |
| **Side-Pot Construction & Eligibility** | `PASS` | `PotManager.calculateSidePots` and `distributePot` accurately slice contributions by all-in tiers and restrict each side pot to non-folded eligible contributors. |
| **Odd-Chip Allocation** | `PASS` | `PotManager.split` distributes odd chips clockwise starting from the seat immediately left of the dealer button. |
| **Rake Configuration (`rakeRate = 0.15`)** | `PASS` (Config) / `FAIL` (Uncalled Excess Edge Case) | `rakeRate` (`0.15`) is preserved untouched. However, `TexasHoldemEngine.deductRake` (lines 883–918) computes `int totalRake = (int) Math.floor(totalPot * rakeRate);` over `rawPayouts` returned by `PotManager.distributePot`. If a single-eligible `SidePot` returns an uncalled bet excess as a payout, `deductRake` currently includes that uncalled excess in `totalPot`. |
| **Wallet Debit/Credit & Operator Integration** | `PASS` | `WalletControllerOperatorTest` (3), `OperationsWalletClientTest` (1), `OperationsWalletClientErrorMappingTest` (5), `OperatorGameTypeTest` (2), `OperatorTransferServiceTest` (3) all passed. |
| **Variant-Wise JVM Isolation** | `PASS` | `MultiInstanceVariantIsolationTest` (4) passed. |
| **Reconnect / Timeout / WebSockets** | `PASS` (Unit) / `NOT_VERIFIED` (Docker Integration) | `GameSessionEventListenerTest` (1) and engine lifecycle tests passed; full Mongo/Testcontainers integration tests (`*IntegrationTest`) could not run without Docker. |

---

## 2. Recommended Action on Rake Edge Case

Before modifying settlement behavior:
- Confirm whether single-eligible `SidePot` uncalled excess should be refunded **prior** to `deductRake` (standard poker "no rake on uncalled bets") so `deductRake` only taxes contested pot amounts.
- Keep `rakeRate = 0.15` unchanged.
