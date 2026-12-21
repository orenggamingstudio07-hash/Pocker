# Wallet & Settlement Verification Report

**Project Path:** `E:\Pocker`  
**Status:** `PASS` (Unit & Durable Mocked Suite) | `NOT_VERIFIED` (`WalletServiceTest` Mongo Testcontainers)

---

## 1. Verified Settlement Contracts

- **Uncalled Bet Refund Isolation:** `PotManager.analyzePots` separates `max1 - max2` uncalled excess from `contestedPots` (`min(contribution, max2)`), ensuring genuine uncalled bets are refunded unraked while matched/contested pots (including 2+ matched side pots after a fold) are raked at `WALLET_RAKE_RATE = 0.15`.
- **Chip Conservation:** Verified across `UncalledBetRakeCorrectionTest` (`1,400`, `2,400`, `2,000`, `1,800` chip hands) and `RazzStandardComplianceTest` (`2,000`, `7,000` chip hands).
- **Idempotent Treasury & Wallet Retries:** `TableServiceDurableSettlementTest` (`16/16` passed) verifies `RAKE_<tableId>_<handNumber>` treasury credits, rebuy retry idempotency, expired operator session guards, and JVM restart stack restoration.
- **Operator & Error Mapping:** `WalletControllerOperatorTest` (`3/3`), `OperationsWalletClientTest` (`1/1`), `OperationsWalletClientErrorMappingTest` (`5/5`), `OperatorGameTypeTest` (`2/2`), `OperatorTransferServiceTest` (`3/3`) all passed.
- **Tournament Isolation:** `TableService.settleHandTreasury` skips tournament tables (`if (table.isTournament()) return;`).
