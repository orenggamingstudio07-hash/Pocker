# Razz Card Visibility & Security Report

**Project Path:** `E:\Pocker`  
**Status:** `PASS`

---

## 1. Backend-Controlled Per-Card Visibility

- `PlayerState` stores an explicit `List<Boolean> cardExposed` alongside `List<Card> holeCards`, persisted across `PlayerState.Snapshot` and `PlayerState.restore`.
- **Dealing Visibility:**
  - **3rd Street:** 2 private cards (`exposed = false`), 1 exposed card (`exposed = true`).
  - **4th, 5th, 6th Streets:** 1 exposed card (`exposed = true`) each.
  - **7th Street:** 1 private card (`exposed = false`).

---

## 2. `TableMapper.holeCardsForViewer` Enforcement

Implemented in [TableMapper.java](file:///E:/Pocker/backend/src/main/java/com/poker/mapper/TableMapper.java):
- **Active Player (`playerId == viewerId`):** Sees all of their own cards (both down and up).
- **Opponents & Spectators (Active Hand):** See `card.code()` **only** when `variant == "RAZZ"`, `!player.isFolded()`, and `player.isCardExposed(i) == true`; all down-cards remain `"HIDDEN"`.
- **Folded Players:** All cards (private and mucked up-cards) return `"HIDDEN"` to opponents and spectators.
- **Showdown (`revealShowdown`):** Reveals non-folded hands (preserving tournament opponent masking where applicable).
- **Bots (`BotBrain`):** Only receive their own `PlayerState` (`self.getHoleCards()`) and `LegalActions`; bots never receive opponent private cards or future deck cards.
- **Frontend (`OpponentPod.tsx`):** Renders whatever `TableMapper` provides (`RoyalCard` backs for `"HIDDEN"`, faces for exposed codes) without relying on CSS to hide sensitive card data.

---

## 3. Verification

Verified in `RazzStandardComplianceTest.thirdStreetCollectsAntesDealsTwoDownOneUpAndSelectsBringInWithSuitTieBreak` for active player view, opponent view, spectator view, and folded-player privacy.
