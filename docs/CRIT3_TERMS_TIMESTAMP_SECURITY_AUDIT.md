# CRIT-3 Security Audit Report: Exchange Terms and Timestamp Integrity

**Audit Date:** 2026-12-07  
**Scope:** Independent, read-only security audit of exchange terms, borrowing duration policies, lifecycle timestamps, handover/due-date integrity, Firestore security rules, legacy compatibility, and test coverage in BorrowBuddy.  
**Status of CRIT-3:** **REQUIRES IMPLEMENTATION** (not safe to close).

---

## 1. Executive Summary

BorrowBuddy currently relies almost exclusively on **client-side UI and repository checks** to enforce exchange terms, borrowing durations, scheduled item availability windows, and lifecycle timestamps:

- **Exchange Terms at Creation (Critical):** While `firestore.rules` already prevents term mutation *after* an exchange is created (via strict `affectedKeys().hasOnly(...)` allowlists on `update`), `allow create` on `exchanges/{exchangeId}` never validates `priceLabel`, `isFree`, `securityDeposit`, `pickupSpot`, `title`, `category`, `duration`, `requestedDurationMillis`, or `expectedReturnDate` against the referenced `items/{itemId}` document. Even inside the unmodified Android client, `ExchangeRepository.addBorrowRequest` copies terms from the caller's possibly stale `CampusItem` argument before reading `latestItem` from Firestore, and skips duration checks when `requestedDurationMillis == null`.
- **Lifecycle Timestamps & Overdue Anchor (Critical):** `firestore.rules` does not enforce `FieldValue.serverTimestamp()` (`request.time`) on `createdAt`, `updatedAt`, or handover timestamps, and there is **no dedicated immutable `handoverAt` field**. `ExchangeRepository.resolveHandoverAtMillis` derives the active handover time and borrowing deadline directly from `updatedAtMillis` whenever status is `BORROWED` or `OVERDUE`. A malicious participant can pass an arbitrary past or far-future `updatedAt` during `-> BORROWED` to fabricate instant `OVERDUE` status or bypass deadlines permanently, and subsequent transitions (`RETURN_PENDING`, `COMPLETED`) overwrite `updatedAt` and erase the handover anchor.
- **Additional Confirmed Gaps:** Arbitrary `handoverDate` pre-seeding at creation or unstructured injection on `-> BORROWED` (Medium), unvalidated scheduled item availability windows (`DATE_RANGE` / `TIME_WINDOW`) in `firestore.rules` (Medium), client-clock reliance for derived local `OVERDUE` display (Medium), `requestedDurationMillis == null` bypass in `ExchangeRepository.addBorrowRequest` (Low), and missing server timestamp / immutability checks on `items/{itemId}` timestamps (Low).
- **Important Controls Already Verified Intact:** CRIT-1 atomic item locking, CRIT-2 isolated handover PIN verification, post-creation term immutability on `exchanges` `update` (including `createdAt`, `itemId`, `ownerUid`, `borrowerUid`, pricing, location, and duration), and client-side legacy placeholder filtering (`"Today, 5:00 PM"`, `"Just now"`) in `ExchangeTimePresenter` and `ActivityHelper` are already enforced and functioning properly.

---

## 2. Current Implementation and Data Flow

### 2.1 Field Classification Across Exchange Lifecycle

