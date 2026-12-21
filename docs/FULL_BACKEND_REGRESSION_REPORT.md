# Full Backend Regression Report

**Project Path:** `E:\Pocker`

---

## 1. Non-Docker Backend Test Suite (`PASS`)

**Command:**
```powershell
.\mvnw.cmd test "-Dtest=!*IntegrationTest,!PokerBackendApplicationTests,!CrossBackendCompatibilityTest,!WalletServiceTest"
```

**Result:** **Tests run: 251, Failures: 0, Errors: 0, Skipped: 0** (`BUILD SUCCESS` in `13.763s`)

### Coverage Summary
- **Engine & Rules Corrections:** `StandardPokerRulesAuditTest` (6), `RuleAuthorityAuditTest` (9), `FiveCardDrawCorrectionTest` (9), `UncalledBetRakeCorrectionTest` (5), `RazzStandardComplianceTest` (4), `FiveCardDrawEngineTest` (4), `OmahaEngineTest` (2), `PineappleEngineTest` (3), `RazzEngineTest` (2), `TexasHoldemEngine*Test` (32).
- **Variants & Evaluators:** `TexasHoldemVariantTest` (3), `OmahaVariantTest` (3), `PineappleVariantTest` (3), `FiveCardDrawVariantTest` (3), `RazzVariantTest` (3), `VariantsTest` (2), `RazzEvaluatorTest` (5).
- **Bots, Matchmaking & Isolation:** `BotBrainTest` (10), `BotIdentityTest` (1), `MatchmakingServiceTest` (3), `MultiInstanceVariantIsolationTest` (4).
- **Settlement, Wallet, Operator & WebSocket:** `TableServiceDurableSettlementTest` (16), `WalletControllerOperatorTest` (3), `OperationsWalletClientTest` (1), `OperationsWalletClientErrorMappingTest` (5), `OperatorGameTypeTest` (2), `OperatorTransferServiceTest` (3), `GameSessionEventListenerTest` (1), `TournamentSchemaTest` (4), `TournamentServiceTest` (3), plus controller/security/rate-limit unit tests.

---

## 2. Docker / MongoDB Testcontainers Suite (`NOT_VERIFIED`)

**Blocker:** `com.docker.service` is `Stopped` in this environment (`//./pipe/dockerDesktopLinuxEngine` unavailable without elevated service start).  
**Affected Tests:** `*IntegrationTest` (`40` cases extending `AbstractMongoTest`), `PokerBackendApplicationTests`, `CrossBackendCompatibilityTest`, `WalletServiceTest`.  
**Status:** **`NOT_VERIFIED`** — must be run in an environment with Docker running before production deployment.
