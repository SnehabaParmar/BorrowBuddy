# CRIT-3 Final Security Verification Report: Exchange Terms and Server-Authoritative Timestamps

**Status:** Complete & Verified Locally (Rules NOT Deployed)  
**Target Environment:** Local JVM, Firebase Firestore Rules Emulator, and Android Firebase Emulator (`Medium_Phone_API_37.0`)  

> [!IMPORTANT]
> All verification results in this report reflect **local emulator and unit/instrumentation test execution** (`demo-borrowbuddy` rules emulator and `borrowbuddy-420fd` local Auth/Firestore emulators). Firestore security rules (`firestore.rules`) have **not** been deployed to production Firebase, and passing emulator tests do not replace final staging/production deployment verification.

---

## 1. Original CRIT-3 Findings Summary

As documented in [CRIT3_TERMS_TIMESTAMP_SECURITY_AUDIT.md](file:///C:/Projects/BorrowBuddy%20-%20Copy/docs/CRIT3_TERMS_TIMESTAMP_SECURITY_AUDIT.md), the initial CRIT-3 audit identified the following risks across exchange terms and timestamps:

1. **Unvalidated Exchange Snapshot Terms at Creation (High):** Clients could supply arbitrary or stale pricing, security deposits, pickup locations, titles, categories, duration labels, `requestedDurationMillis`, or blank `expectedReturnDate` when creating `exchanges/{exchangeId}` documents.
2. **Duration Policy Mismatches (Low):** Minimum borrow durations (`1 ms` vs `2 hours` in UI) and `"Flexible"` upper bounds differed across the UI, `TimeManagementHelper`, `ExchangeRepository`, and rules.
3. **Client-Controlled `updatedAt` & Overloaded Deadline Anchor (Critical):** `firestore.rules` did not validate `createdAt` or `updatedAt` against `request.time`, and `ExchangeRepository.resolveHandoverAtMillis()` derived handover time from `updatedAtMillis`, allowing participants to forge deadlines or lose handover anchors on later `RETURN_PENDING` / `COMPLETED` transitions.
4. **Missing Dedicated Milestone Timestamps & Unconstrained `handoverDate` (High / Medium):** No immutable server-stamped lifecycle milestones (`acceptedAt`, `declinedAt`, `handoverAt`, `returnInitiatedAt`, `completedAt`, `cancelledAt`) existed, and `handoverDate` could be pre-seeded at create.
5. **Follow-up Phase 2B Review Findings (Low L-1 & L-2):**
   - **L-1:** Explicit `null` values in legacy `handoverDate` or milestone fields could cause `!('<field>' in resource.data)` / `resource.data.get('handoverDate', '') == ''` to fail legitimate transitions.
   - **L-2:** Rules emulator tests lacked explicit `null`-timestamp assertions and negative `updatedAt` / overwrite assertions on several individual transitions.

---

## 2. Changes Across CRIT-3 Phases (1, 2A, 2B, 2C)

### Phase 1: Exchange Terms & Duration Integrity
- Updated [ExchangeRepository.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt) (`addBorrowRequest`, `resolveRemoteBorrowSnapshot`, `validateRequestedBorrowDuration`, `validateRemoteBorrowDuration`) to re-fetch `latestItem` from Firestore, rebuild all snapshot terms from the server item, and enforce `[2 hours, policyMax]` (with `7 days` cap for `"Flexible"` and `"1 Week"`, matching [TimeManagementHelper.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/util/TimeManagementHelper.kt)).
- Updated [firestore.rules](file:///C:/Projects/BorrowBuddy%20-%20Copy/firestore.rules) (`hasValidExchangeTermsMatchingItem`, `maxBorrowDurationMillisForPolicy`, `matchesExpectedPickupSpot`) to enforce server-side matching against `items/{itemId}`, duration integer bounds, and required `expectedReturnDate` (`1..160` non-blank chars).
- Added emulator rules tests in [crit3.terms.test.mjs](file:///C:/Projects/BorrowBuddy%20-%20Copy/rules-test/crit3.terms.test.mjs).

### Phase 2A: Lifecycle Timestamp Model, Parsing & Read-Side Integration
- Extended [ExchangeItem.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeItem.kt#L50-L59) with six nullable milestone fields defaulting to `null`: `acceptedAtMillis`, `declinedAtMillis`, `handoverAtMillis`, `returnInitiatedAtMillis`, `completedAtMillis`, and `cancelledAtMillis`.
- Updated [ExchangeRepository.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt):
  - `mapToExchangeItem()` parses all six lifecycle timestamps across `Timestamp`, `Date`, and legacy numeric millis (`<= 0L` / malformed safely map to `null`).
  - `docToExchangeItem()` reads snapshots with `DocumentSnapshot.ServerTimestampBehavior.ESTIMATE`.
  - Borrow/lend listener sorting uses `resolveSnapshotSortTimestampMillis()` so pending server timestamps never collapse to `0L` and sink to the bottom.
  - `resolveHandoverAtMillis()` prefers `handoverAtMillis` on `BORROWED`/`OVERDUE`, falls back to `updatedAtMillis` only when `handoverAtMillis` is absent, and returns `null` for non-active statuses while preserving `handoverAtMillis` on completed `ExchangeItem` history.
- Updated [ActivityHelper.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/util/ActivityHelper.kt#L36-L54) (`resolveNumericActivityTimestampMillis`) to resolve per-status milestone timestamps before falling back to `updatedAtMillis` and `createdAtMillis`.

### Phase 2B: Server-Authoritative Writes & Firestore Rules
- Updated [ExchangeRepository.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt):
  - `addBorrowRequest()` -> `exchangeToFirestoreMap()` writes `createdAt = FieldValue.serverTimestamp()`, `updatedAt = FieldValue.serverTimestamp()`, `handoverDate = ""`, omits `pin`, and emits no pre-seeded milestones.
  - `performStatusTransition()` -> `buildFirestoreTransitionUpdates()` writes `updatedAt = FieldValue.serverTimestamp()` and the single transition milestone (`acceptedAt`, `declinedAt`, `handoverAt`, `returnInitiatedAt`, `completedAt`, `cancelledAt`) using `FieldValue.serverTimestamp()`, without touching `createdAt` or prior milestones.
  - `applyMilestoneTimestampToLocalExchange()` populates only temporary in-memory optimistic state (`updatedServerExchange`, `remoteBorrowMap`, `remoteLendMap`, `exchangeList`) and never persists client clocks to Firestore.
- Updated [firestore.rules](file:///C:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L272-L418) to require `request.time` on `create` (`createdAt`, `updatedAt`, no milestones/pre-seeded `handoverDate`) and per-transition `affectedKeys().hasOnly(...)` + `updatedAt == request.time` + target milestone `== request.time` on `update`.
- Added [crit3.timestamps.test.mjs](file:///C:/Projects/BorrowBuddy%20-%20Copy/rules-test/crit3.timestamps.test.mjs), updated [crit1.lock.test.mjs](file:///C:/Projects/BorrowBuddy%20-%20Copy/rules-test/crit1.lock.test.mjs), [crit2.pin.test.mjs](file:///C:/Projects/BorrowBuddy%20-%20Copy/rules-test/crit2.pin.test.mjs), [crit3.terms.test.mjs](file:///C:/Projects/BorrowBuddy%20-%20Copy/rules-test/crit3.terms.test.mjs), [package.json](file:///C:/Projects/BorrowBuddy%20-%20Copy/rules-test/package.json), [ExchangeRepositoryTest.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/test/java/com/borrowbuddy/app/ExchangeRepositoryTest.kt), and [Crit1FirestoreEmulatorTest.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/androidTest/java/com/borrowbuddy/app/Crit1FirestoreEmulatorTest.kt).

### Phase 2C: Hardening (L-1), Expanded Negative Coverage (L-2) & Full Verification
- **L-1 Resolved ([firestore.rules](file:///C:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L272-L420)):**
  - Added `isUnsetTimestampField(data, fieldName)` using `data.get(fieldName, null) == null` so legacy documents with absent **or explicitly `null`** milestone fields can still populate that milestone once with `request.time`, while any already-populated non-null milestone remains immutable and client-supplied `null` updates remain rejected (`null == request.time` is `false`).
  - Updated `-> BORROWED` `handoverDate` check so absent, `""`, or legacy `null` `handoverDate` can transition to a valid string `<= 40` chars without permitting client `null` or overwriting non-blank strings.
- **L-2 Resolved ([crit3.timestamps.test.mjs](file:///C:/Projects/BorrowBuddy%20-%20Copy/rules-test/crit3.timestamps.test.mjs)):**
  - Expanded Test 1 to cover omitted `createdAt`/`updatedAt`, explicit `null` for `createdAt`, `updatedAt`, `handoverDate`, and pre-seeded `null` for all six milestone keys.
  - Added Test 8 (table-driven negative matrix across all 6 transitions: `ACCEPT`, `DECLINE`, `BORROWED`, `RETURN_PENDING`, `COMPLETED`, `CANCELLED`) verifying missing/null/numeric/arbitrary-Timestamp milestone, missing/null/numeric/arbitrary-Timestamp `updatedAt`, unrelated milestone injection, and overwriting/deleting existing milestones.
  - Added Test 9 verifying legacy explicit-null milestone and `handoverDate: null` transitions + immutability once populated.
- **Android Integration Expanded ([Crit1FirestoreEmulatorTest.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/androidTest/java/com/borrowbuddy/app/Crit1FirestoreEmulatorTest.kt#L672-L828)):**
  - Extended `scenario9` to verify `docToExchangeItem()` read-side integration (`calculateEffectiveDueAtMillis == handoverAt + requestedDurationMillis`, completed `handoverAtMillis` retained, `resolveHandoverAtMillis` returns `null`, `ActivityHelper` uses `completedAt`, and `ExchangeTimePresenter` does not mark `COMPLETED` as overdue).
  - Added `scenario10_declineAndLockedCancelBranchesWriteServerTimestamps` covering `DECLINE` (`declinedAt`) and locked `CANCEL` (`cancelledAt` + preserved `acceptedAt` + CRIT-1 item unlock). Raised `TIMEOUT_SECONDS` from `20L` to `45L` for reliable cold emulator execution.

### Post-Review Targeted Hardening (Scheduled Availability & `handoverDate` Regression)
- **Scheduled Item Availability Enforcement ([firestore.rules](file:///C:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L58-L115)):**
  - Added `isValidOptionalEpochMillis()`, `hasValidAndActiveScheduledWindow()`, `isItemWithinScheduledAvailability()`, and split `isItemBaseAvailableAndUnlocked()` from `isItemAvailableAndUnlocked()` with zero additional document reads.
  - At **borrow request creation (`allow create`)**, `isItemAvailableAndUnlocked` verifies `isAvailable == true`, empty `activeExchangeId`, and `isItemWithinScheduledAvailability`:
    - `MANUAL` (or omitted/blank/non-string `availabilityMode`) ignores scheduled bounds (`availableFromMillis`/`availableUntilMillis`), keeping legacy and always-available listings working.
    - `DATE_RANGE` and `TIME_WINDOW` evaluate against server `request.time.toMillis()` with **inclusive start** (`nowMs >= availableFromMillis`), **exclusive end** (`nowMs < availableUntilMillis`), and optional open-start / open-end support when a bound is omitted or `null`.
    - Invalid or contradictory bounds (non-integer, `<= 0`, or `availableUntilMillis <= availableFromMillis`) fail closed (`rejected`).
  - At **owner acceptance (`ACCEPT -> HANDOVER_PENDING`)**, `isAcceptingExchangeWithAtomicItemLock` calls `isItemBaseAvailableAndUnlocked` (`isAvailable == true`, empty `activeExchangeId`) paired with atomic lock acquisition, matching `ExchangeRepository.performStatusTransition(ACCEPT)` so a legitimate pending request submitted within the window can still be accepted if the owner responds later.
- **Additional Regression Tests:**
  - Added Test 8 in [crit3.terms.test.mjs](file:///C:/Projects/BorrowBuddy%20-%20Copy/rules-test/crit3.terms.test.mjs#L621-L826) covering pre-start rejection, start-inclusive & end-exclusive live `request.time` transitions, active `DATE_RANGE`/`TIME_WINDOW` & open-bound creation, `MANUAL`/legacy stale-bound compatibility, malformed/contradictory bounds failing closed, and post-window acceptance + competing lock rejection.
  - Extended Tests 4 and 9 in [crit3.timestamps.test.mjs](file:///C:/Projects/BorrowBuddy%20-%20Copy/rules-test/crit3.timestamps.test.mjs#L411-L449,L1093-L1119) to verify rejecting overwrites of an already-populated `handoverDate` during `BORROWED` and supporting legacy `handoverDate: null` exchanges completing `BORROWED` either untouched (`null`) or upgraded (`"Just now"`).

---

## 3. Lifecycle Timestamp Integrity & Firestore Rules Guarantees

| Event / Transition | Server Timestamp Written (`ExchangeRepository`) | Firestore Rules Enforcement (`firestore.rules`) |
|---|---|---|
| Request Created (`AWAITING_RESPONSE`) | `createdAt`, `updatedAt` (`FieldValue.serverTimestamp()`) | `createdAt == request.time`, `updatedAt == request.time`, zero milestones (`!('field' in data)`), empty/absent `handoverDate` |
| Owner `ACCEPT` (`-> HANDOVER_PENDING`) | `acceptedAt`, `updatedAt` | `affectedKeys().hasOnly(['status', 'currentStepIndex', 'updatedAt', 'acceptedAt'])`, `isUnsetTimestampField(resource.data, 'acceptedAt')`, `== request.time` + CRIT-1 lock |
| Owner `DECLINE` (`-> DECLINED`) | `declinedAt`, `updatedAt` | `affectedKeys().hasOnly(['status', 'currentStepIndex', 'updatedAt', 'declinedAt'])`, `isUnsetTimestampField(resource.data, 'declinedAt')`, `== request.time` |
| Owner `CONFIRM_HANDOVER` (`-> BORROWED`) | `handoverAt`, `updatedAt` | `affectedKeys().hasOnly(['status', 'currentStepIndex', 'updatedAt', 'handoverAt', 'handoverDate', 'handoverVerifiedPin', 'handoverVerificationMethod'])`, `isUnsetTimestampField(resource.data, 'handoverAt')`, `== request.time` + CRIT-2 PIN |
| Borrower `INITIATE_RETURN` (`-> RETURN_PENDING`) | `returnInitiatedAt`, `updatedAt` | `affectedKeys().hasOnly(['status', 'currentStepIndex', 'updatedAt', 'returnInitiatedAt'])`, `isUnsetTimestampField(resource.data, 'returnInitiatedAt')`, `== request.time` |
| Owner `CONFIRM_RETURN` (`-> COMPLETED`) | `completedAt`, `updatedAt` | `affectedKeys().hasOnly(['status', 'currentStepIndex', 'updatedAt', 'completedAt'])`, `isUnsetTimestampField(resource.data, 'completedAt')`, `== request.time` + CRIT-1 unlock |
| Borrower `CANCEL` (`-> CANCELLED`) | `cancelledAt`, `updatedAt` | `affectedKeys().hasOnly(['status', 'currentStepIndex', 'updatedAt', 'cancelledAt'])`, `isUnsetTimestampField(resource.data, 'cancelledAt')`, `== request.time` + CRIT-1 unlock when locked |

- **`createdAt` Immutability:** Never included in any transition's `affectedKeys()` allowlist.
- **`handoverAt` Preservation:** Cannot be overwritten or deleted during `RETURN_PENDING` or `COMPLETED` (`firestore.rules` + `ExchangeRepository` never touches it outside `CONFIRM_HANDOVER`).

---

## 4. CRIT-1, CRIT-2, and Legacy Compatibility

- **CRIT-1 Preserved:** Atomic item locking on `ACCEPT` and atomic unlocking on `COMPLETED` and locked `CANCEL` (`ACCEPTED`/`HANDOVER_PENDING`) remain enforced atomically inside transactions/rules.
- **CRIT-2 Preserved:** Borrower-only `exchanges/{exchangeId}/secrets/handover` isolation, atomic secret creation, parent `pin` exclusion/immutability, and server-side QR (`QR_SCAN`) / OTP (`MANUAL_OTP`) verification remain intact.
- **Legacy Compatibility:** Pre-Phase-2 documents missing `requestedDurationMillis`, missing milestone fields, storing numeric `createdAt`/`updatedAt`, storing legacy parent `pin`, or even containing explicit `null` milestone / `handoverDate` fields remain readable and updatable without fabricating historical timestamps or deadlined overdue states.

---

## 5. Full Local Verification Results

1. **Firestore Rules Emulator Suite** (`npm --prefix rules-test test` inside `firebase emulators:exec --only firestore --project demo-borrowbuddy`):
   - **Total:** **41 passed, 0 failed, 0 skipped**
     - [crit1.lock.test.mjs](file:///C:/Projects/BorrowBuddy%20-%20Copy/rules-test/crit1.lock.test.mjs): **16 passed, 0 failed**
     - [crit2.pin.test.mjs](file:///C:/Projects/BorrowBuddy%20-%20Copy/rules-test/crit2.pin.test.mjs): **8 passed, 0 failed**
     - [crit3.terms.test.mjs](file:///C:/Projects/BorrowBuddy%20-%20Copy/rules-test/crit3.terms.test.mjs): **8 passed, 0 failed**
     - [crit3.timestamps.test.mjs](file:///C:/Projects/BorrowBuddy%20-%20Copy/rules-test/crit3.timestamps.test.mjs): **9 passed, 0 failed**

2. **JVM Unit Test Suite** (`.\gradlew.bat testDebugUnitTest --no-daemon` with Android Studio JBR):
   - **Total:** **263 passed, 0 failed, 0 errors, 0 skipped** across **25** test files (including [ExchangeRepositoryTest.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/test/java/com/borrowbuddy/app/ExchangeRepositoryTest.kt), [ActivityHelperTest.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/test/java/com/borrowbuddy/app/ActivityHelperTest.kt), [ExchangeTimePresenterTest.kt](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/src/test/java/com/borrowbuddy/app/ExchangeTimePresenterTest.kt)).

3. **APK & AndroidTest Compilation** (`assembleDebug`, `compileDebugAndroidTestKotlin`):
   - **BUILD SUCCESSFUL** ([app-debug.apk](file:///C:/Projects/BorrowBuddy%20-%20Copy/app/build/outputs/apk/debug/app-debug.apk)).

4. **Android Firebase Emulator Instrumentation Tests** (`Crit1FirestoreEmulatorTest` on `Medium_Phone_API_37.0(AVD)` against local Auth `9099` and Firestore `8080` emulators):
   - **Total:** **10 passed, 0 failed, 0 errors, 0 skipped** (`scenario1` through `scenario10`).

---

## 6. Remaining Limitations & Open Findings

- **Critical / High / Medium / Low Findings in CRIT-3 Scope:** **None remaining.** Phase 2B Low findings (`L-1`, `L-2`) and scheduled availability enforcement (`CRIT-3-M2` / `M-1`) are resolved and verified locally.
- **Architectural / Out-of-Scope Limitations:**
  - Scheduled availability bounds in `firestore.rules` enforce request creation (`allow create`), while `items/{itemId}` owner writes still rely on client `ItemRepository` validation for `availableUntilMillis > availableFromMillis` and client-supplied `createdAt`/`updatedAt`.
  - `notifications/{notificationId}` timestamps and payload text (`isExchangeNotificationPair`) remain client-supplied outside CRIT-3's `exchanges` lifecycle contract, and `/users/{userId}` whitelist hardening remains outside CRIT-1/2/3.
  - Live `BORROWED -> OVERDUE` UI state remains evaluated against the viewer's device clock (`System.currentTimeMillis()`) without Cloud Functions on Firebase Spark, though the underlying `handoverAt` anchor, `requestedDurationMillis`, and `returnInitiatedAt` are server-authoritative.
  - Android instrumentation execution in this Windows environment required `adb reverse` (`8080`, `9099`) and `emulatorHost=127.0.0.1` alongside Android Studio's JBR.

---

## 7. Deployment Readiness

- **Readiness Assessment:** Local emulator and JVM verification (`41` rules tests, `263` JVM unit tests, `10` Android emulator tests, `assembleDebug`) passed across CRIT-1, CRIT-2, and CRIT-3, making [firestore.rules](file:///C:/Projects/BorrowBuddy%20-%20Copy/firestore.rules) ready for staged/demo Firebase deployment. Full public campus production rollout would still require out-of-scope backend/auth/items/notifications hardening beyond CRIT-3 and verification in a deployed Firebase environment.
- **Current Production State:** Firestore security rules remain **UNDEPLOYED**, Firebase Console was not accessed, and no Git operations were performed. Deploy updated `firestore.rules` cleanly before rolling out clients relying on Phase 2B timestamp contracts (updated `firestore.rules` remains backward-compatible with legacy exchange records).
