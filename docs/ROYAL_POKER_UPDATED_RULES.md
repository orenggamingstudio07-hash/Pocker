# Royal Poker — Updated Authoritative Rules & Compliance Specification

**Source of Truth:** Live Java/Spring Boot engine and React frontend in `E:\Pocker` (audited against `Royal_Poker_All_Variants_Complete_Rules_and_How_It_Works.pdf`).

> **Real-Money Status:** `app.real-money.enabled` defaults to `false` (real-money launch, joins, rebuys, and tournament registrations are blocked with `403 REAL_MONEY_DISABLED`, while cash-outs remain open and guest play-money tables remain active).

---

## 1. Key Differences from the Old PDF

| Topic | Old PDF | Current Live Implementation |
| --- | --- | --- |
| **Platform Rake** | Listed as **15%** (`floor(contestedPot × 0.15)`) with no cap mentioned. | **5% (`rakeRate = 0.05`)** with a **3 × Big Blind cap (`rakeCapBigBlinds = 3`) per hand** (`WalletProperties.java`, `TexasHoldemEngine.deductRake`). **No rake** if the hand ends in the first betting round. All-ins that run to showdown are raked. |
| **Dead Button Rule** | Only described basic clockwise button movement. | **Dead Button (`lastBigBlindSeat`)** persisted across hands, voided hands, restarts, and tournaments: BB advances strictly one seat clockwise; SB/BTN may be dead when players bust/leave; new/returning cash-table players post a BB or wait (`waitingForBigBlind`), unless fewer than 2 players would be dealt. |
| **Short All-In Reopening** | Stated short all-ins do not reopen betting. | **Cumulative per-player tracking (`lastActionBet`)** in No-Limit: a short all-in reopens raising for a player only when the total bet increase since that player's last action is at least a full minimum raise. In **Razz**, an all-in of **at least half a bet** reopens raising. |
| **Timeouts & Disconnects** | Only stated 30s turn timer → auto-check/auto-fold. | **30s turn timer** + **one extra +30s disconnect grace per hand**; **5s heartbeat** (disconnected after 3 misses); **2 consecutive timeouts = Sitting Out**, removed & cashed out after **5 minutes** on cash tables (tournaments keep posting blinds/antes); variant-specific timeouts (**Pineapple** discards last card dealt, **5-Card Draw** stands pat, **Razz** posts bring-in). |
| **Device Ownership** | Not covered. | First `X-Device-Id` to access the table auto-claims ownership; a second device gets `409 DEVICE_REPLACED` until the user explicitly clicks **Play on this device** (`claimDevice`). |
| **Action Versioning** | Not covered. | Every REST/WS action requires the current `actionVersion` (persisted on `PokerTable` across restarts and bumped on voided hands). Stale/missing versions are rejected (`STALE_ACTION_VERSION`). |
| **Bots** | Not covered. | Bots are allowed **only on guest play-money tables**. Bots are permanently disabled on all operator/real-money tables (`botsDisabled=true` + creator/seated operator check). Solo waiting players can cancel/leave for one full refund. |
| **Geo-Blocking & Limits** | Not covered. | Server-side geo-blocking blocks `IN` (and unknown countries on real-money routes) trusting headers **only** from `app.geo.trusted-proxies`; cash-outs remain allowed. Concurrent-safe **UTC** daily (`100,000`) and monthly (`1,000,000`) buy-in limits backed by MongoDB (no in-memory fallback) apply **only to real-money operator buy-ins/rebuys** (guest play-money and virtual-chip tournaments do not count). |
| **Tournaments** | Not covered. | **Free virtual-chip tournaments only** (no real-wallet debit, no real-money payouts): 1–100 blind levels, table balancing/consolidation, dead button persistence, no late entry, and official virtual-chip standings. |

---

## 2. Shared Engine Rules