| Category | Fields | Expected Behavior | Current Enforcement |
| :--- | :--- | :--- | :--- |
| **Mutable Listing Fields** (`items/{itemId}`) | `title`, `description`, `priceLabel`, `isFree`, `securityDeposit`, `pickupSpot`, `pickupLocationId`, `maxDuration`, `isAvailable`, `availabilityMode`, `availableFromMillis`, `availableUntilMillis`, `activeExchangeId`, `updatedAt` | Owner may update only when unlocked (`activeExchangeId == ''`); lock fields change atomically only via CRIT-1 accept/cancel/complete transactions. | Owner/lock enforced in [firestore.rules](file:///C:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L161-L186); `createdAt` not locked immutable on update. |
| **Immutable Exchange Snapshot Fields** (`exchanges/{exchangeId}`) | `id`, `itemId`, `exchangeCode`, `title`, `category`, `imageUri`, `ownerUid`, `ownerName`, `ownerDept`, `borrowerUid`, `borrowerName`, `borrowerDept`, `pickupSpot`, `duration`, `requestedDurationMillis`, `priceLabel`, `isFree`, `securityDeposit`, `expectedReturnDate`, `borrowerNote`, `createdAt` | Copied accurately from `items/{itemId}` + selected duration at request creation; **never** altered by later listing edits or exchange transitions. | Immutable on `update` in [firestore.rules](file:///C:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L262-L290); **NOT validated against `items/{itemId}` or `request.time` at `create`**. |
| **Controlled Lifecycle Fields** (`exchanges/{exchangeId}`) | `status`, `currentStepIndex`, `updatedAt`, `handoverDate`, `handoverVerifiedPin`, `handoverVerificationMethod` *(and future dedicated timestamps such as `acceptedAt`, `handoverAt`, `returnInitiatedAt`, `completedAt`, `cancelledAt`)* | Updated strictly on authorized state transitions; each lifecycle milestone timestamp should be server-stamped (`request.time`) and written once. | Transition roles/locks/PIN verified in [firestore.rules](file:///C:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L274-L317); `updatedAt` is client-supplied millis; `handoverAt` does not exist; `handoverDate` allows arbitrary write at create or `BORROWED`. |

### 2.2 End-to-End Flow Trace

1. **Listing Creation & Availability (`ListItemActivity`, `AddItemBottomSheetFragment`, `ItemRepository`)**:
   - Owner lists an item with `priceLabel`, `isFree`, `securityDeposit`, `pickupSpot`, `maxDuration`, `availabilityMode`, optional `availableFromMillis` / `availableUntilMillis`, and client `createdAt` / `updatedAt = System.currentTimeMillis()`.
   - Legacy path [AddItemBottomSheetFragment.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/ui/AddItemBottomSheetFragment.kt#L133-L147) writes directly to `items` with `"createdAt"` only (omitting `updatedAt`, `maxDuration`, `securityDeposit`, `isAvailable`).
2. **Borrow Request Creation (`BorrowConfirmBottomSheetFragment`, `ExchangeRepository.addBorrowRequest`)**:
   - UI validates selected `BorrowDurationOption` against `item.maxDuration` (`availableDurationOptions`, `validateSelectionBeforeSubmit`) and dispatches `returnTime = selectedOption.agreedSummary` (`expectedReturnDate`) and `requestedDurationMillis = selectedOption.durationMillis`.
   - `ExchangeRepository.addBorrowRequest` ([ExchangeRepository.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L1360-L1529)) constructs `newExchange` from the passed-in `item` parameter (`title`, `priceLabel`, `isFree`, `securityDeposit`, `pickupSpot`, `duration = effectiveDurationLabel`), checks `validateRequestedBorrowDuration` only if `requestedDurationMillis != null`, fetches `items/{item.id}` as `latestItem` to check availability (`evaluateBorrowEligibility`), and writes `dataMap` with client `writeNow = System.currentTimeMillis()` for both `createdAt` and `updatedAt` alongside `secrets/handover`.
3. **Acceptance (`ACCEPT`)**:
   - Owner transitions `AWAITING_RESPONSE -> HANDOVER_PENDING` (`currentStepIndex = 3`, locks `items/{itemId}` atomically) with client `now` written to `updatedAt` on both documents. No `acceptedAt` timestamp exists.
4. **Physical Handover (`CONFIRM_HANDOVER`)**:
   - Owner verifies borrower's QR pass (`BB_HANDOVER|<exchangeId>|<pin>`) or manual 4-digit OTP and calls `confirmHandoverWithVerification`.
   - Firestore rules validate `handoverVerifiedPin` against `secrets/handover` (or legacy parent `pin`) and update `status = "BORROWED"`, `currentStepIndex = 4`, `updatedAt = now`, `handoverDate = "Just now"` (if blank), `handoverVerifiedPin`, and `handoverVerificationMethod`. No `handoverAt` field is written.
5. **Overdue Evaluation (`ExchangeRepository.resolveEffectiveStatus`, `ExchangeTimePresenter`)**:
   - `resolveHandoverAtMillis(exchange)` ([ExchangeRepository.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L980-L985)) returns `exchange.updatedAtMillis` when `status` is `BORROWED` or `OVERDUE`.
   - `calculateEffectiveDueAtMillis(exchange)` computes `handoverAtMillis + requestedDurationMillis`.
   - `resolveEffectiveStatus(exchange, nowMillis)` derives local `OVERDUE` if `nowMillis >= dueAtMillis` without writing to Firestore.
6. **Return Initiation & Completion / Cancellation (`INITIATE_RETURN`, `CONFIRM_RETURN`, `CANCEL`)**:
   - Each transition overwrites `updatedAt` with client `System.currentTimeMillis()`. Once `status` becomes `RETURN_PENDING` or `COMPLETED`, `resolveHandoverAtMillis` returns `null` and the handover timestamp is lost.

---

## 3. Exchange Terms Integrity Findings

### Answer Matrix
1. **Terms copied at request creation:** `itemId`, `title`, `category`, `imageUri`, `ownerUid`, `ownerName`, `ownerDept`, `borrowerUid`, `borrowerName`, `borrowerDept`, `pickupSpot`, `duration` (from `item.maxDuration`), `priceLabel`, `isFree`, `securityDeposit`, plus borrower-selected `expectedReturnDate` (`agreedSummary`), `requestedDurationMillis`, and `borrowerNote` ([ExchangeRepository.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L1054-L1086), [ExchangeRepository.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L1360-L1389)).
2. **Stored as snapshots?** Yes on the document (`exchanges/{exchangeId}`), except `addBorrowRequest` reads `latestItem` only for availability checking and copies terms from the earlier UI `item` object.
3. **Can borrower manipulate terms at create?** **Yes** via direct Firestore `create` (Critical).
4. **Can owner modify exchange terms after request creation?** **No** on `exchanges/{exchangeId}` (protected by `affectedKeys().hasOnly(...)` in `firestore.rules`). Updating `items/{itemId}` while unlocked does not retroactively alter existing `exchanges/{exchangeId}` snapshots.
5. **Can either participant modify agreed terms after acceptance?** **No** — `exchanges` `allow update` rejects changes to any term fields.
6. **Does Firestore validate terms against `items/{itemId}`?** **No** (confirmed gap).
7. **Can a direct Firestore request bypass Android validation?** **Yes** — all term, price, deposit, pickup spot, and duration validations are client-only today.
8. **Protected against modification during later status transitions?** **Yes**, already enforced by `affectedKeys().hasOnly(...)` in [firestore.rules](file:///C:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L276-L289).
9. **Legacy exchange handling:** Pre-CRIT-3 exchanges may lack `requestedDurationMillis`, `priceLabel`, `securityDeposit`, or numeric timestamps, or contain placeholder `expectedReturnDate` strings (`"Today, 5:00 PM"`), handled defensively in `mapToExchangeItem`, `ExchangeTimePresenter`, and `ActivityHelper`.

---

## 4. Timestamp Integrity Findings

### Lifecycle Timestamp Separation Assessment

| Lifecycle Event | Intended Purpose | Current State | Trustworthy Server Enforcement? |
| :--- | :--- | :--- | :--- |
| **Request Creation (`createdAt`)** | When borrow request was sent | Client `System.currentTimeMillis()` (`addBorrowRequest`) | **No** — `create` rule does not check `createdAt == request.time`; immutable after create via `affectedKeys()`. |
| **Request Acceptance** | When owner accepted & locked item | Overwrites generic `updatedAt` only | **No** — no `acceptedAt` field; `updatedAt` is client-supplied and later overwritten. |
| **Physical Handover** | When QR/OTP verified; anchors due date | Overwrites generic `updatedAt` + static string `handoverDate = "Just now"` | **No** — **Critical gap**: no immutable `handoverAt`; `updatedAt` is client-supplied and overwritten on return. |
| **Due Time** | `handoverAt + requestedDurationMillis` | Computed dynamically in client from `updatedAtMillis + requestedDurationMillis` | **No** — derived from mutable client `updatedAt` and unvalidated `requestedDurationMillis`. |
| **Return Initiation** | When borrower requested return | Overwrites generic `updatedAt` only | **No** — no `returnInitiatedAt`; overwrites handover `updatedAt`. |
| **Return Completion / Cancellation** | Terminal state timestamp | Overwrites generic `updatedAt` only | **No** — no `completedAt` / `cancelledAt`; client-supplied `updatedAt`. |
| **Last Update (`updatedAt`)** | Audit/sort last-modified time | Written on every operation (`now`) | **No** — never checked against `request.time`. |

### Answers to Timestamp Questions
1. **`updatedAt` generation:** Always generated on the Android device via `System.currentTimeMillis()` in `addBorrowRequest` ([ExchangeRepository.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L1511)) and `performStatusTransition` ([ExchangeRepository.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L1908)). Firestore rules do not restrict its value or type, so any participant can submit an arbitrary integer, negative value, timestamp, or string.
2. **Manipulating handover/due calculation timestamps:** **Yes** — during `CONFIRM_HANDOVER` (`-> BORROWED`), the owner supplies `updatedAt`, which becomes `resolveHandoverAtMillis` (`ExchangeRepository.kt:980-985`).
3. **Dedicated immutable `handoverAt`:** **Does not exist.**
4. **Borrowing deadline calculation & storage:** Not stored on Firestore; dynamically computed by `ExchangeRepository.calculateEffectiveDueAtMillis` ([ExchangeRepository.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L993-L997)) as `resolveHandoverAtMillis + requestedDurationMillis` using `TimeManagementHelper.calculateDeadlineMillis`.
5. **Modifying due date after acceptance/handover:** Once in `BORROWED`, `requestedDurationMillis` cannot be modified (`affectedKeys()`), and transitions out of `BORROWED` (`-> RETURN_PENDING`, `-> COMPLETED`) do not re-trigger `resolveHandoverAtMillis` because `resolveHandoverAtMillis` only applies to `BORROWED` and `OVERDUE`. However, at the moment of `-> BORROWED`, the owner controls `updatedAt`.
6. **Forging overdue / avoiding overdue:** **Yes** — owner can spoof `updatedAt` during `-> BORROWED` to make the exchange instantly `OVERDUE` or never `OVERDUE`; additionally, local UI `OVERDUE` evaluation (`ExchangeTimePresenter.kt:54`) uses device `System.currentTimeMillis()` (susceptible to local clock changes on a user's phone).
7. **Server timestamps used consistently?** **No** — `FieldValue.serverTimestamp()` is not used anywhere in `ExchangeRepository`, `ItemRepository`, or UI item writers.
8. **Validated by Firestore rules?** **No** — neither `request.time` equality nor numeric/type validation exists for `createdAt` or `updatedAt` in `items` or `exchanges`.
9. **Arbitrary lifecycle timestamps on transitions?** **Yes** — `updatedAt` accepts any value on every transition; `handoverDate` accepts arbitrary values at create or `-> BORROWED` (when blank).
10. **Legacy records without dedicated timestamps:** Safely degrade—`parsePositiveMillis` returns `null`, `calculateEffectiveDueAtMillis` returns `null`, `resolveEffectiveStatus` preserves `BORROWED` (never falsely marking legacy records `OVERDUE`), and `ExchangeTimePresenter` displays `"Return time unavailable"` while suppressing legacy `"Today, 5:00 PM"` placeholders.

---

## 5. Firestore Rules Findings

Inspection of [firestore.rules](file:///C:/Projects/BorrowBuddy%20-%20Copy/firestore.rules):
- **`exchanges/{exchangeId}` `allow create` (`lines 242–255`)**:
  - Correctly enforces CRIT-1 (`isItemAvailableAndUnlocked`) and CRIT-2 (`!('pin' in request.resource.data)`, `hasValidHandoverSecretAfterCreate`).
  - **Missing**: Cross-checks against `items/$(request.resource.data.itemId)` for `title`, `category`, `priceLabel`, `isFree`, `securityDeposit`, `pickupSpot`, `duration`, `requestedDurationMillis`, and scheduled availability (`availabilityMode`, `availableFromMillis`, `availableUntilMillis`).
  - **Missing**: Prohibits pre-populated lifecycle fields (`!('handoverDate' in request.resource.data) || request.resource.data.handoverDate == ''`, no `handoverAt` / `acceptedAt` / `returnInitiatedAt` / `completedAt` / `cancelledAt`).
  - **Missing**: Server timestamp checks (`createdAt == request.time && updatedAt == request.time`).
- **`exchanges/{exchangeId}` `allow update` (`lines 262–317`)**:
  - Correctly enforces participant identity, CRIT-1 locks (`ACCEPT`, `CANCEL`, `CONFIRM_RETURN`), CRIT-2 PIN verification (`-> BORROWED`), `createdAt` and term immutability via `affectedKeys().hasOnly(...)`.
  - **Missing**: `request.resource.data.updatedAt == request.time`.
  - **Missing**: Dedicated immutable server-stamped `handoverAt == request.time` on `-> BORROWED` (and optional `acceptedAt`, `returnInitiatedAt`, `completedAt`, `cancelledAt` server timestamps on their respective transitions).
  - **Missing**: Type/format enforcement on `handoverDate` (either removed in favor of `handoverAt` / derived display, or constrained when transitioning to `BORROWED`).
- **`items/{itemId}` `allow create` & `allow update` (`lines 153–186`)**:
  - Correctly enforces `ownerUid == request.auth.uid`, CRIT-1 `activeExchangeId` lock rules, and borrower atomic unlock on cancellation.
  - **Missing**: Server timestamp validation (`createdAt == request.time` / `updatedAt == request.time`) and `createdAt` immutability on `update`, plus validation that `availableUntilMillis > availableFromMillis` when scheduled modes are used.

---

## 6. Findings Summary by Severity & Details

### Critical Findings

#### CRIT-3-C1: Exchange Terms, Pricing, Pickup Spot, and Borrow Duration Unvalidated in Firestore Rules & Race-Prone at Creation
- **Severity:** **Critical**
- **Affected Files & Lines:**
  - [firestore.rules](file:///C:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L242-L255) (`match /exchanges/{exchangeId}` `allow create`)
  - [ExchangeRepository.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L1360-L1529) (`addBorrowRequest`)
- **Confirmed Vulnerability vs Theoretical:** **Confirmed vulnerability** (bypassable via direct Firestore API call; stale snapshot + nullable duration bypass also reachable in repository code).
- **Exploit Scenario:**
  1. Owner lists an item for `priceLabel = "₹100/day"`, `isFree = false`, `securityDeposit = "₹1500 (Refundable)"`, `maxDuration = "A Few Hours"` (6h max), `pickupSpot = "Main Library"`.
  2. Modified client issues a Firestore `WriteBatch` creating `exchanges/{id}` + `exchanges/{id}/secrets/handover` with `priceLabel = "FREE"`, `isFree = true`, `securityDeposit = "None"`, `pickupSpot = "Off-Campus"`, `duration = "1 Week"`, and `requestedDurationMillis = 315360000000` (10 years).
  3. Firestore rules allow creation. Once accepted, the forged snapshot terms are shown in both participants' exchange screens.
  4. Additionally, in [ExchangeRepository.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L1360-L1492), `addBorrowRequest` builds `newExchange` from the caller's stale `item` object before querying `latestItem` (line 1465), so if the owner updated price/deposit/maxDuration just before the borrower pressed Send, the exchange writes stale terms without re-validating `requestedDurationMillis` against `latestItem.maxDuration`.
- **Recommended Correction:**
  1. In `firestore.rules` `exchanges` `allow create`, read `let itemData = get(/databases/$(database)/documents/items/$(request.resource.data.itemId)).data;` and enforce:
     - `request.resource.data.title == itemData.title`
     - `request.resource.data.category == itemData.get('category', 'TECH')`
     - `request.resource.data.priceLabel == itemData.get('priceLabel', 'FREE')`
     - `request.resource.data.isFree == itemData.get('isFree', true)`
     - `request.resource.data.securityDeposit == itemData.get('securityDeposit', 'None')`
     - `request.resource.data.pickupSpot == itemData.get('pickupSpot', 'Campus Library')` *(align default with `ItemRepository`)*
     - `request.resource.data.duration == itemData.get('maxDuration', 'Up to 3 days')`
     - Validate `request.resource.data.requestedDurationMillis is int` and within `[600000, maxDurationMillisFor(itemData.get('maxDuration', 'Up to 3 days'))]` (e.g., capping `"Flexible"` at a reasonable bound such as 30 or 90 days = `2592000000`..`7776000000` ms, minimum 10 minutes = `600000` ms to match `BorrowConfirmBottomSheetFragment`).
     - Validate `request.resource.data.expectedReturnDate is string && request.resource.data.expectedReturnDate.size() > 0 && request.resource.data.expectedReturnDate.size() <= 120`.
  2. In `ExchangeRepository.addBorrowRequest`, rebuild the snapshot term fields (`title`, `category`, `priceLabel`, `isFree`, `securityDeposit`, `pickupSpot`, `duration`) from `latestItem` after the server read at line 1465, re-run `validateRequestedBorrowDuration(latestItem.maxDuration, requestedDurationMillis)`, and require positive `requestedDurationMillis` for Firestore submissions.
  *(Note: Reusing the already-read `items/$(itemId)` document in Firestore rules uses the same cached document path as `isItemAvailableAndUnlocked`, keeping rule evaluation well within Firestore's 10-document limit.)*

---

#### CRIT-3-C2: Arbitrary Client Timestamps (`createdAt` / `updatedAt`) & Overloading Mutable `updatedAt` as the Handover/Deadline Anchor
- **Severity:** **Critical**
- **Affected Files & Lines:**
  - [firestore.rules](file:///C:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L242-L290) (`exchanges` `allow create`, `allow update`)
  - [ExchangeRepository.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L980-L997) (`resolveHandoverAtMillis`, `calculateEffectiveDueAtMillis`)
  - [ExchangeRepository.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L1511-L1520,L1676-L1690,L2010-L2023)
- **Confirmed Vulnerability vs Theoretical:** **Confirmed vulnerability** (directly exploitable via Firestore write; also causes loss of handover timestamp fidelity in unmodified lifecycle flows).
- **Exploit Scenario:**
  1. During `CONFIRM_HANDOVER` (`HANDOVER_PENDING -> BORROWED`), the owner submits a valid QR/OTP PIN via direct Firestore `update` while setting `updatedAt: 1700000000000` (backdated) or `updatedAt: 4102444800000` (year 2100).
  2. `firestore.rules` accepts any `updatedAt` value.
  3. `ExchangeRepository.resolveHandoverAtMillis` uses `updatedAtMillis` directly (`line 984`), so `calculateEffectiveDueAtMillis` immediately produces either an already-expired deadline (`OVERDUE` upon handover) or a deadline in year 2100 (`OVERDUE` permanently suppressed).
  4. Furthermore, once the borrower triggers `INITIATE_RETURN` (`RETURN_PENDING`), `updatedAt` is overwritten again and `resolveHandoverAtMillis` returns `null`, erasing the historical handover timestamp for return dispute resolution and activity logs.
- **Recommended Correction:**
  1. Introduce dedicated immutable server-stamped `Timestamp` lifecycle fields on `exchanges/{exchangeId}`:
     - `createdAt = FieldValue.serverTimestamp()` (validated on create: `request.resource.data.createdAt == request.time`)
     - `updatedAt = FieldValue.serverTimestamp()` (validated on create & every update: `request.resource.data.updatedAt == request.time`)
     - `acceptedAt = FieldValue.serverTimestamp()` (on `-> HANDOVER_PENDING`, `request.resource.data.acceptedAt == request.time`, absent before acceptance, never in later `affectedKeys()`)
     - `handoverAt = FieldValue.serverTimestamp()` (on `-> BORROWED`, `request.resource.data.handoverAt == request.time`, absent before handover, never in later `affectedKeys()`)
     - Optional audit stamps: `returnInitiatedAt` on `-> RETURN_PENDING`, `completedAt` on `-> COMPLETED`, `cancelledAt` on `-> CANCELLED` (`== request.time`).
  2. On `exchanges` `allow create`, forbid pre-seeding any post-create lifecycle timestamp (`!('acceptedAt' in request.resource.data)`, `!('handoverAt' in request.resource.data)`, `!('returnInitiatedAt' in request.resource.data)`, `!('completedAt' in request.resource.data)`, `!('cancelledAt' in request.resource.data)`).
  3. Update `ExchangeRepository.resolveHandoverAtMillis(exchange)` to prefer `exchange.handoverAtMillis?.takeIf { it > 0L }` (even in `RETURN_PENDING` / `COMPLETED` for audit/display, while keeping `resolveEffectiveStatus` limited to `BORROWED` / `OVERDUE`), falling back to `updatedAtMillis` **only** for legacy `BORROWED` / `OVERDUE` records where `handoverAtMillis == null` (never for new exchanges!).
  4. Avoid storing a client-computed `dueAt` field that would fail `request.time` equality due to network round-trip latency; instead derive `dueAtMillis = handoverAtMillis + requestedDurationMillis` deterministically from server-stamped `handoverAt` and server-validated immutable `requestedDurationMillis` (zero Cloud Functions needed).

---

### Medium Findings

#### CRIT-3-M1: Arbitrary `handoverDate` String Can Be Pre-Seeded at Creation or Spoofed During Handover
- **Severity:** **Medium**
- **Affected Files & Lines:**
  - [firestore.rules](file:///C:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L242-L255,L275-L280)
  - [ExchangeRepository.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L1691-L1693) (`updates["handoverDate"] = "Just now"`)
  - [ActivityHelper.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/util/ActivityHelper.kt#L49-L60)
- **Confirmed Vulnerability vs Theoretical:** **Confirmed** rule gap (impact is limited to display/audit text because deadline math ignores `handoverDate`).
- **Exploit Scenario:** A borrower creates an exchange with `handoverDate: "01 Jan 2024"` before acceptance; `firestore.rules:279` blocks the owner from changing non-blank `handoverDate` later. Alternatively, an owner sets `handoverDate` to an arbitrary string/type on `-> BORROWED`.
- **Recommended Correction:** Forbid non-empty `handoverDate` on create (`!('handoverDate' in request.resource.data) || request.resource.data.handoverDate == ''`), restrict `handoverDate` on `-> BORROWED` to string `size() <= 40` (or format UI text directly from server `handoverAt` instead of writing `"Just now"`).

#### CRIT-3-M2: Scheduled Listing Availability Windows (`DATE_RANGE` / `TIME_WINDOW`) Not Enforced by Firestore Rules
- **Severity:** **Medium**
- **Affected Files & Lines:**
  - [firestore.rules](file:///C:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L58-L66) (`isItemAvailableAndUnlocked`)
  - [ExchangeRepository.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L1308-L1336,L1481-L1492)
  - [TimeManagementHelper.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/util/TimeManagementHelper.kt#L330-L370)
- **Confirmed Vulnerability vs Theoretical:** **Confirmed** rule bypass for scheduled listings.
- **Exploit Scenario:** An owner publishes a listing scheduled for next month (`availabilityMode: "DATE_RANGE"`, `availableFromMillis: <future>`, `isAvailable: true`). A modified borrower client bypasses `evaluateBorrowEligibility` and sends a direct Firestore request creation write, which `isItemAvailableAndUnlocked` permits because `isAvailable == true` and `activeExchangeId == ''`. (Owner can still decline, so severity is Medium.)
- **Recommended Correction:** Extend `isItemAvailableAndUnlocked` in `firestore.rules` so that when `availabilityMode in ['DATE_RANGE', 'TIME_WINDOW']`, `(!('availableFromMillis' in itemData) || request.time.toMillis() >= itemData.availableFromMillis)` and `(!('availableUntilMillis' in itemData) || request.time.toMillis() < itemData.availableUntilMillis)` are checked against `request.time`.

#### CRIT-3-M3: Local Device Clock Dependency for Live `OVERDUE` Display (Spark-Tier Limitation)
- **Severity:** **Medium** (deferred architectural trade-off without backend cron/time API)
- **Affected Files & Lines:**
  - [ExchangeRepository.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L1008-L1024) (`resolveEffectiveStatus`)
  - [ExchangeTimePresenter.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/ui/ExchangeTimePresenter.kt#L51-L68)
- **Confirmed vs Theoretical:** **Confirmed architectural limitation.** Because BorrowBuddy has no scheduled backend Cloud Function moving `BORROWED -> OVERDUE`, `resolveEffectiveStatus` evaluates `nowMillis = System.currentTimeMillis()`. A user who shifts their phone's local clock backward/forward sees local `BORROWED`/`OVERDUE` badge/countdown changes on their own screen, and Firestore `status` remains `"BORROWED"` until `RETURN_PENDING` / `COMPLETED`. Once `handoverAt`, `returnInitiatedAt`, and `completedAt` use `request.time`, true overdue facts are auditable server-side even if local UI clocks are skewed.
- **Recommended Correction:** Keep client-derived display (`resolveEffectiveStatus`) anchored to server-stamped `handoverAtMillis` + validated `requestedDurationMillis`; accept local device `nowMillis` for Spark-tier UI countdowns, or add a scheduled Cloud Function / server verification on Firebase Blaze in production.

---

### Low Findings

#### CRIT-3-L1: `ExchangeRepository.addBorrowRequest` Allows `requestedDurationMillis == null` Without Validation
- **Severity:** **Low**
- **Affected Files & Lines:**
  - [ExchangeRepository.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L1391-L1397,L1084-L1086)
- **Explanation:** Unlike `BorrowConfirmBottomSheetFragment.submitBorrowRequest`, `ExchangeRepository.addBorrowRequest` only invokes `validateRequestedBorrowDuration` when `requestedDurationMillis != null`. Any direct/programmatic caller passing `null` omits `requestedDurationMillis` from the serialized Firestore map, disabling deadline computation (`calculateEffectiveDueAtMillis == null`).
- **Recommended Correction:** Require non-null valid `requestedDurationMillis` when creating remote Firestore requests (keeping nullable overload handling only for offline/legacy JVM tests if needed).

#### CRIT-3-L2: `items/{itemId}` `createdAt` / `updatedAt` Lack Server Validation & `AddItemBottomSheetFragment` Omits `updatedAt` / `isAvailable`
- **Severity:** **Low**
- **Affected Files & Lines:**
  - [firestore.rules](file:///C:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L153-L186) (`items` `allow create`, `allow update`)
  - [ItemRepository.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ItemRepository.kt#L167-L168,L886)
  - [AddItemBottomSheetFragment.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/ui/AddItemBottomSheetFragment.kt#L133-L147)
- **Explanation:** Owners can submit arbitrary client `createdAt` / `updatedAt` on `items/{itemId}` create/update, and mutate `createdAt` when unlocked; additionally, `AddItemBottomSheetFragment` bypasses `ItemRepository.createItem` and omits `updatedAt`, `maxDuration`, and `securityDeposit`.
- **Recommended Correction:** Route `AddItemBottomSheetFragment` through `ItemRepository.createItem`, enforce `createdAt == request.time && updatedAt == request.time` on `items` `create`, enforce `request.resource.data.createdAt == resource.data.createdAt && request.resource.data.updatedAt == request.time` on `items` `update` (preserving legacy items lacking `createdAt`), and validate `availableUntilMillis > availableFromMillis` when scheduled modes are used.

---

### Informational Observations

#### CRIT-3-I1: Post-Create Immutability and Legacy Placeholder Filtering Already Working Well
- **Files & Lines:**
  - [firestore.rules](file:///C:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L262-L290)
  - [ExchangeTimePresenter.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/ui/ExchangeTimePresenter.kt#L36-L49)
  - [ActivityHelper.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/util/ActivityHelper.kt#L32-L71)
- **Observation:** Post-creation `exchanges` updates strictly constrain `affectedKeys()`, blocking any alteration of `title`, `priceLabel`, `isFree`, `securityDeposit`, `pickupSpot`, `duration`, `requestedDurationMillis`, `expectedReturnDate`, `borrowerNote`, `createdAt`, `itemId`, `ownerUid`, and `borrowerUid`. Likewise, `ExchangeTimePresenter` and `ActivityHelper` safely filter `"Today, 5:00 PM"` and `"Just now"` strings and handle missing legacy timestamps without errors.
- **Implementation Note on `FieldValue.serverTimestamp()` + Local Cache:** `ExchangeRepository.parseTimestampMillis` (`lines 921–930`) already supports `com.google.firebase.Timestamp`, `Date`, and `Number`. When migrating writes to `FieldValue.serverTimestamp()`, local optimistic cache (`updateLocalExchangeCacheLocked`, `addBorrowRequest`) and snapshot listeners should treat pending local server-timestamp snapshots safely (e.g., retaining local pending fallback or using `DocumentSnapshot.ServerTimestampBehavior.ESTIMATE` until the server commit snapshot arrives) so UI lists and sorting remain glitch-free offline/online.

---

## 7. Existing Functionality & Compatibility Assessment

- **QR Handover & Manual OTP (CRIT-2):** Unaffected. Adding `handoverAt: FieldValue.serverTimestamp()` and matching rules (`handoverAt == request.time`) fits inside the existing `BORROWED` branch in `firestore.rules` alongside `handoverVerifiedPin`, `handoverVerificationMethod`, and `hasMatchingHandoverPin(...)`.
- **CRIT-1 Atomic Item Locking:** Unaffected. `isAcceptingExchangeWithAtomicItemLock`, `isCompletingReturnWithAtomicItemUnlock`, and `isCancellingLockedExchangeWithAtomicItemUnlock` remain intact; `items` `updatedAt == request.time` works in both `WriteBatch` and `runTransaction` because all operations in the same atomic commit share the exact same `request.time`.
- **Borrowing Duration & Overdue Calculations:** Existing UI chips in `BorrowConfirmBottomSheetFragment` match `TimeManagementHelper` (`6h`, `1d`, `2d`, `3d`, `7d`, `Flexible`). Validating against `items/{itemId}.maxDuration` in Firestore rules preserves all valid selections cleanly.
- **Pause/Resume & Notifications:** Unaffected (`NotificationRepository` formats due dates from `ExchangeTimePresenter` without reading `updatedAt` directly; note `NotificationRepository.publishExchangeNotification` during `CONFIRM_HANDOVER` should pass the handover timestamp estimate/server value so notifications display accurate due times).
- **Cloud Functions Necessity:** **Not required** for exchange term validation, server timestamps (`createdAt`, `acceptedAt`, `handoverAt`, `returnInitiatedAt`, `completedAt`, `cancelledAt`, `updatedAt`), or due-date integrity (`handoverAt + requestedDurationMillis`). Only automatic background `BORROWED -> OVERDUE` status promotion or server-authoritative elapsed-time checks independent of a user's phone clock genuinely require Cloud Functions / Blaze infrastructure, and can reasonably be deferred for this college project.

---

## 8. Legacy Compatibility Considerations

1. **Legacy Exchanges Already in Firestore:** Pre-CRIT-3 documents may have numeric millisecond `createdAt`/`updatedAt` (rather than Firestore `Timestamp`), may lack `requestedDurationMillis`, `handoverAt`, `acceptedAt`, `returnInitiatedAt`, `completedAt`, or `cancelledAt`, and may have legacy `pin` on parent `exchanges/{id}` (handled by CRIT-2).
   - **Rule Requirements:** Rules on `allow update` must preserve legacy reads/updates by checking `!('handoverAt' in resource.data)` (not requiring pre-existing legacy docs to already have `Timestamp` `createdAt` or `handoverAt` before permitting `-> BORROWED`, `-> RETURN_PENDING`, `-> COMPLETED`, or `-> CANCELLED`).
   - **Client Parsing Requirements:** `ExchangeRepository.parseTimestampMillis` (`lines 921–930`) already handles both numeric epoch millis and Firestore `Timestamp`! Updating `ExchangeItem` with optional `handoverAtMillis: Long?` (and preferring `handoverAtMillis`, falling back to `updatedAtMillis` *only* when `handoverAtMillis == null && status in [BORROWED, OVERDUE]`) keeps legacy exchanges functional and prevents false `OVERDUE` states when `requestedDurationMillis` is missing.
2. **Legacy Items (`items/{itemId}`):** Items written via `AddItemBottomSheetFragment` or older seeds might omit `priceLabel`, `isFree`, `securityDeposit`, `pickupSpot`, `maxDuration`, or `updatedAt`. Any cross-check in `exchanges` `allow create` should use `.get(field, defaultValue)` matching `ItemRepository.mapToCampusItem` defaults—**note carefully** that `ItemRepository` currently defaults `pickupSpot` to `"Campus Library"` ([ItemRepository.kt:290](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ItemRepository.kt#L290)) while `ExchangeRepository` defaults it to `"Main Library"` ([ExchangeRepository.kt:1047](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L1047)); those defaults should match before enforcing strict equality on legacy items!

---

## 9. Missing Tests Identified

Inspection of [ExchangeRepositoryTest.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/test/java/com/borrowbuddy/app/ExchangeRepositoryTest.kt), [TimeManagementHelperTest.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/test/java/com/borrowbuddy/app/TimeManagementHelperTest.kt), [ExchangeTimePresenterTest.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/test/java/com/borrowbuddy/app/ExchangeTimePresenterTest.kt), [crit1.lock.test.mjs](file:///C:/Projects/BorrowBuddy%20-%20Copy/rules-test/crit1.lock.test.mjs), [crit2.pin.test.mjs](file:///C:/Projects/BorrowBuddy%20-%20Copy/rules-test/crit2.pin.test.mjs), and [Crit1FirestoreEmulatorTest.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/androidTest/java/com/borrowbuddy/app/Crit1FirestoreEmulatorTest.kt) shows that **zero** Firestore rules or Android emulator tests currently verify term validation or timestamp integrity. Missing test scenarios:

1. **Forged Exchange Terms on Creation (Rules Emulator):** Rejecting borrow requests where `priceLabel`, `isFree`, `securityDeposit`, `pickupSpot`, `title`, or `duration` differs from `items/{itemId}`, or where `requestedDurationMillis <= 0` or exceeds `items/{itemId}.maxDuration` (for each policy: `A Few Hours`, `1 Day`, `Up to 2 days`, `Up to 3 days`, `1 Week`, `Flexible`).
2. **Term Immutability Across All Updates (Rules Emulator):** Explicit negative tests confirming neither borrower nor owner can alter `priceLabel`, `isFree`, `securityDeposit`, `pickupSpot`, `duration`, `requestedDurationMillis`, `expectedReturnDate`, `borrowerNote`, or `createdAt` during `ACCEPT`, `DECLINE`, `CANCEL`, `BORROWED`, `RETURN_PENDING`, or `COMPLETED`.
3. **Scheduled Availability Window Enforcement (Rules Emulator):** Rejecting direct Firestore exchange creation for `UPCOMING` (`now < availableFromMillis`) and `EXPIRED` (`now >= availableUntilMillis`) `DATE_RANGE`/`TIME_WINDOW` items.
4. **Arbitrary & Spoofed Timestamps (Rules Emulator):** Rejecting `create` or `update` where `createdAt`, `updatedAt`, `acceptedAt`, `handoverAt`, `returnInitiatedAt`, `completedAt`, or `cancelledAt` uses a client epoch integer/past/future timestamp instead of `serverTimestamp()` (`request.time`).
5. **Pre-Seeded or Tampered Handover Timestamp / `handoverDate` (Rules Emulator):** Rejecting `handoverAt` on `create` or `ACCEPT`; rejecting `BORROWED` updates missing `handoverAt == request.time`; rejecting attempts to overwrite `handoverAt` during `RETURN_PENDING` or `COMPLETED`; rejecting forged/pre-seeded `handoverDate`.
6. **Legacy Compatibility (Rules Emulator + Unit + Instrumentation):** Verifying pre-CRIT-3 seeded exchanges (numeric millis `updatedAt`, missing `handoverAt`/`acceptedAt`/`requestedDurationMillis`, legacy parent `pin`) still complete handover (CRIT-2), return, and unlock (CRIT-1) cleanly without false `OVERDUE` classification.
7. **Handover vs Return Timestamp Separation (JVM Unit + Android Emulator):** Verifying `resolveHandoverAtMillis` preserves server `handoverAtMillis` across `BORROWED -> RETURN_PENDING -> COMPLETED` without shifting when `updatedAtMillis` changes, and verifying `addBorrowRequest` uses `latestItem` snapshot terms when item metadata changed right before request submission.
8. **CRIT-1 & CRIT-2 Regression:** Verifying atomic lock/unlock batches and isolated `secrets/handover` PIN verification continue passing with `serverTimestamp()` in the same transactions/batches.

---

## 10. Closure Assessment

**CRIT-3 CANNOT be closed yet; implementation is required.**

To close CRIT-3 for this project safely without introducing Cloud Functions or breaking CRIT-1/CRIT-2:
1. Enforce server-side exchange term matching, duration bounds, scheduled window checks, and `request.time` server timestamp rules in `firestore.rules` (for `exchanges` and `items`).
2. Add immutable `FieldValue.serverTimestamp()` lifecycle timestamps (especially `handoverAt` at `CONFIRM_HANDOVER`) in `ExchangeRepository` and `ItemRepository`, refresh exchange snapshot terms from `latestItem` in `addBorrowRequest`, and update `ExchangeRepository.resolveHandoverAtMillis` to use dedicated `handoverAtMillis` while preserving controlled legacy compatibility.
3. Add a dedicated CRIT-3 Firestore Rules Emulator test suite, extend JVM unit tests, and extend Android Firebase Emulator integration tests while verifying CRIT-1 and CRIT-2 regressions pass cleanly.
