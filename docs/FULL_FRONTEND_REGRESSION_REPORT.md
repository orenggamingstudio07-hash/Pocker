# Full Frontend Regression Report

**Project Path:** `E:\Pocker`

---

## 1. Static Analysis, TypeScript & Unit Tests

| Check | Command | Result |
|---|---|---|
| **Lint (`oxlint`)** | `npm --prefix "E:\Pocker\frontend" run lint` | **0 errors** (`41` pre-existing warnings) |
| **TypeScript (`tsc`)** | `npx tsc --noEmit` (in `E:\Pocker\frontend`) | **0 errors** |
| **Unit Tests (`vitest`)** | `npm --prefix "E:\Pocker\frontend" run test` | **21 test files passed, 83 tests passed** |

---

## 2. Production Variant Builds (`npm run build:apps`)

| App | Command | Build Time | Status |
|---|---|---|---|
| **Hold'em** | `build:holdem` | `1.04s` | `PASS` |
| **Omaha** | `build:omaha` | `889ms` | `PASS` |
| **Pineapple** | `build:pineapple` | `989ms` | `PASS` |
| **Five-Card Draw** | `build:five-card` | `893ms` | `PASS` |
| **Razz** | `build:razz` | `893ms` | `PASS` |

---

## 3. Live Browser Verification (`NOT_VERIFIED`)

- **Blocker:** `chrome_devtools` MCP could not connect to Chrome (`DevToolsActivePort` not found at `C:\Users\Roshan\AppData\Local\Google\Chrome\User Data\DevToolsActivePort`). Live desktop/mobile browser screenshots remain `NOT_VERIFIED` until Chrome remote debugging is enabled (`chrome://inspect/#remote-debugging`).
