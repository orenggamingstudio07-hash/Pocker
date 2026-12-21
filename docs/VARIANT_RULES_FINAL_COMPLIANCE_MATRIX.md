# Variant Rules Final Compliance Matrix

**Project Path:** `E:\Pocker`  
**Classifications:** `PASS` | `CUSTOM_VARIATION` (`PASS` as documented) | `NOT_VERIFIED`

| Variant / Area | Rule Scope | Status | Verification Reference |
|---|---|---|---|
| **Texas Hold'em** (`TEXAS_HOLDEM`) | 2 hole + 5 board, burn, 4 No-Limit rounds, 0/1/2 hole evaluation, HU blinds, min-raise, short all-in, side pots, odd-chip | `PASS` | `TexasHoldemEngine*Test`, `StandardPokerRulesAuditTest` |
| **Omaha** (`OMAHA`) | 4 hole + 5 board, strict 2+3 (60 combos), explicitly documented as **No-Limit Omaha** | `CUSTOM_VARIATION` (`PASS`) | `OmahaEngineTest`, `OmahaVariantTest`, `pokerVariants.ts`, `Royal_Poker_Variant_Rules.md` |
| **Pineapple** (`PINEAPPLE`) | 3 hole, mandatory 1-card discard **before** pre-flop betting (`DISCARD` phase), explicitly documented | `CUSTOM_VARIATION` (`PASS`) | `PineappleEngineTest`, `PineappleVariantTest`, `pokerVariants.ts`, `Royal_Poker_Variant_Rules.md` |
| **Five-Card Draw** (`FIVE_CARD_DRAW`) | 2–6 players max (`maxPlayers() = 6`), atomic draw, self-discard exclusion, no duplicates, card conservation | `PASS` | `FiveCardDrawCorrectionTest` (`9/9`), `FiveCardDrawEngineTest` (`4/4`) |
| **Razz** (`RAZZ`) | 7-Card Stud (Ante + Bring-in with `S>H>D>C`, 2 down + 1 up 3rd, 1 up 4th–6th, 1 down 7th, exposed low-board order, Fixed Limit small/big bets, 4-bet cap, Ace-to-Five lowball, per-card visibility, tournament disabled) | `PASS` | `RazzStandardComplianceTest` (`4/4`), `RazzEngineTest` (`2/2`), `RazzEvaluatorTest` (`5/5`) |
| **Uncalled Bets & Rake** | Uncalled excess refunded unraked; matched/contested pots (including 2+ matched side pots after fold) raked at `15%` | `PASS` | `UncalledBetRakeCorrectionTest` (`5/5`), `TableServiceDurableSettlementTest` (`16/16`) |
| **Docker / MongoDB Integration** | `*IntegrationTest`, `PokerBackendApplicationTests`, `CrossBackendCompatibilityTest`, `WalletServiceTest` | `NOT_VERIFIED` | Blocked: `com.docker.service` stopped / Docker daemon unavailable |
