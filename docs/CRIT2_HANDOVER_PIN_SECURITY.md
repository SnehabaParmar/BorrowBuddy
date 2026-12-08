# CRIT-2 Handover PIN Security Implementation

## 1. Security Problem Addressed
Previously, BorrowBuddy:
- Generated 4-digit handover PINs using `kotlin.random.Random`.
- Stored the plaintext `"pin"` directly inside `exchanges/{exchangeId}`.
- Allowed both the borrower and the item owner to read `exchanges/{exchangeId}`, meaning the item owner could read the handover PIN before meeting the borrower in person.

## 2. Solution Architecture (Borrower-Only Secret Isolation)
Without introducing paid Cloud Functions or changing the user-facing handover flow, CRIT-2 isolates new handover PINs in a borrower-only subcollection:

```
exchanges/{exchangeId}                       (shared exchange metadata; NO "pin" field for new exchanges)
exchanges/{exchangeId}/secrets/handover      { borrowerUid: string, pin: "^[0-9]{4}$" }
```

### Key Properties
1. **Cryptographically Strong Randomness**:
   - `BorrowConfirmBottomSheetFragment.generateHandoverPin()` uses `java.security.SecureRandom` to generate 4-digit PINs (`1000..9999`).
2. **Atomic Exchange + Secret Creation**:
   - `ExchangeRepository.addBorrowRequest` writes `exchanges/{exchangeId}` (`includePin = false`, omitting `"pin"`) and `exchanges/{exchangeId}/secrets/handover` inside a single Firestore `WriteBatch`.
   - `firestore.rules` enforces:
     - `!('pin' in request.resource.data)` on `exchanges` `create`.
     - `hasValidHandoverSecretAfterCreate(exchangeId, request.auth.uid)` using `existsAfter` and `getAfter`.
     - Inside `exchanges/{exchangeId}/secrets/{secretId}` (`secretId == 'handover'`), `allow create` requires `!exists(parent) && existsAfter(parent)` so secrets can only be created atomically alongside a new `AWAITING_RESPONSE` exchange.
3. **Borrower-Only Read Access**:
   - `allow get` on `exchanges/{exchangeId}/secrets/handover` succeeds only when `request.auth.uid == borrowerUid` (using parent fallback only when the secret doc does not exist, so legacy checks do not trigger `PERMISSION_DENIED` for borrowers).
   - `allow list`, `allow update`, and `allow delete` are denied (`false`).
   - Item owners, third-party users, and unauthenticated clients cannot read `secrets/handover`.
4. **Server-Enforced Owner Verification on Handover**:
   - During `ExchangeRepository.performStatusTransition(TransitionAction.CONFIRM_HANDOVER)`, the owner submits `handoverVerifiedPin` (`"^[0-9]{4}$"`) and `handoverVerificationMethod` (`"QR_SCAN"` or `"MANUAL_OTP"`).
   - For new CRIT-2 exchanges (where `exchanges/{exchangeId}` has no `"pin"` field), `firestore.rules` reads `get(/databases/$(database)/documents/exchanges/$(exchangeId)/secrets/handover).data.pin` server-side via `hasMatchingHandoverPin(...)` and grants the `HANDOVER_PENDING` / `ACCEPTED` -> `BORROWED` update only on an exact match.
   - `PERMISSION_DENIED` on `CONFIRM_HANDOVER` maps cleanly to `"Incorrect handover PIN or verification failed."` without revealing the stored PIN.
5. **Borrower Pass Hydration & UI Preservation**:
   - `QRCodeHelper.buildHandoverPayload` (`BB_HANDOVER|<exchangeId>|<pin>`), `ExchangePassBottomSheetFragment`, and `HandoverVerificationBottomSheetFragment` remain functionally unchanged for users.
   - On borrower snapshot sync (`ExchangeRepository.startListening`) or pass view open (`ExchangePassBottomSheetFragment`), active `BORROW` exchanges hydrate their PIN privately from `exchanges/{exchangeId}/secrets/handover` via `ExchangeRepository.fetchHandoverPinForBorrower`, displaying `"Loading PIN..."` until retrieved and never generating replacement PINs.
   - Owner `LEND` records never read `secrets/handover` or receive cached borrow PINs.
6. **Legacy Exchange Compatibility**:
   - Existing pre-CRIT-2 exchanges that already carry `exchanges/{exchangeId}.pin` without a `secrets/handover` doc remain verifiable via the controlled fallback in `hasMatchingHandoverPin(...)` and borrower parent lookup, while prohibiting mutation of the legacy `pin` field or retroactive attachment of a `secrets/handover` doc.

## 3. Known Limitation (No Cloud Functions Tier)
- Because Firestore rules validate equality statelessly without server-side retry counters or Cloud Functions (which require Firebase Blaze billing), Firestore itself does not enforce a strict server-side attempt lockout threshold for the 10,000-combination PIN space. A production deployment adding Cloud Functions can enforce per-exchange verification attempt limits or lockout cleanly on top of this same `secrets/handover` structure.
