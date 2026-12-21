# Phase 01 — Baseline & Environment Recovery Report

**Project Path:** `E:\Pocker`  
**Git Checkpoint:** Commit `60130df` (`checkpoint: pre-rules-correction audit baseline`, tag `audit-baseline-phase1`)  
**Preserved Artifacts:**
- `docs/STANDARD_POKER_RULES_AUDIT.md`
- `docs/VARIANT_RULES_COMPLIANCE_MATRIX.md`
- `docs/FIVE_CARD_DRAW_EDGE_CASE_REPORT.md`
- `docs/RAZZ_STANDARD_RULES_MIGRATION_PLAN.md`
- `docs/SHARED_ENGINE_VERIFICATION_REPORT.md`
- `docs/FULL_REGRESSION_REPORT.md`
- `backend/src/test/java/com/poker/game/engine/StandardPokerRulesAuditTest.java`

---

## 1. Environment & Testcontainers Inspection

- **OS / Shell:** Windows PowerShell
- **Test Configuration:** `backend/src/test/resources/application-test.yml` (`app.tournament.auto-start-enabled: false`, `app.tournament.gameplay-enabled: false`)
- **Docker CLI:** `Docker version 29.1.3, build f52814d`
- **Docker Daemon / Service (`com.docker.service`):** `Stopped`. Attempted to launch `Docker Desktop.exe` and start `com.docker.service`; daemon failed to connect (`//./pipe/dockerDesktopLinuxEngine` unavailable without elevated service start).
- **Status of Docker/MongoDB Integration Suite:** **`NOT_VERIFIED`** (`40` `*IntegrationTest` cases extending `AbstractMongoTest` remain blocked until Docker daemon is available).

---

## 2. Recorded Pre-Correction Baseline

| Suite | Result | Details |
|---|---|---|
| **Backend Non-Docker Suite** | `PASS` (`114/114`) | `114` run, `0` failures, `0` errors, `0` skipped (`StandardPokerRulesAuditTest` `6/6` included). |
| **Backend Docker/Mongo Integration** | `NOT_VERIFIED` (`40` errors) | Blocked by stopped Docker daemon (`Testcontainers`). |
| **Frontend Lint (`oxlint`)** | `PASS` (`0` errors) | `0` errors, `41` pre-existing warnings. |
| **Frontend Unit Tests (`vitest`)** | `PASS` (`83/83`) | `21` test files passed, `83` tests passed. |
| **Frontend Production Builds (`build:apps`)** | `PASS` (`5/5`) | `holdem`, `omaha`, `pineapple`, `five-card`, `razz` all built cleanly. |
