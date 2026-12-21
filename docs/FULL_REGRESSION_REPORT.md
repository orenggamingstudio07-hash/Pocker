# Full Regression Report

**Project Path:** `E:\Pocker`  
**Audit Test Added:** `E:\Pocker\backend\src\test\java\com\poker\game\engine\StandardPokerRulesAuditTest.java` (6 independent rule & edge-case tests; no production code modified)

---

## 1. Backend Non-Docker Unit, Engine, Variant, Evaluator, Bot, Wallet & WebSocket Suite

**Command:**
```powershell
.\mvnw.cmd test "-Dtest=StandardPokerRulesAuditTest,RuleAuthorityAuditTest,*Engine*Test,*Variant*Test,*Evaluator*Test,*Bot*Test,!*IntegrationTest,MatchmakingServiceTest,WalletControllerOperatorTest,OperationsWalletClient*Test,OperatorGameTypeTest,OperatorTransferServiceTest,*Stomp*Test,*WebSocket*Test,*Session*Test"
```

**Result:** **Tests run: 114, Failures: 0, Errors: 0, Skipped: 0** (`BUILD SUCCESS` in `7.936s`)

### Included Test Classes & Counts
- `StandardPokerRulesAuditTest`: 6
- `RuleAuthorityAuditTest`: 9
- `BotBrainTest`: 10
- `BotIdentityTest`: 1
- `FiveCardDrawEngineTest`: 4
- `OmahaEngineTest`: 2
- `PineappleEngineTest`: 3
- `RazzEngineTest`: 2
- `TexasHoldemEngineBettingTest`: 8
- `TexasHoldemEngineBlindsTest`: 4
- `TexasHoldemEngineDealingTest`: 3
- `TexasHoldemEngineFoldWinTest`: 2
- `TexasHoldemEngineLifecycleTest`: 3
- `TexasHoldemEngineSeatingTest`: 9
- `TexasHoldemEngineShowdownTest`: 2
- `TexasHoldemEngineSidePotTest`: 2
- `RazzEvaluatorTest`: 5
- `FiveCardDrawVariantTest`: 3
- `OmahaVariantTest`: 3
- `PineappleVariantTest`: 3
- `RazzVariantTest`: 3
- `TexasHoldemVariantTest`: 3
- `VariantsTest`: 2
- `MatchmakingServiceTest`: 3
- `OperationsWalletClientErrorMappingTest`: 5
- `OperationsWalletClientTest`: 1
- `OperatorGameTypeTest`: 2
- `OperatorTransferServiceTest`: 3
- `MultiInstanceVariantIsolationTest`: 4
- `WalletControllerOperatorTest`: 3
- `GameSessionEventListenerTest`: 1

---

## 2. Backend Docker / MongoDB Integration Suite (`NOT_VERIFIED`)

**Scope:** `40` integration tests extending `AbstractMongoTest` (including `BotFillIntegrationTest`, `TournamentGameplayIntegrationTest`, `TournamentPreparationIntegrationTest`, `TournamentRegistrationIntegrationTest`).  
**Result:** **40 Errors (`NOT_VERIFIED`)** — Docker daemon is not running in this environment for Testcontainers.

---

## 3. Frontend Lint, Unit Tests & Production Builds

| Check | Command | Result |
|---|---|---|
| **Lint (`oxlint`)** | `npm --prefix "E:\Pocker\frontend" run lint` | **0 errors** (`41` pre-existing warnings) |
| **Unit Tests (`vitest run`)** | `npm --prefix "E:\Pocker\frontend" run test` | **21 test files passed, 83 tests passed** |
| **Production Variant Builds** | `npm --prefix "E:\Pocker" run build:apps` | **All 5 variant builds passed** (`build:holdem` `746ms`, `build:omaha` `725ms`, `build:pineapple` `1.00s`, `build:five-card` `802ms`, `build:razz` `876ms`) |
