# Advanced Bot AI Readiness Report

**Project Path:** `E:\Pocker`  
**Status:** **READY FOR REVIEW GATE** (Do not start Advanced Bot AI until approved)

---

## 1. Readiness Assessment

| Prerequisite | Status | Notes |
|---|---|---|
| **Standard Poker Rules Compliance** | `PASS` | Hold'em, No-Limit Omaha, Pre-Flop Discard Pineapple, 6P Five-Card Draw, and Standard 7-Card Stud Razz all pass unit & engine verification. |
| **Fairness & Hidden-Information Isolation** | `PASS` | `SecureRandom` deck shuffling intact; `TableMapper` enforces per-card visibility; `BotBrain` has zero access to opponent down-cards or future deck cards. |
| **Settlement & Rake Integrity** | `PASS` | Uncalled bet refunds excluded from rake; `WALLET_RAKE_RATE = 0.15` preserved; chip & card conservation verified. |
| **Docker / MongoDB Integration** | `NOT_VERIFIED` | Requires Docker daemon (`com.docker.service`) to run `AbstractMongoTest` integration tests. |

## 2. Guidance for Upcoming Bot AI Upgrade

- **Razz Bot Strategy:** Bots can now legally inspect opponent `exposedHoleCards()` (3rd–6th street up-cards) in addition to their own 7-card lowball potential and Fixed-Limit pot odds.
- **No-Limit vs. Fixed-Limit Awareness:** `BotBrain` should respect `LegalActions` exact Fixed-Limit sizing in Razz (`minBetOrRaiseTo == maxBetOrRaiseTo`) and No-Limit sizing in Hold'em, Omaha, Pineapple, and Five-Card Draw.