- **Deck & Shuffle:** Fresh 52-card deck per hand shuffled with `SecureRandom` (`Deck.java`).
- **Burn Cards:** 1 card burned before Flop, Turn, and River in Hold'em, Omaha, and Pineapple (`TexasHoldemEngine.burn()`). In Razz, 1 card is burned before 4th–7th Street only when sufficient cards remain in the deck.
- **Action Order (Hold'em, Omaha, Pineapple, 5-Card Draw):**
  - **3+ Players:** Pre-flop starts left of Big Blind; post-flop (and 5-Card Draw `DRAW` / `SECOND_BET`) starts at the first active seat clockwise left of the Dealer button (`D`).
  - **Heads-Up (2 Players):** Dealer (`D`) posts Small Blind and acts **first** pre-flop and **last** post-flop.
- **No-Limit Minimum Bet & Raise:**
  - Minimum opening bet = `bigBlind`.
  - Minimum raise increment = `max(bigBlind, lastRaiseAmount)` (a raise must at least match the previous full raise increment).
  - Short all-in reopening is tracked per player via `lastActionBet`.
- **Dead Button & Cash Sit-Out / New Players:**
  - `lastBigBlindSeat` advances strictly one seat clockwise each hand and survives restarts and voided hands.
  - New joiners and returning sit-out players on cash tables set `waitingForBigBlind = true` (post BB or wait), except when waiting would leave fewer than 2 players to deal.
  - **Cash Sit-Out Behaviour:** Sitting-out players on cash tables (`sittingOut = true`, either manual or after 2 consecutive timeouts) are **excluded from dealing** (`resolveEligiblePlayers`) and do **not** post blinds while sitting out. After 5 minutes on a cash table, they are evicted and cashed out once.
- **Short Blinds/Antes:** A player with fewer chips than the required blind or ante goes all-in for their remaining stack.
- **Pot Construction & Uncalled Refunds:** Uncalled excess (`max1 > max2`) is refunded with **0% rake**. Folded chips stay in the pot. Empty-eligible pot layers merge into the pot below (`PotManager.java`).
- **Ties & Split Pots:**
  - High-hand variants compare 5-card hand ranks and kickers (including board-only ties in Hold'em/Pineapple and exact 2+3 ties in Omaha).
  - Razz showdowns compare Ace-to-Five low hands ignoring suits and straights/flushes.
  - Tied pots split evenly; odd chips go clockwise starting left of the Dealer button (`D`).
- **Rake:** `floor(totalContestedPot * 0.05)` capped at **`3 × bigBlind` per hand** (across all contested pots combined), applied only when the hand progresses past the first betting round.

---

## 3. Variant Rules

1. **Texas Hold'em (`TEXAS_HOLDEM`):** 2–10 players, 2 private cards, 5 community cards (3+1+1), 4 No-Limit betting rounds, best 5 of 7 cards.
2. **No-Limit Omaha (`OMAHA`):** 2–10 players, 4 private cards, 5 community cards, No-Limit betting, **strictly 2 hole + 3 board cards** at showdown.
3. **Pre-Flop Discard Pineapple (`PINEAPPLE`):** 2–10 players, 3 initial cards, mandatory discard of 1 card **before** pre-flop betting (timeout discards the last card dealt), then 2 hole cards + 5 community cards as Hold'em.
4. **Five-Card Draw (`FIVE_CARD_DRAW`):** 2–6 players max, 5 private cards, Bet 1 → Draw (0–5 cards; all-in players still draw; timeout stands pat) → Bet 2. On deck exhaustion, other players' discards are reshuffled, **never** the active drawer's own discards.
5. **Seven-Card Stud Razz (`RAZZ`):**
   - 2–7 players, Fixed-Limit, `ante = config.ante` or `SB/5`.
   - **No Blind Posting / No `waitingForBigBlind`:** Razz does not post SB/BB blinds and never sets `waitingForBigBlind`; mid-game joiners and returning sit-in players are dealt immediately on the next hand.
   - **3rd Street:** 2 down + 1 up; highest up-card (`K` high, `A` low; suit tie-break `S > H > D > C`) posts bring-in (`SB/2`) or completes to Small Bet (`BB`) and keeps the raise option if others only call. Action proceeds clockwise left of the Bring-In.
   - **4th–7th Street:** 1 up each on 4th–6th, 1 down on 7th. Lowest showing hand acts first from 4th Street onward (ties broken clockwise left of `D`).
   - **Betting:** Small Bet (`BB`) on 3rd/4th, Big Bet (`2 × BB`) on 5th–7th; cap of 4 bets per street; all-in of at least half a bet reopens raising. Ace-to-Five lowball, straights/flushes ignored, no 8-or-better qualifier.

---

## 4. Timeouts, Connections & Recovery

- **Turn Timer:** 30s server-authoritative deadline sent to clients (`turnDeadline`).
- **Disconnect Grace:** One extra +30s per hand for a disconnected player, then auto-check (if free) or auto-fold. All-in players stay in until showdown.
- **Heartbeat & Backgrounding:** 5s STOMP heartbeat; marked disconnected after 3 misses (`SessionDisconnectEvent`). Tab backgrounding (`visibilitychange`) does not fold the player; returning restores the full state snapshot with only that player's private cards.
- **Sit-Out & Removal:** 2 consecutive timeouts = Sitting Out; removed and cashed out once after 5 minutes on cash tables. Tournament sit-outs remain seated and keep posting blinds/antes.
- **Leave Table & Crash Recovery:** Leaving mid-hand folds unless all-in (all-in leavers stay until showdown and cash out once after settlement). Server crash voids interrupted hands, restores `activeHandStartStacks`, and bumps `actionVersion`.

---

## 5. Security, Bots, Geo & Limits

- **Card Privacy:** Private cards are masked (`HIDDEN`) for opponents and spectators in REST and WebSocket payloads and never written to client logs.
- **Bots:** Guest play-money tables only; blocked on all operator/real-money tables (`botsDisabled` + creator/seated operator checks).
- **Geo-Blocking & Country Detection Limits:**
  - Server-side `GeoBlockingFilter`, WebSocket `HandshakeInterceptor`, and `JwtStompChannelInterceptor` block `IN` and unknown real-money regions (`403 GEO_BLOCKED` / `403 GEO_UNKNOWN`), while cash-outs remain allowed.
  - **Country Detection Limit:** There is **no local GeoIP IP-to-country database**. Country is read **only** from `CF-IPCountry`, `X-Country-Code`, or `CloudFront-Viewer-Country` headers when `remoteAddr` matches `app.geo.trusted-proxies`; otherwise country resolves to `UNKNOWN`. `UNKNOWN` is **allowed** on guest/play-money routes. `lastPlayerCountry` is tracked per-JVM in memory to reject mid-session WebSocket frames if a player's HTTP location changes to a blocked country.
- **Buy-In Limits:** Atomic MongoDB `BuyInLimitService` enforces UTC daily (`100,000`) and monthly (`1,000,000`) limits for **real-money operator** table buy-ins and rebuys (excluding guest play-money and virtual-chip tournaments); rejects with `503 BUY_IN_LIMIT_UNAVAILABLE` if the DB is unavailable.

---

## 6. Tournaments

- **Free Virtual Chips Only:** Tournament registration does **not** debit a real wallet and does **not** count against money buy-in limits. Tournaments award official rankings and virtual-chip final standings (`TournamentFinalResult`), not real-money payouts.
- **Blind Levels:** 1–100 ordered levels (`TournamentBlindClockService`), advancing between hands when `now >= levelEndsAt`.
- **Late Entry:** Not supported; registration requires `REGISTRATION_OPEN` within `[registrationOpeningAt, registrationClosingAt)`.
- **Table Moves:** `TournamentTableBalanceService` balances player counts and closes tables atomically as players bust.
- **Eliminations & Ties:** `TournamentEliminationService` ranks simultaneous busts by opening stack descending, then seat number ascending.
