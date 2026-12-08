# BorrowBuddy — Comprehensive Security & Trust Audit Report

**Audit Date:** December 6, 2026  
**Audit Type:** Strictly Read-Only Static Code, Architecture, Configuration & Rules Audit  
**Repository Target:** BorrowBuddy Android Application (`com.borrowbuddy.app`)  
**Prepared For:** Pre-Deployment / Pre-Demo Security & Accountability Review  

> **Deployment Verification Notice:** All Firebase findings in this report reflect **local repository artifacts** (`firestore.rules`, `storage.rules`, `firebase.json`) as of inspection time. Because this audit was strictly read-only with no external Firebase or Cloudinary queries, **live deployed Firebase rules, Firebase Auth console policies, Firebase App Check state, and remote Cloudinary upload preset restrictions could not be independently verified** (see Section 16).

---

## 1. Executive Summary

BorrowBuddy demonstrates thoughtfully structured **data isolation** in several foundational areas compared to typical student marketplace prototypes:
- Private account fields (`email`, `accountStatus`, `createdAt`) are separated into `/users/{userId}` while public peer profiles live in `/public_profiles/{userId}`, enforced by both repository mappers and strict field whitelists in local `firestore.rules`.
- Campus verification (`isVerifiedCampusStudent`) defaults to `false` and cannot be self-promoted by clients in local `firestore.rules`.
- Exchange reads and updates in `firestore.rules` enforce participant-only (`ownerUid` / `borrowerUid`) visibility, prohibit `delete`, and enforce server-side status transitions and handover PIN verification (`handoverVerifiedPin == resource.data.pin`) alongside default-deny catch-all rules.
- No Cloudinary API Secret or private signing credential exists in the Android client source code, and device GPS coordinates remain strictly transient in memory without Firestore persistence.

However, the audit identified **3 Critical**, **5 High**, **8 Medium**, and **4 Low / Informational** security, integrity, and accountability gaps where trust relies on **client-side checks or unimplemented UI flows** rather than atomic server-side enforcement:
1. **Unprotected Item Integrity & Raceable Booking/Acceptance (Critical):** Local `firestore.rules` allows an item owner to reset `isAvailable = true`, clear `activeExchangeId`, alter terms, or `delete` `items/{itemId}` while an active exchange (`HANDOVER_PENDING`, `BORROWED`, `OVERDUE`, `RETURN_PENDING`) is in progress. Conversely, `exchanges` creation/acceptance rules do not verify item availability or active locks, and `ExchangeRepository.addBorrowRequest` performs pre-checks outside a transaction.
2. **Pre-Handover PIN Readable by Item Owner (Critical):** The borrower generates the 4-digit handover `pin` client-side and stores it in plaintext inside `exchanges/{exchangeId}`. Because `firestore.rules` grants full document read access to `ownerUid`, an adversarial owner can read the PIN directly from Firestore and execute `CONFIRM_HANDOVER` (`BORROWED`) without meeting the borrower physically.
3. **Forgeable Exchange Terms, Deadlines & Timestamps (Critical):** `firestore.rules` does not cross-check pricing, deposit, pickup spot, or `requestedDurationMillis` against `items/{itemId}` on `exchanges` creation, and permits arbitrary client-supplied `updatedAt` values on status transitions (used as the anchor for overdue calculations) without checking `request.time`.
4. **Account Standing & Campus Identity Unenforced (High):** Anyone with any email format can register and browse all `public_profiles`, `items`, and `campus_requests` without email domain validation or Firebase email verification; `users/{userId}` lacks a field whitelist (letting users overwrite `accountStatus`); `SplashActivity` does not reload/check disabled accounts on launch.
5. **Non-Functional Safety & Reputation Trust Layer (High):** "Report Student" and "Block Student" in `StudentProfileActivity` are pure UI `Toast` stubs with zero persistence or enforcement; peer ratings are hardcoded `"★ 5.0"` or client-editable; Cloudinary relies on unverified remote unsigned presets and lacks URL domain pinning; and the exchange schema lacks immutable agreement consent and separated handover/return timestamps.

For a **controlled college-project UI demonstration** using unmodified clients and cooperative test accounts, the core borrowing flow works end-to-end. However, **safety moderation ("Report" / "Block") is visibly non-functional if tested live**, and **before any public campus rollout**, the Critical/High rules, Cloud Functions/atomic locks, email verification, and agreement/audit fixes below are mandatory.

---

## 2. Existing Security Architecture

| Layer | Current Mechanism | Enforcement Model | Observed Status |
| :--- | :--- | :--- | :--- |
| **Authentication** | Firebase Auth (`Email/Password`), `SplashActivity`, `LoginActivity`, `RegisterActivity`, `ForgotPasswordActivity`, `PrivacySecurityActivity` | Server-verified Firebase Auth tokens; no email verification or campus domain check | Active, missing email verification & status checks |
| **Firestore Access Control** | Local `firestore.rules` covering `users`, `public_profiles`, `items`, `campus_requests`, `exchanges`, `notifications` + default-deny | Server-enforced when deployed (deployment unverified) | Strong base isolation; lacks cross-document availability/term locks & timestamp validation |
| **Storage Rules vs Media Host** | `storage.rules` defines `avatars/{userId}/**`; app actually uploads to Cloudinary HTTPS (`CloudinaryUploader`) | Cloudinary unsigned presets (remote preset rules unverified); `storage.rules` unused by Kotlin code | Architectural divergence between `storage.rules`, `FIREBASE_SECURITY_PLAN.md`, and Kotlin clients |
| **Client Session State** | `clearSession` across `StudentProfileRepository`, `ItemRepository`, `ExchangeRepository`, `NotificationRepository`; generation tokens on async sync/listeners | Client-side in-memory & `SharedPreferences` cleanup | Properly isolates multi-account switches on same device |
| **Handover Verification** | QR (`BB_HANDOVER|<exchangeId>|<pin>`) via ML Kit Code Scanner + 4-digit PIN checked by `ExchangeRepository` transaction & `firestore.rules` | Hybrid: transition & PIN equality enforced by `firestore.rules`, but secret `pin` readable by owner | Prevents casual mistakes/borrower self-confirmation; does not block malicious owner |
| **Location Privacy** | `DeviceLocationManager` + `CampusLocationResolver` one-shot foreground lookups + canonical `CampusPickupLocationDirectory` | Client-side transient memory only (never stored in Firestore or prefs) | Properly privacy-preserving |
| **Trust & Moderation** | Public profile view (`StudentProfileActivity`), Report/Block dialogs, rating & completed counts | Pure UI stubs for Report/Block; hardcoded/local counts for ratings & peer stats | Incomplete / misleading UI |

---

## 3. Firebase Rules & Configuration Findings

### 3.1 Configuration Overview
- `firebase.json` configures `"firestore": { "rules": "firestore.rules" }` and `"storage": { "rules": "storage.rules" }`.
- No `firestore.indexes.json` exists in the repository despite 6 composite indexes specified in `FIRESTORE_DATABASE_SCHEMA.md`.
- `app/build.gradle.kts` uses `firebase-bom:33.2.0` (`firebase-auth`, `firebase-firestore`, `firebase-storage`) and `com.google.gms.google-services`. **Firebase App Check (`firebase-appcheck`) is not integrated.**

### 3.2 Collection-by-Collection Rule Analysis (`firestore.rules`)

| Collection / Rule | Read Control | Create Control | Update / Delete Control | Key Gaps Identified |
| :--- | :--- | :--- | :--- | :--- |
| **`/users/{userId}`** (lines 12–16) | `request.auth.uid == userId` | `request.auth.uid == userId` | `update`: `request.auth.uid == userId`; `delete: false` | **No field whitelist or immutable fields.** User can overwrite `accountStatus` (e.g., `"suspended"` -> `"active"`), `uid`, `email`, or `createdAt`. |
| **`/public_profiles/{userId}`** (lines 21–48) | `request.auth != null` | Whitelist of 8 keys; forbids `email`, `accountStatus`, `password`; `isVerifiedCampusStudent` must be `false`/omitted | Same 8-key whitelist; blocks modifying `isVerifiedCampusStudent`; `delete: false` | Unverified/arbitrary accounts can enumerate all student profiles. No string length or `photoUri` domain constraints. |
| **`/items/{itemId}`** (lines 81–106) | `request.auth != null` | `ownerUid == request.auth.uid` only | Owner can update any field except `ownerUid`; borrower can restore availability ONLY via `isBorrowerCancellingActiveExchange`. Owner can `delete` anytime. | **Owner can unpause, alter pricing/terms, or delete an item during an active `BORROWED`/`RETURN_PENDING` exchange.** `rating` and `completedLends` are writable by owner. No field validation on create. |
| **`/campus_requests/{requestId}`** (lines 109–122) | `request.auth != null` | `request.resource.data.uid == request.auth.uid` | Only creator (`resource.data.uid == request.auth.uid`) can update/delete | No schema/state/expiration validation on create (`state` could be invalid, `expirationHours` arbitrary). Peer helper fulfillment cannot update `state`/`helperUid`. |
| **`/exchanges/{exchangeId}`** (lines 125–198) | `ownerUid` or `borrowerUid` | `borrowerUid == auth.uid`, `ownerUid != auth.uid`, `status == 'AWAITING_RESPONSE'`, `currentStepIndex == 1`, 4-char `pin`, forbids `handoverVerifiedPin`/`Method`, verifies `items/{itemId}` owner match | Participant-only; locks `ownerUid`, `borrowerUid`, `itemId`, `pin`; enforces role-based state transitions & PIN equality for `BORROWED`; `delete: false` | Does **not** verify item is `isAvailable == true` or within schedule on create/accept; allows borrower to forge price/deposit/duration/timestamps/`handoverDate` on create; owner can read `pin` before handover; `updatedAt` unchecked against `request.time`; owner cannot cancel `HANDOVER_PENDING` no-show. |
| **`/notifications/{notificationId}`** (lines 201–229) | `recipientUid == request.auth.uid` | `senderUid == auth.uid`, `isRead == false`, verifies `isExchangeNotificationPair` or `isOwnerCompletionNotification` | Recipient can only set `isRead = true`; `delete: false` | Exchange participant can create notifications with forged `type`, `title`, or `description` (e.g., fake completion/decline) at any exchange status as long as `exchangeId` exists. |
| **`storage.rules`** (lines 7–31) | `avatars/{userId}/**`: `request.auth != null`; default-deny elsewhere | `request.auth.uid == userId`, `size < 5MB`, `image/.*` | Owner only; `delete` omits `request.resource` check | **Unused by current Android client**, which uploads to Cloudinary instead. Mismatch with `FIREBASE_SECURITY_PLAN.md` (`profile_photos/`, `item_photos/`). |

### 3.3 Documentation vs. Implementation Drift
- `FIREBASE_SECURITY_PLAN.md` and `FIRESTORE_DATABASE_SCHEMA.md` describe fields and rules (`items.status`, `public_profiles.rating/completedLends/completedBorrows`, `storage.rules` `profile_photos/` & `item_photos/`, Cloud Storage URLs, server timestamps) that differ significantly from the actual implemented `firestore.rules`, `storage.rules`, and Kotlin repositories (`items.isAvailable` + `availabilityMode`, `public_profiles` 8-field whitelist, Cloudinary URLs, numeric epoch millis timestamps). Relying on the older docs during future edits risks deploying incompatible rules.

---

## 4. Authentication & Session Findings

### 4.1 Trace of Auth Flows
- **Registration (`RegisterActivity.kt`):** Validates non-empty name, `Patterns.EMAIL_ADDRESS`, password `>= 6` chars, and confirm match. Calls `auth.createUserWithEmailAndPassword`, fires `user.updateProfile` (display name), and writes `users/{uid}` (`accountStatus = "active"`, `createdAt = Timestamp.now()`). On `users/{uid}` failure, calls `user.delete()` to prevent orphaned auth accounts (`lines 197–208`). Inside the success listener, writes `public_profiles/{uid}` (`isVerifiedCampusStudent = false`) **without awaiting its completion** (`line 178`), clears in-memory repository caches, and launches `MainActivity`.
- **Login (`LoginActivity.kt`):** Validates email format and password length `>= 6`, signs in with Firebase Auth, clears all 4 repository caches (`lines 123–126`), and starts `MainActivity`.
- **Startup Session Persistence (`SplashActivity.kt`):** Checks cached `FirebaseAuth.getInstance().currentUser != null` after a 2-second `Handler` delay (`lines 34–49`). Never invokes `currentUser.reload()`, does not verify `isEmailVerified`, and does not fetch or check `users/{uid}.accountStatus`.
- **Password Reset (`ForgotPasswordActivity.kt`):** Calls `auth.sendPasswordResetEmail(email)` (`line 78`). Exposes user-enumeration hints in toast messages (`FirebaseAuthInvalidUserException` -> `"No account found with this email"`, matching `LoginActivity.kt:138`).
- **Password Change (`PrivacySecurityActivity.kt`):** Calls `currentUser.updatePassword(newPass)` (`line 81`) and handles `FirebaseAuthRecentLoginRequiredException`. However:
  - Contains a hardcoded personal fallback email (`lines 46, 129`) when `currentUser?.email` and `profile.email` are blank.
  - When `auth.currentUser == null`, still displays a misleading `"Password Updated"` success dialog (`lines 112–123`).
- **Logout (`ProfileFragment.kt`):** Calls `clearSession` on all 4 repositories (`StudentProfileRepository`, `ItemRepository`, `ExchangeRepository`, `NotificationRepository`) before `auth.signOut()` (`lines 494–501`) and navigates to `WelcomeActivity` with `FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_CLEAR_TASK`.

### 4.2 Auth Enforcement Across Repositories
- **Online Enforcement:** In Android runtime where Firebase is initialized, `ItemRepository.createItem`, `updateItemAvailability`, `deleteItem`, `CampusRequestRepository.createRequest`, `markRequestFulfilled`, `ExchangeRepository.addBorrowRequest`, and `performStatusTransition` check `auth?.currentUser?.uid`.
- **Mock / Offline Fallback Paths:** `StudentProfileRepository` (`lines 807–818`), `ExchangeRepository` (`lines 1479–1521`), and `ItemRepository.updateItemAvailability` (`lines 807–828`) execute in-memory guest/offline state mutations when `firestore == null` or `auth == null` (intended for JVM unit tests) or in `StudentProfileRepository.updateCurrentUserProfileInternal` when `getActiveUid() == null` (**reachable even when Firebase is initialized if signed out**).

---

## 5. Repository & Data Protection Findings

| Repository | Positive Protections Observed | Vulnerabilities / Weaknesses |
| :--- | :--- | :--- |
| **`StudentProfileRepository`** | Strips private email in `getPublicStudentProfile`; omits `isVerifiedCampusStudent` in `buildPublicProfileUpdateMap`; `syncGeneration` + `getActiveUid()` checks prevent cross-account race leaks during sign-out/switch (`lines 777, 940–1013`). | Guest fallback path (`lines 807–818`) returns `onComplete(true)` when unauthenticated; hardcoded default profile with personal email (`lines 204–217, 857–883`); hardcoded `"★ 5.0"` ratings on remote peer profiles (`line 1304`); client-side local metrics (`lines 1321–1333`) undercount peers; `saveMigratedPublicProfile` lacks failure callback. |
| **`ItemRepository`** | Checks `ownerUid == currentUid` on create; filters non-`https://` image URLs on write/read (`campusItemToMap`, `mapToCampusItem`); clamps images to max 3; `validateOwnerAvailabilityToggle` blocks UI pause/resume during active exchanges. | Accepts arbitrary non-Cloudinary `https://` URLs; client-supplied `rating` and `completedLends` persisted without validation; `deleteItem` (`line 890`) never checks for active exchanges; `updateItemAvailability` relies solely on local `ExchangeRepository` cache (server `firestore.rules` permits owner override anytime). |
| **`ExchangeRepository`** | `resolveExchangeType` derives role strictly from UIDs; `performStatusTransition` uses `fs.runTransaction`, re-reads server snapshot pin/participants/status, rejects self-borrows and duplicate submissions; `pendingTransitionIds` prevents double-tap races. | `addBorrowRequest` availability & duplicate check (`lines 1156–1204`) is **non-atomic** outside a transaction; `ACCEPT` checks `isAvailable` in transaction client code but lacks matching server rule check; `updatedAt` (handover anchor) is overwritten on subsequent transitions and unvalidated in rules; `requestedDurationMillis` and pricing terms only validated client-side. |
| **`CampusRequestRepository`** | `createRequestInternal` validates auth UID, prevents UID impersonation, verifies active UID on callback (`lines 119–154`); `markRequestFulfilled` verifies `request.requesterUid == currentUid`. | `markRequestFulfilled` silently ignores failure/unauthorized callers (returns early with no callback); `listenActiveRequests` filters expired requests only on client (`normalizeActiveRequests`); rules allow arbitrary fields/expiration values on create. |
| **`NotificationRepository`** | Listener attaches `.whereEqualTo("recipientUid", uid)` and filters `expectedRecipientUid`; `listenerGeneration` prevents stale cross-account emission; `clearSession` wipes `SharedPreferences`; deterministic doc IDs avoid duplicates. | `parseTimestampMillis` lacks `isFinite()` guard (`lines 331–338`); `markAsRead` / `markAllAsRead` ignore Firestore failures; `buildLocalExchangeNotifications` (`line 807`) still uses raw `exchange.expectedReturnDate` rather than `ExchangeTimePresenter`. |

---

## 6. Borrowing Lifecycle Security Findings

```
BorrowConfirmSheet (borrower generates 4-digit PIN, picks duration)
   └─► ExchangeRepository.addBorrowRequest  [Non-atomic get()+set(); client-only duration/availability check]
         └─► AWAITING_RESPONSE (Step 1)
               ├─► Owner DECLINE / Borrower CANCEL ──► DECLINED / CANCELLED (Step 1)
               └─► Owner ACCEPT [Transaction checks items/{itemId}.isAvailable; sets isAvailable=false]
                     └─► HANDOVER_PENDING (Step 3)
                           ├─► Borrower CANCEL [Transaction restores items/{itemId} via isBorrowerCancellingActiveExchange]
                           └─► Owner CONFIRM_HANDOVER (QR or 4-digit PIN checked against stored pin in transaction + rules)
                                 └─► BORROWED (Step 4)  [updatedAt = now becomes handover anchor]
                                       ├─► Client-only clock check ─► Effective OVERDUE (never persisted to Firestore)
                                       └─► Borrower INITIATE_RETURN ──► RETURN_PENDING (Step 5) [overwrites updatedAt!]
                                             └─► Owner CONFIRM_RETURN ──► COMPLETED (Step 7) [restores items/{itemId}]
```

### Lifecycle Security Evaluation
1. **Can unauthorized users perform transitions?**
   - **Mostly Prevented Server-Side:** Local `firestore.rules` (`lines 151–195`) restricts every transition to `ownerUid` or `borrowerUid` matching `TRANSITION_SPECS` (`ACCEPT`/`DECLINE`/`CONFIRM_HANDOVER`/`CONFIRM_RETURN` for owner; `CANCEL`/`INITIATE_RETURN` for borrower).
2. **Can a borrower falsely mark an item as returned/completed?**
   - **Completion Prevented / Return-Pending Allowed:** Borrower **cannot** jump to `COMPLETED` (owner-only in `firestore.rules:184–186`). Borrower *can* transition `BORROWED`/`OVERDUE` -> `RETURN_PENDING`, requiring physical/manual confirmation by owner (`CONFIRM_RETURN`) to complete and restore item availability.
3. **Can a borrower or owner manipulate handover verification?**
   - **Borrower** cannot trigger `BORROWED` (`CONFIRM_HANDOVER` requires `ownerUid`).
   - **Owner CAN bypass physical handover:** Because `exchanges/{exchangeId}` includes `pin` in plaintext and `firestore.rules:127–129` allows the owner to read the entire document, a malicious owner can read the borrower's `pin` immediately upon request creation and submit `BORROWED` with `handoverVerifiedPin` matching `pin` without meeting the borrower.
4. **Can duration, deadline, and history timestamps be manipulated?**
   - **Yes (Critical):** `requestedDurationMillis`, `priceLabel`, `isFree`, `securityDeposit`, and `duration` are not cross-checked against `items/{itemId}` in `firestore.rules` on create. `updatedAt` (used as `handoverAtMillis` during `BORROWED`) has zero `request.time` validation in `firestore.rules`, enabling forged backdated/future deadlines on direct writes and making due times sensitive to device clock skew.
5. **Can duplicate or conflicting exchanges occur?**
   - **Yes (Critical):** Under `firestore.rules`, multiple borrowers (or even the same borrower via direct writes) can create concurrent `AWAITING_RESPONSE` exchanges for a paused, expired, or already-lent item, and a modified owner client/race condition can accept two exchanges simultaneously without checking `items/{itemId}.isAvailable`.
6. **Can owners rewrite completed exchanges?**
   - **Prevented Once Completed:** `firestore.rules` blocks `delete` (`line 197`) and permits updates *only* from `AWAITING_RESPONSE`, `ACCEPTED`, `HANDOVER_PENDING`, `BORROWED`, `OVERDUE`, or `RETURN_PENDING` (`lines 177–195`) — **no outgoing transition exists from `COMPLETED`, `DECLINED`, or `CANCELLED`**. However, owners *can* `delete` the underlying `items/{itemId}` document anytime.
7. **Deadlock Risk (`HANDOVER_PENDING` / `OVERDUE`):**
   - Neither `ExchangeRepository` nor `firestore.rules` permits an owner to cancel a `HANDOVER_PENDING` exchange if the borrower never shows up, nor close/dispute an `OVERDUE` exchange if the borrower refuses to click `Initiate Return`.

---

## 7. Cloudinary Security Findings

- **Configuration (`CloudinaryConfig.kt`):** Uses `CLOUD_NAME`, `PROFILE_UPLOAD_PRESET`, `ITEM_UPLOAD_PRESET`, and HTTPS endpoint `https://api.cloudinary.com/v1_1/<cloud>/image/upload`. **Confirmed:** Zero Cloudinary API Key or API Secret is stored anywhere in the repository.
- **Upload Implementation (`CloudinaryUploader.kt`):** Validates non-empty readable files `<= 5 MB` with extension in `{jpg, jpeg, png, webp}`, sends only `upload_preset` and `file` (no `public_id` parameter), requires HTTPS `secure_url` and non-empty `public_id` in JSON response.
- **Gaps:**
  1. **Unauthenticated Unsigned Upload Endpoint (Server Config Unverified):** Any user or external script discovering `CLOUD_NAME` and the preset names from the decompiled APK can POST directly to Cloudinary bypassing the Android app's size, format, and max-3-images checks unless Cloudinary's server-side preset configuration enforces strict MIME/format/bytes/folder rules and disallows overwrite/custom `public_id`. Because Cloudinary dashboard settings are outside the repo, **this cannot be verified locally**.
  2. **Arbitrary HTTPS URL Acceptance:** `ItemRepository.campusItemToMap` / `mapToCampusItem` and `StudentProfileRepository.updateCurrentUserProfileInternal` / `applyPublicProfileIfReady` accept *any* `https://` URI rather than pinning `https://res.cloudinary.com/...`. Malicious writers could inject external tracking URLs rendered automatically by Glide on peers' devices.
  3. **No Asset Cleanup:** `ItemRepository.deleteItem` deletes the Firestore document (`items/{itemId}`) while leaving `imagePublicIds` orphaned on Cloudinary (expected for unsigned-only clients, requires a backend/Cloud Function with API secret to purge).
  4. **Unused `storage.rules`:** `firebase.json` deploys `storage.rules` covering `avatars/{userId}/**`, while actual code uses Cloudinary for both avatars and items (`item_photos` path is absent from `storage.rules`).

---

## 8. Report, Block & Accountability Findings

### 8.1 Current Implementation vs. Gaps
- **Reporting & Blocking (`StudentProfileActivity.kt:239–328`):**
  - `btnReportStudent` / `showReportDialog()` and `btnBlockStudent` / `showBlockDialog()` exist in UI only and display local `Toast` messages.
  - **No persistence** (no Firestore `reports` or `blocked_users` collection, no repository methods, no `firestore.rules`).
  - **Blocking has zero effect** on marketplace feeds (`HomeFragment`, `ExploreFragment`), Glance broadcasts, peer profile access, borrow requests, or active exchanges.
  - Block dialog falsely tells users `"This action can be modified later in Account Settings"`, which does not exist in `AppPreferencesActivity` or `PrivacySecurityActivity`.
- **Reputation & History Falsification Risks:**
  - `StudentProfileRepository.fetchPublicProfileFromFirestore` (`line 1304`) sets `rating = "★ 5.0"` for all remote peers; `ListItemActivity` (`line 585`) hardcodes `"★ 5.0"` on new listings.
  - `items/{itemId}` rules allow owners to set arbitrary `completedLends` and `rating`.
  - Peer `completedLends` / `completedBorrows` on `StudentProfileActivity` count only local `ExchangeRepository` documents (exchanges shared with the current viewer), misrepresenting actual campus transaction totals.

### 8.2 Digital Agreement & Accountability Readiness Assessment

| Required Accountability Capability | Current Data Model / Rules Support | Verified Gap |
| :--- | :--- | :--- |
| **Transaction IDs & Participant UIDs** | Supported (`ExchangeItem.id`, `exchangeCode`, `itemId`, `ownerUid`, `borrowerUid`; UIDs locked immutable by `firestore.rules`) | `exchangeCode` (`#EX-xxxx`) is random 4-digit client string (display-only, non-unique); `id` is canonical Firestore doc ID. |
| **Agreed Duration & Terms Snapshot** | Partially supported (`duration`, `requestedDurationMillis`, `priceLabel`, `isFree`, `securityDeposit`, `pickupSpot`, `expectedReturnDate`; immutable after create in `firestore.rules`) | **Not validated against `items/{itemId}` at create time**; borrower can forge terms on direct write; no `listingSnapshot` version/hash. |
| **Explicit Agreement Acceptance by Both Parties** | Partially implied (Borrower submits `AWAITING_RESPONSE`; Owner executes `ACCEPT` -> `HANDOVER_PENDING`) | **No explicit digital agreement acceptance fields** (`agreementVersion`, `termsAcceptedByBorrowerAt`, `termsAcceptedByOwnerAt`, agreed cancellation/late-return policy acknowledgment). |
| **Handover & Return Timestamps** | Partially supported (`createdAtMillis`, `updatedAtMillis`, `handoverVerifiedPin`, `handoverVerificationMethod`, `handoverDate`) | **Critical gap:** Single `updatedAtMillis` is overwritten on `RETURN_PENDING` and `COMPLETED`, **destroying the exact handover timestamp (`BORROWED`) and computed due time**; `handoverDate` is literal `"Just now"`; rules do not validate `updatedAt == request.time`. |
| **On-Time & Late Return Tracking** | Partially supported (`resolveEffectiveStatus` evaluates `OVERDUE` while `BORROWED`; `ExchangeTimePresenter` formats overdue duration) | **Lost on return:** Once borrower initiates return (`RETURN_PENDING`) or owner confirms (`COMPLETED`), `resolveEffectiveStatus` returns `RETURN_PENDING`/`COMPLETED` and `calculateEffectiveDueAtMillis` returns `null` (only works for `BORROWED`/`OVERDUE`!). No `dueAtMillis`, `returnedInitiatedAtMillis`, `completedAtMillis`, or `wasOverdue` flag is stored. |
| **Immutable Historical Borrowing Records** | Enforced by `firestore.rules` (`allow delete: if false`; terminal states `COMPLETED`/`DECLINED`/`CANCELLED` have no allowed update transitions) | Cannot prove whether a completed exchange was returned on time or late due to missing immutable timestamps above, and `items/{itemId}` referenced by historical exchanges can be deleted by the owner. |

---

## 9. Existing Test Coverage

Unit tests reside in `app/src/test/java/com/borrowbuddy/app/` (25 test files; pure JVM JUnit tests using fakes/in-memory repositories) plus a template `ExampleInstrumentedTest.kt` in `androidTest`.

| Area | Covered by Existing Tests | Critical Security Scenarios NOT Covered |
| :--- | :--- | :--- |
| **Firestore & Storage Security Rules** | **None.** Zero `@firebase/rules-unit-testing` or Firebase Emulator tests. | All server-side `firestore.rules` and `storage.rules` behaviors (cross-user writes, field whitelists, transaction rules, rule regressions). |
| **Auth & Session Flows** | **None.** No automated tests for `RegisterActivity`, `LoginActivity`, `SplashActivity`, `ForgotPasswordActivity`, `PrivacySecurityActivity`. | Auth error handling, account disabled reload, email verification gating, password update unauthenticated guard. |
| **Exchange Lifecycle & Verification** | `ExchangeRepositoryTest`, `HandoverVerificationTest`, `QRCodeHelperTest`, `BorrowingLifecycleIntegrationTest`: PIN format & QR payload parsing/matching, participant role checks in memory, duplicate active request check, handover verification rejection in `exchangeList`, time/overdue/return transitions in JVM mode. | Concurrent transaction races (double-borrow/double-accept on Firestore), owner reading `pin` before handover, server timestamp (`request.time`) enforcement, owner deleting active item, forged creation payload. |
| **Item Ownership & Availability** | `ItemRepositoryTest`, `OwnerPauseResumeTest`, `ListingAvailabilityEvaluationTest`, `ListItemAvailabilityTest`: `validateOwnerAvailabilityToggle` blocks non-owners and active exchanges in memory; HTTPS URL filtering & publicId alignment; availability windows. | Server-side owner override of `isAvailable` during active exchange; deleting `items/{itemId}` mid-exchange; arbitrary client `rating`/`completedLends` writes. |
| **Profile & Session Isolation** | `StudentProfileRepositoryTest`: `isVerifiedCampusStudent` omission on updates & `false` default on migration; email stripped in `getPublicStudentProfile`; `clearSession` & `syncGeneration` cross-account isolation; UID-scoped avatar paths. | Real Firestore batch rule checks on `users/{uid}` vs `public_profiles/{uid}`; `accountStatus` enforcement. |
| **Notifications & Requests** | `NotificationRepositoryTest`, `CampusRequestRepositoryTest`: deterministic IDs, `isOwnerCompletionNotification` payload generation, recipient filter, listener recovery, request UID mismatch rejection, request expiration filtering. | Spoofed notification creation via `firestore.rules` (mismatched status/title); peer helper fulfillment failure UX. |
| **Cloudinary** | `CloudinaryTest`: preset whitelist, URL construction, extension & 5 MB file validation, HTTPS `secure_url` & `public_id` response parsing. | Actual remote Cloudinary preset enforcement (unauthenticated abuse, non-image magic-byte spoofing, custom `public_id` rejection). |

---

## 10. Critical Vulnerabilities

### CRIT-1: Non-Atomic Booking & Missing Server-Side Item Availability / Deletion Locks
- **Severity:** Critical
- **Exact File Paths & Symbols:**
  - [firestore.rules](file:///c:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L86-L106) (`match /items/{itemId}` `allow update`, `allow delete`)
  - [firestore.rules](file:///c:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L132-L195) (`match /exchanges/{exchangeId}` `allow create`, `allow update`)
  - [ExchangeRepository.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L1155-L1204) (`addBorrowRequest`)
  - [ItemRepository.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ItemRepository.kt#L774-L911) (`validateOwnerAvailabilityToggle`, `updateItemAvailability`, `deleteItem`)
- **What Current Implementation Does:** `ItemRepository.updateItemAvailability` blocks pause/resume during active exchanges only in local JVM/client cache; `ItemRepository.deleteItem` has no active-exchange check at all; `ExchangeRepository.addBorrowRequest` performs a non-atomic `.get()` + `.set()`; and `firestore.rules` lets an owner freely update `isAvailable`, `activeExchangeId`, price, or delete an item during an active exchange, while `exchanges` `create`/`update` (`ACCEPT`) never inspect `items/{itemId}.isAvailable` or `getAfter(...)`.
- **Why It Is a Security Concern:** Two borrowers can race or a modified client can create requests on paused/expired/lent items; an owner can concurrently accept multiple requests (`HANDOVER_PENDING`) or delete/unpause an item currently in a borrower's physical possession, corrupting marketplace state and breaking availability restoration on return/cancel.
- **Enforcement:** Client-only (`ItemRepository`, non-atomic `ExchangeRepository.addBorrowRequest`, client `ACCEPT` check without matching rule).
- **Recommended Correction:**
  1. In `firestore.rules` `items/{itemId}` `allow update`/`delete`: disallow changing `isAvailable`, `activeExchangeId`, pricing, `maxDuration`, or deleting the document whenever `resource.data.activeExchangeId is string && resource.data.activeExchangeId.size() > 0` (and verify the referenced exchange is still active or require `getAfter` in an `exchanges` transaction).
  2. In `exchanges/{exchangeId}` `allow update` (`ACCEPT`): enforce `get(items/itemId).data.isAvailable == true` and `getAfter(items/itemId).data.isAvailable == false && getAfter(items/itemId).data.activeExchangeId == exchangeId`.
  3. Require `exchanges` `allow create` to verify `get(items/itemId).data.isAvailable == true` (and scheduled window bounds using `request.time`), and consider moving borrow-request creation to a Cloud Function or deterministic duplicate-guard document (`exchanges_locks/{itemId}_{borrowerUid}`).
- **Blocks College-Project Demonstration?** **No** (for controlled single-flow UI demos), **Yes** for adversarial/concurrency testing.

### CRIT-2: Plaintext Handover PIN Readable by Item Owner Prior to Physical Meetup
- **Severity:** Critical
- **Exact File Paths & Symbols:**
  - [firestore.rules](file:///c:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L127-L170) (`match /exchanges/{exchangeId}` `allow read`, `allow update` `BORROWED`)
  - [ExchangeRepository.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L783) (`exchangeToMap`, `validateHandoverVerification`)
  - [BorrowConfirmBottomSheetFragment.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/ui/BorrowConfirmBottomSheetFragment.kt#L276) (`btnSendBorrowRequest`)
- **What Current Implementation Does:** Generates a 4-digit `pin` (using non-cryptographic `kotlin.random.Random`) on the borrower's device and saves it directly into `exchanges/{exchangeId}`. Both `ownerUid` and `borrowerUid` have full `allow read` access to `exchanges/{exchangeId}`.
- **Why It Is a Security Concern:** While the standard BorrowBuddy app UI does not render `pin` on the owner's `LEND` screen, `pin` is transmitted over the wire to the owner's Firestore client as soon as the borrow request is created. A malicious owner inspecting Firestore or using a custom client can read `pin` without meeting the borrower and transition the exchange to `BORROWED`, falsely shifting custody/deadline liability onto the borrower.
- **Enforcement:** UI-only secrecy; server rule checks PIN equality against a field both parties can read.
- **Recommended Correction:**
  - Store only a server/client-salted cryptographic hash (`pinHash`) or move the secret `pin` into a borrower-private subcollection (`/exchanges/{exchangeId}/secrets/handover` readable only by `borrowerUid`), and verify handover either via a callable **Cloud Function** (`confirmHandover(exchangeId, pin)`) or via borrower-signed confirmation / rotating OTP. Additionally use `java.security.SecureRandom` when generating handover codes/nonces.
- **Blocks College-Project Demonstration?** **No** (standard UI demo works as intended), **Yes** for production trust guarantees.

### CRIT-3: Exchange Terms, Borrow Duration, and Handover/Due Timestamps Are Client-Controlled and Unvalidated in Firestore Rules
- **Severity:** Critical
- **Exact File Paths & Symbols:**
  - [firestore.rules](file:///c:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L132-L175) (`match /exchanges/{exchangeId}` `allow create`, `allow update`)
  - [ExchangeRepository.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L661-L704) (`validateRequestedBorrowDuration`, `resolveHandoverAtMillis`, `calculateEffectiveDueAtMillis`, `addBorrowRequest`, `performStatusTransition`)
- **What Current Implementation Does:** On `exchanges` create, `firestore.rules` never validates `requestedDurationMillis`, `priceLabel`, `isFree`, `securityDeposit`, `pickupSpot`, `handoverDate`, `createdAt`, or `updatedAt` against `items/{itemId}` or `request.time`. On `exchanges` update, `firestore.rules` permits arbitrary values for `updatedAt`, which `ExchangeRepository.resolveHandoverAtMillis` uses directly as the handover timestamp while `BORROWED` to compute `dueAtMillis`.
- **Why It Is a Security Concern:** A modified client can submit a borrow request on a paid item with `priceLabel = "FREE"`, `isFree = true`, `securityDeposit = "None"`, or a multi-year `requestedDurationMillis`. During handover, an owner/client can write a past or far-future `updatedAt`, fabricating immediate `OVERDUE` status or disabling deadlines; furthermore, device clock skew affects deadline calculations.
- **Enforcement:** Client-only (`validateRequestedBorrowDuration` in `ExchangeRepository` / `BorrowConfirmBottomSheetFragment`).
- **Recommended Correction:**
  1. In `firestore.rules` `create`: validate `priceLabel == item.priceLabel`, `isFree == item.isFree`, `securityDeposit == item.securityDeposit`, `pickupSpot == item.pickupSpot`, `requestedDurationMillis is int && requestedDurationMillis > 0`, `!('handoverDate' in request.resource.data) || request.resource.data.handoverDate == ''`, and enforce `FieldValue.serverTimestamp()` (`request.resource.data.createdAt == request.time && request.resource.data.updatedAt == request.time`).
  2. In `firestore.rules` `update`: enforce `request.resource.data.updatedAt == request.time` (using Firestore `FieldValue.serverTimestamp()`) and store dedicated `handoverAt` / `dueAt` server timestamps (preferably computed via Cloud Function on `CONFIRM_HANDOVER`).
- **Blocks College-Project Demonstration?** **No** (unmodified clients submit matching values), **Yes** under security tampering checks.

---

## 11. High-Priority Issues

### HIGH-1: Unverified Registration, Missing Campus Domain Enforcement, and Mutable User Account Status
- **Severity:** High
- **Exact File Paths & Symbols:**
  - [RegisterActivity.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/RegisterActivity.kt#L90-L208) (`handleRegistration`, `performLiveFirebaseRegistration`)
  - [SplashActivity.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/SplashActivity.kt#L34-L49) (`onCreate`)
  - [firestore.rules](file:///c:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L12-L48) (`match /users/{userId}`, `allow read: if request.auth != null` on `public_profiles`, `items`, `campus_requests`)
- **What Current Implementation Does:** Accepts any valid email format without checking institutional domains or calling `user.sendEmailVerification()` / `user.isEmailVerified`; never refreshes `currentUser.reload()` or inspects `users/{uid}.accountStatus` on launch; allows any client to overwrite any field on `users/{userId}` (including `accountStatus`); and writes `public_profiles/{uid}` without awaiting completion before navigating to `MainActivity`.
- **Why It Is a Security Concern:** Any non-student with a disposable email can access all campus peer profiles, item listings, pickup locations, and help requests. Suspended accounts could reset their own `accountStatus` in `users/{uid}`, and disabled Firebase Auth accounts keep cached sessions on launch until token refresh expires.
- **Enforcement:** Missing server-side (`request.auth.token.email_verified == true` and `users` schema rules) and client-side (`isEmailVerified`, `reload()`, awaiting `public_profiles` batch write).
- **Recommended Correction:** Restrict `users/{userId}` updates to an explicit safe field whitelist (blocking client edits to `accountStatus`, `uid`, `email`, `createdAt`), await both `users/{uid}` and `public_profiles/{uid}` in a single `WriteBatch` in `RegisterActivity`, add Firebase email verification (or institutional domain verification via Auth blocking Cloud Function) plus `currentUser.reload()` / `accountStatus` checks on session startup, and enforce `request.auth.token.email_verified == true` in `firestore.rules` once enabled.
- **Blocks College-Project Demonstration?** **No** (often intentionally open for live demos using Gmail accounts; document clearly if unrestricted registration is intentional for demo).

### HIGH-2: Report Student & Block Student Controls Are Non-Functional UI Stubs
- **Severity:** High
- **Exact File Paths & Symbols:**
  - [StudentProfileActivity.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/StudentProfileActivity.kt#L239-L328) (`setupHeaderAndSafety`, `showReportDialog`, `showBlockDialog`)
- **What Current Implementation Does:** Tapping Report or Block shows a Material dialog and then displays a `Toast` claiming the report was submitted for moderation or the student has been blocked, without writing to Firestore, saving locally, filtering listings/requests, or blocking exchange interactions.
- **Why It Is a Security Concern:** Creates false assurance of safety/moderation controls. A blocked abusive peer can still see the blocker's items, send borrow requests, and interact in feeds; reports vanish immediately.
- **Enforcement:** Neither server-enforced nor client-persisted (pure UI stub).
- **Recommended Correction:** Implement `/reports/{reportId}` (create-only by authenticated `reporterUid == auth.uid`, read/update `false` for clients) and `/users/{uid}/blocked_users/{blockedUid}` (with client feed/profile filtering and `firestore.rules` check in `exchanges` `create` blocking requests when either party blocked the other), or clearly disable/label these controls as coming soon until backed by persistence.
- **Blocks College-Project Demonstration?** **Potentially Yes** if evaluators test the Report/Block workflow and verify whether blocked users' items still appear or reports persist.

### HIGH-3: Hardcoded & Client-Manipulable Ratings and Inaccurate Peer Reputation Metrics
- **Severity:** High
- **Exact File Paths & Symbols:**
  - [StudentProfileRepository.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/StudentProfileRepository.kt#L216) (`currentUserProfile`, `fetchPublicProfileFromFirestore` line 1304, `getCompletedLendsCount`/`getCompletedBorrowsCount` lines 1321–1333)
  - [ListItemActivity.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/ListItemActivity.kt#L585-L595) (`handlePublish`)
  - [ItemRepository.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ItemRepository.kt#L153-L162) (`campusItemToMap`)
  - [firestore.rules](file:///c:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L86-L92) (`match /items/{itemId}`)
- **What Current Implementation Does:** Remote public profiles always receive hardcoded `rating = "★ 5.0"` (`StudentProfileRepository.kt:1304`); new listings hardcode `rating = "★ 5.0"` and accept client-provided `completedLends`/`rating` in `firestore.rules`; peer lend/borrow counters only count exchanges present in the *viewer's* `ExchangeRepository`.
- **Why It Is a Security Concern:** Peer trust indicators (`★ 5.0` badge and `completedLends`) are fabricated or client-forgeable rather than derived from completed verified transactions, misrepresenting peer trustworthiness.
- **Enforcement:** Client-only hardcoded / client-writable in Firestore.
- **Recommended Correction:** Remove synthetic `"★ 5.0"` defaults when no ratings exist (show `"New"` or `"No ratings yet"`), block client writes to `rating`/`completedLends` in `firestore.rules` (`items` and `public_profiles`), and derive verified completion counters and peer reviews via Cloud Functions triggered on `exchanges` `COMPLETED`.
- **Blocks College-Project Demonstration?** **No** (UI renders cleanly, though evaluators inspecting data authenticity will notice `"★ 5.0"` on new users).

### HIGH-4: Unsigned Cloudinary Uploads Lack Verifiable Server Restrictions, Cleanup, and URL Domain Pinning
- **Severity:** High
- **Exact File Paths & Symbols:**
  - [CloudinaryConfig.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/util/CloudinaryConfig.kt#L12-L34)
  - [CloudinaryUploader.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/util/CloudinaryUploader.kt#L178-L234)
  - [ItemRepository.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ItemRepository.kt#L115) (`campusItemToMap`, `mapToCampusItem`, `deleteItem`)
  - [StudentProfileRepository.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/StudentProfileRepository.kt#L754) (`updateCurrentUserProfileInternal`, `applyPublicProfileIfReady`)
  - [storage.rules](file:///c:/Projects/BorrowBuddy%20-%20Copy/storage.rules#L12-L31)
- **What Current Implementation Does:** Uploads images via unauthenticated unsigned Cloudinary REST presets (`PROFILE_UPLOAD_PRESET`, `ITEM_UPLOAD_PRESET`) with client-side extension/5MB validation. `ItemRepository` and `StudentProfileRepository` accept any `https://` URL when reading/writing `imageUri`/`imageUris`/`photoUri`. Deleting items leaves remote Cloudinary images intact.
- **Why It Is a Security Concern:** Without authenticated upload signing (e.g., short-lived signature from a Cloud Function bound to Firebase Auth), anyone extracting the public cloud name and preset name from the APK can abuse storage/bandwidth quotas or upload arbitrary files (only constrained if remote Cloudinary preset restrictions are strictly configured, which cannot be verified locally). Accepting arbitrary non-Cloudinary `https://` URLs allows storing third-party tracking/external URLs fetched by peers' Glide clients.
- **Enforcement:** Client-only validation + unverified remote Cloudinary preset policy; no server-side URL domain check in `firestore.rules`.
- **Recommended Correction:**
  1. Independently verify in the Cloudinary Console that both unsigned presets enforce allowed image formats (`jpg`, `png`, `webp`), max file size (`<= 5 MB`), distinct target folders, `overwrite = false`, `unique_filename = true`, and disallow custom `public_id`.
  2. For production, migrate to **signed Cloudinary uploads** generated by a Firebase Cloud Function after verifying `request.auth.uid`, and clean up Cloudinary assets on item deletion/avatar replacement server-side.
  3. Restrict `photoUri`, `imageUri`, and `imageUris` in both Kotlin repositories and `firestore.rules` to `https://res.cloudinary.com/...` (matching `CloudinaryConfig.CLOUD_NAME`) or `""`.
  4. Reconcile or remove unused `storage.rules` / `firebase-storage` dependency if Firebase Storage is permanently replaced by Cloudinary.
- **Blocks College-Project Demonstration?** **No**.

### HIGH-5: Missing Immutable Handover/Return Timestamps & Explicit Digital Agreement Schema
- **Severity:** High
- **Exact File Paths & Symbols:**
  - [ExchangeItem.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeItem.kt#L23-L53)
  - [ExchangeRepository.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L687-L731) (`resolveHandoverAtMillis`, `calculateEffectiveDueAtMillis`, `resolveEffectiveStatus`, `buildTransitionUpdates`)
  - [ExchangeTimePresenter.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/ui/ExchangeTimePresenter.kt#L51-L145)
  - [firestore.rules](file:///c:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L159-L175)
- **What Current Implementation Does:** Stores only `createdAt`, `updatedAt`, and `requestedDurationMillis` in Firestore. Once an exchange moves from `BORROWED` to `RETURN_PENDING` or `COMPLETED`, `updatedAt` is overwritten (`buildTransitionUpdates`), erasing `handoverAtMillis` (`resolveHandoverAtMillis` returns `null` for `RETURN_PENDING`/`COMPLETED`).
- **Why It Is a Security Concern:** Historical exchanges cannot distinguish on-time returns from late/overdue returns, and there is no immutable agreement consent timestamp/version or server-computed `dueAtMillis`/`returnedAtMillis` to settle peer disputes.
- **Enforcement:** Schema & rule limitation (`firestore.rules` whitelists only `['status', 'currentStepIndex', 'updatedAt', ...]`).
- **Recommended Correction:** Add immutable lifecycle timestamp fields (`acceptedAtMillis`, `handoverAtMillis`, `dueAtMillis`, `returnInitiatedAtMillis`, `completedAtMillis`, `wasOverdueOnReturn`) plus agreement snapshot/acceptance metadata (`agreementVersion`, `borrowerAgreedAt`, `ownerAgreedAt`), enforce write-once rules (`!(field in resource.data)`) with `request.time` in `firestore.rules` (or write via Cloud Function).
- **Blocks College-Project Demonstration?** **No** for basic lifecycle demos; **Yes** if demonstrating digital agreements or historical late-return accountability.

---

## 12. Medium- and Low-Priority Issues

### Medium-Priority Issues

1. **MED-1: Client-Only Glance Request Expiration & Unmodifiable Peer Fulfillment State**
   - **Files & Symbols:** [firestore.rules](file:///c:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L109-L122), [CampusRequestRepository.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/CampusRequestRepository.kt#L77-L160), [HelpRequestBottomSheetFragment.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/ui/HelpRequestBottomSheetFragment.kt#L94-L133)
   - **Details:** `campus_requests` create rule allows arbitrary `state`, `expirationHours`, and `createdAt`; expiration is enforced only client-side. `HelpRequestBottomSheetFragment` shows `"We've notified ..."` without sending any notification and shows `"Request marked as fulfilled!"` toast even when `markRequestFulfilled` silently drops non-requester updates (`requesterUid != currentUid`).
   - **Enforcement:** Client-only expiration & broken peer fulfillment UX.
   - **Remediation:** Validate `state == 'ACTIVE'`, allowed `expirationHours` (`6, 12, 24, 48`), `createdAt == request.time`, and `expiresAt` in `firestore.rules`; fix `HelpRequestBottomSheetFragment` to restrict `"Mark Fulfilled"` to the requester or send a real peer notification. **Demo impact:** Minor unless non-requester clicks `"Mark Fulfilled"`.

2. **MED-2: Participant Notification Spoofing Allowed Within Existing Exchange**
   - **Files & Symbols:** [firestore.rules](file:///c:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L58-L78), [firestore.rules](file:///c:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L201-L229), [NotificationRepository.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/NotificationRepository.kt#L358-L462)
   - **Details:** `isExchangeNotificationPair` verifies `senderUid` and `recipientUid` belong to `exchangeId`, but `allow create` does not restrict `type`, `title`, `description`, or verify that the notification matches `exchange.status`. One participant can craft misleading unread notifications (e.g., `"Item Returned Successfully"`) for the other participant at any time.
   - **Enforcement:** Weak server rule check (pair checked, payload semantics unverified).
   - **Remediation:** Move notification emission to Firestore `onWrite` Cloud Functions triggered by authoritative `exchanges` status changes, or strictly constrain notification `id`, `type`, `title`, and `exchange.status` in `firestore.rules`. **Demo impact:** No.

3. **MED-3: Hardcoded Personal Email Fallback & False Success Dialog When Unauthenticated**
   - **Files & Symbols:** [PrivacySecurityActivity.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/PrivacySecurityActivity.kt#L46) (`bindRegisteredEmail`, `setupChangePassword` lines 112–147), [StudentProfileRepository.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/StudentProfileRepository.kt#L204-L217)
   - **Details:** `PrivacySecurityActivity` falls back to a hardcoded personal email when `auth.currentUser?.email` and `profile.email` are blank, and if `currentUser == null`, shows `"Your account password has been updated successfully for this session"` without contacting Firebase Auth. `StudentProfileRepository` retains default mock user `"Harsh Mistry"` and hardcoded email in source code.
   - **Enforcement:** Client-side UI bug / credential hygiene issue.
   - **Remediation:** Remove all hardcoded developer personal emails/names from production source (`PrivacySecurityActivity` and `StudentProfileRepository` defaults); fail explicitly and redirect to `LoginActivity` when `auth.currentUser == null`. **Demo impact:** Low (won't trigger when logged in, unprofessional in code review).

4. **MED-4: Android Auto Backup Enabled Without Exclusions (`allowBackup="true"`)**
   - **Files & Symbols:** [AndroidManifest.xml](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/AndroidManifest.xml#L14-L16), [backup_rules.xml](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/res/xml/backup_rules.xml), [data_extraction_rules.xml](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/res/xml/data_extraction_rules.xml)
   - **Details:** Both `backup_rules.xml` and `data_extraction_rules.xml` contain only commented-out templates while `android:allowBackup="true"`. Cloud backups/device transfers can extract `SharedPreferences` and cached internal files.
   - **Enforcement:** Device/OS manifest configuration.
   - **Remediation:** Set `android:allowBackup="false"` or explicitly `<exclude>` auth/prefs/cached media in `backup_rules.xml` and `data_extraction_rules.xml`. **Demo impact:** No.

5. **MED-5: Exchange Deadlock — Owner Cannot Cancel `HANDOVER_PENDING` No-Show or Escalate `OVERDUE`**
   - **Files & Symbols:** [firestore.rules](file:///c:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L177-L195), [ExchangeRepository.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L73-L114), [ExchangeDetailBottomSheetFragment.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/ui/ExchangeDetailBottomSheetFragment.kt#L423-L452)
   - **Details:** Once an owner accepts a request (`HANDOVER_PENDING`), `items/{itemId}` is locked `isAvailable = false`, and only `borrowerUid` is permitted by `firestore.rules` to trigger `CANCELLED` (or `RETURN_PENDING` once `BORROWED`). If the borrower never meets for handover or refuses to tap `Initiate Return`, the owner has no app or Firestore rules path to cancel the uncollected exchange without forcibly corrupting `items/{itemId}` directly.
   - **Enforcement:** Server rules + client state machine gap.
   - **Remediation:** Allow `ownerUid` to cancel `ACCEPTED`/`HANDOVER_PENDING` (atomically restoring `items/{itemId}` via transaction + `getAfter`), and define an overdue escalation/owner-dispute workflow. **Demo impact:** Only if testing owner-side cancellation after accepting.

6. **MED-6: No Firebase App Check & User Enumeration in Auth Error Messages**
   - **Files & Symbols:** [app/build.gradle.kts](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/build.gradle.kts#L67-L71), [LoginActivity.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/LoginActivity.kt#L138-L143), [ForgotPasswordActivity.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/ForgotPasswordActivity.kt#L91-L96)
   - **Details:** No `firebase-appcheck` SDK protects Firestore/Auth endpoints against automated API scripts; `LoginActivity` and `ForgotPasswordActivity` explicitly distinguish `"No account found with this email"` vs `"Incorrect password"`, aiding email enumeration (note Firebase Email Enumeration Protection may also mitigate this server-side if enabled in Console—unverified).
   - **Enforcement:** Missing client/server attestation & Auth UX handling.
   - **Remediation:** Integrate Firebase App Check (Play Integrity) for release builds, verify Firebase Auth Email Enumeration Protection in Console, and return generic messages on login/reset. **Demo impact:** No.

7. **MED-7: Unawaited `public_profiles` Write in Registration & Silent Error Swallowing in Notification/Migration Writes**
   - **Files & Symbols:** [RegisterActivity.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/RegisterActivity.kt#L165-L196), [NotificationRepository.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/NotificationRepository.kt#L916), [StudentProfileRepository.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/StudentProfileRepository.kt#L173-L176)
   - **Details:** `RegisterActivity` fires `public_profiles/{uid}.set(...)` without attaching listeners or batching it with `users/{uid}` before navigating to `MainActivity`. `NotificationRepository.markAsRead` / `markAllAsRead` fire Firestore updates without failure callbacks or rollback of local read state.
   - **Enforcement:** Client-side error-handling gap.
   - **Remediation:** Combine `users/{uid}` and `public_profiles/{uid}` creation into a single Firestore `WriteBatch` before completing registration, and add failure handling/retry on `markAsRead` / `saveMigratedPublicProfile`. **Demo impact:** Minor unless network drops mid-registration.

8. **MED-8: Client-Only Scheduled Availability & Unvalidated Item Creation Fields**
   - **Files & Symbols:** [firestore.rules](file:///c:/Projects/BorrowBuddy%20-%20Copy/firestore.rules#L86), [ItemRepository.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ItemRepository.kt#L213-L261) (`evaluateAvailability`), [ListItemActivity.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/ListItemActivity.kt#L657-L741)
   - **Details:** `items/{itemId}` `allow create` only checks `ownerUid == request.auth.uid`, without validating `title`, `category`, `isAvailable == true`, `availabilityMode`, or `availableFromMillis < availableUntilMillis`. Scheduled windows (`UPCOMING` / `EXPIRED`) are enforced only in Kotlin (`evaluateAvailability`).
   - **Enforcement:** Client-only validation.
   - **Remediation:** Add `items` create/update schema constraints in `firestore.rules` (title length, valid categories, valid `availabilityMode`, numeric bounds when scheduled, immutable `ownerUid`/`createdAt`). **Demo impact:** No.

### Low-Priority & Informational Issues

1. **LOW-1: Dead / Legacy Unreferenced UI Fragments (`AddItemBottomSheetFragment`, `PostRequestBottomSheetFragment`, `NotificationsBottomSheetFragment`)**
   - **Files:** [AddItemBottomSheetFragment.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/ui/AddItemBottomSheetFragment.kt#L127-L147), [PostRequestBottomSheetFragment.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/ui/PostRequestBottomSheetFragment.kt), [NotificationsBottomSheetFragment.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/ui/NotificationsBottomSheetFragment.kt)
   - **Details:** Unreferenced legacy fragments remain in source. Notably, `AddItemBottomSheetFragment` writes raw `content://` URIs directly to `firestore.collection("items").add(...)`, bypassing `ItemRepository` and Cloudinary if ever wired back in. **Remediation:** Remove dead fragments. **Demo impact:** None.

2. **LOW-2: UI Stub for Direct Messaging (`btnMessageLender`) & Missing `https://` Check in `ProfileFragment` Activity Thumbnail**
   - **Files:** [ItemDetailBottomSheetFragment.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/ui/ItemDetailBottomSheetFragment.kt#L165-L167), [ProfileFragment.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/ui/ProfileFragment.kt#L346-L355)
   - **Details:** `btnMessageLender` shows `"Opening direct chat..."` toast with no chat screen; `ProfileFragment.populateMyActivity` loads `exchange.imageUri` if `isNotBlank()` rather than checking `startsWith("https://")` explicitly (currently protected upstream by `ExchangeRepository.mapToExchangeItem`). **Remediation:** Disable/hide chat CTA until implemented and verify `https://` consistently. **Demo impact:** Minimal.

3. **LOW-3: Weak Non-Cryptographic `kotlin.random.Random` for Exchange Codes/PINs & Missing `isFinite()` in `NotificationRepository.parseTimestampMillis`**
   - **Files:** [BorrowConfirmBottomSheetFragment.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/ui/BorrowConfirmBottomSheetFragment.kt#L276), [ExchangeRepository.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/ExchangeRepository.kt#L1059), [NotificationRepository.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/model/NotificationRepository.kt#L331-L338)
   - **Details:** Uses `kotlin.random.Random` instead of `java.security.SecureRandom`; `NotificationRepository.parseTimestampMillis` lacks `Double`/`Float.isFinite()` checks present in `ItemRepository` and `ExchangeRepository`. **Remediation:** Use `SecureRandom` for codes/PINs and add finite checks in `NotificationRepository`. **Demo impact:** None.

4. **INFO-1: Missing `firestore.indexes.json` & Release Optimization Disabled**
   - **Files:** [firebase.json](file:///c:/Projects/BorrowBuddy%20-%20Copy/firebase.json), [FIRESTORE_DATABASE_SCHEMA.md](file:///c:/Projects/BorrowBuddy%20-%20Copy/FIRESTORE_DATABASE_SCHEMA.md#L182-L210), [app/build.gradle.kts](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/build.gradle.kts#L34-L40), [ActivityHelper.kt](file:///c:/Projects/BorrowBuddy%20-%20Copy/app/src/main/java/com/borrowbuddy/app/util/ActivityHelper.kt#L24-L30)
   - **Details:** `release` build type has `optimization { enable = false }` (R8/minification/obfuscation off, making APK reverse engineering trivial); `firestore.indexes.json` is absent from repo. **Remediation:** Enable R8 minification/obfuscation (`isMinifyEnabled = true`) with proper ProGuard/keep rules before release distribution and add `firestore.indexes.json` if compound queries are introduced. **Demo impact:** None.

---

## 13. Security Features Already Implemented Correctly

1. **Strict Separation of Private Email vs. Public Profiles:** `firestore.rules` isolates `users/{userId}` (`request.auth.uid == userId`) and enforces an 8-key whitelist excluding `email`, `accountStatus`, and `password` on `public_profiles/{userId}`; `StudentProfileRepository.getPublicStudentProfile` strips `email`.
2. **Server-Side Prevention of Campus Verification Privilege Escalation:** `firestore.rules` forces `isVerifiedCampusStudent == false` (or absent) on `public_profiles` creation and forbids client modification on update; `StudentProfileRepository.buildPublicProfileUpdateMap` preserves existing server verification status without writing it.
3. **Default-Deny Baseline on Both Rules Files:** Both `firestore.rules` and `storage.rules` terminate with `allow read, write: if false`.
4. **Participant-Only Exchange Access & Terminal Record Immutability:** `exchanges/{exchangeId}` restricts `read`/`update` strictly to `ownerUid` or `borrowerUid`, blocks `delete`, locks `ownerUid`/`borrowerUid`/`itemId`/`pin`, blocks self-borrowing, and prevents reopening or modifying `COMPLETED`/`DECLINED`/`CANCELLED` exchanges.
5. **Verified Handover Rule + Transactional Exchange State Updates:** `firestore.rules` requires `ownerUid` plus exact `handoverVerifiedPin == resource.data.pin` and `QR_SCAN`/`MANUAL_OTP` for `BORROWED`, and validates atomic borrower cancellation restoration via `getAfter`; `ExchangeRepository.performStatusTransition` executes inside `fs.runTransaction`.
6. **Multi-Account Local & Listener Isolation:** Login, registration, and logout invoke `clearSession` on all 4 repositories (`StudentProfileRepository`, `ItemRepository`, `ExchangeRepository`, `NotificationRepository`), cancel listeners, increment generation counters to discard stale callbacks, and isolate avatar files by UID (`AvatarHelper`).
7. **No Embedded Cloudinary API Secrets & HTTPS Media Sanitization:** `CloudinaryConfig` contains only cloud name and unsigned preset names; `CloudinaryUploader` enforces 5 MB size, allowed image extensions, HTTPS-only `secure_url`, and no custom `public_id`.
8. **Privacy-Preserving Location Architecture:** `DeviceLocationManager` executes one-shot foreground lookups only, clears transient coordinates on denial/revocation, and never writes device GPS coordinates to Firestore or `SharedPreferences`.

---

## 14. Recommended Remediation Roadmap

### Phase 1 — Immediate Fixes Before/Around Demo (Low Risk, High Impact)
1. **Deploy & Verify Rules:** Verify via Firebase CLI/Console that `firestore.rules` and `storage.rules` are actually deployed on `borrowbuddy-420fd`, and confirm remote Cloudinary unsigned preset restrictions (formats, 5 MB cap, folders, no overwrite).
2. **Fix Misleading UI Stubs & Fallbacks:**
   - Wire or clearly disable/remove non-functional Report/Block (`StudentProfileActivity`) and Message (`ItemDetailBottomSheetFragment`) stubs; remove dead fragments (`AddItemBottomSheetFragment`, `PostRequestBottomSheetFragment`, `NotificationsBottomSheetFragment`).
   - Remove hardcoded developer personal email fallbacks in `PrivacySecurityActivity` and `StudentProfileRepository`, and block password-update success UI when `auth.currentUser == null`.
   - Fix `HelpRequestBottomSheetFragment` so non-requesters cannot falsely trigger `"Request marked as fulfilled!"`.

### Phase 2 — Server-Side Security & Accountability Hardening (Required Before Campus Pilot)
1. **Harden `firestore.rules`:**
   - Whitelist `users/{userId}` fields and freeze `accountStatus`, `uid`, `email`, `createdAt`.
   - Protect `items/{itemId}` from owner edits/deletion while `activeExchangeId` is non-empty; block client edits to `rating`/`completedLends`; validate required fields and `availabilityMode`.
   - Enforce `items/{itemId}.isAvailable == true` on `exchanges` `create` and `ACCEPT` (with `getAfter` atomic lock check), validate pricing/deposit/duration terms against `items/{itemId}`, enforce `request.time` on `createdAt`/`updatedAt`, and restrict `photoUri`/`imageUri`/`imageUris` to Cloudinary HTTPS URLs.
   - Add owner cancellation path for `HANDOVER_PENDING` no-shows.
2. **Eliminate Owner-Readable Handover PIN Weakness:** Move secret `pin` out of the owner-readable `exchanges/{exchangeId}` document (into a borrower-only subcollection verified by Cloud Function, or mutual signed handover verification) and use `SecureRandom`.
3. **Immutable Agreement & Lifecycle Timestamps:** Persist `acceptedAtMillis`, `handoverAtMillis`, `dueAtMillis`, `returnInitiatedAtMillis`, `completedAtMillis`, `wasOverdueOnReturn`, and explicit agreement acceptance timestamps/version, set via `FieldValue.serverTimestamp()` or Cloud Functions.
4. **Enforce Verified Campus Identity & Real Safety Actions:** Require email verification (and campus domain validation if restricted to Gujarat University students), check `users/{uid}.accountStatus` + `reload()` on startup, and implement Firestore-backed `reports`, `blocked_users` enforcement, and server-calculated ratings/stats.

### Phase 3 — Production Security Testing & Hardening
1. **Add Firebase Local Emulator Rule Tests:** Add `@firebase/rules-unit-testing` test suite verifying every allow/deny path across `users`, `public_profiles`, `items`, `campus_requests`, `exchanges`, and `notifications` (multi-user adversarial cases).
2. **Add Signed Cloudinary Uploads & Cleanup:** Move Cloudinary uploads to signed Cloud Function tokens tied to `request.auth.uid` and delete orphaned assets on item removal.
3. **Enable R8, App Check & Backup Exclusions:** Enable Firebase App Check (Play Integrity), set `android:allowBackup="false"` (or configure strict XML exclusions), and enable release R8 optimization (`isMinifyEnabled = true`).

---

## 15. Files Inspected

- **Firebase & Build Config:** `firestore.rules`, `storage.rules`, `firebase.json`, `gradle/libs.versions.toml`, `gradle.properties`, `app/build.gradle.kts`, `app/src/main/AndroidManifest.xml`, `app/src/main/res/xml/backup_rules.xml`, `app/src/main/res/xml/data_extraction_rules.xml`, `app/src/main/keepRules/rules.keep`
- **Project Security & Schema Docs:** `FIREBASE_SECURITY_PLAN.md`, `FIRESTORE_DATABASE_SCHEMA.md`
- **Auth & Core Activities:** `SplashActivity.kt`, `WelcomeActivity.kt`, `LoginActivity.kt`, `RegisterActivity.kt`, `ForgotPasswordActivity.kt`, `MainActivity.kt`, `PrivacySecurityActivity.kt`, `StudentProfileActivity.kt`, `ListItemActivity.kt`, `RequestItemActivity.kt`, `MyListingsActivity.kt`, `ActivityHistoryActivity.kt`, `NotificationsActivity.kt`
- **Repositories & Models:** `StudentProfile.kt`, `StudentProfileRepository.kt`, `CampusItem.kt`, `ItemRepository.kt`, `ExchangeItem.kt`, `ExchangeRepository.kt`, `GlanceRequest.kt`, `CampusRequestRepository.kt`, `NotificationItem.kt`, `NotificationRepository.kt`, `AppPreferencesManager.kt`
- **UI Fragments & Presenters:** `HomeFragment.kt`, `ItemDetailBottomSheetFragment.kt`, `BorrowConfirmBottomSheetFragment.kt`, `ExchangesFragment.kt`, `ExchangeDetailBottomSheetFragment.kt`, `ExchangePassBottomSheetFragment.kt`, `HandoverVerificationBottomSheetFragment.kt`, `ExchangeTimePresenter.kt`, `ProfileFragment.kt`, `EditProfileBottomSheetFragment.kt`, `HelpRequestBottomSheetFragment.kt`, `AddItemBottomSheetFragment.kt`, `PostRequestBottomSheetFragment.kt`, `NotificationsBottomSheetFragment.kt`
- **Utilities:** `CloudinaryConfig.kt`, `CloudinaryUploader.kt`, `ItemPhotoHelper.kt`, `AvatarHelper.kt`, `QRCodeHelper.kt`, `ActivityHelper.kt`, `DeviceLocationManager.kt`
- **Tests Inspected:** Full unit test inventory across `app/src/test/java/com/borrowbuddy/app/*.kt` (detailed read of `CloudinaryTest.kt`, `HandoverVerificationTest.kt`, `StudentProfileRepositoryTest.kt`) and `app/src/androidTest/java/com/borrowbuddy/app/ExampleInstrumentedTest.kt`

---

## 16. Limitations and Items Requiring External Verification

Because this audit was strictly read-only against local workspace files without modifying state or querying external cloud consoles:
1. **Deployed Firebase Rules Unknown:** Whether the local `firestore.rules` and `storage.rules` are currently published and active on Firebase project `borrowbuddy-420fd` cannot be confirmed without checking the Firebase Console or running authenticated Emulator/CLI checks.
2. **Firebase Auth Console Settings Unknown:** Email Enumeration Protection, password complexity policies, Authorized Domains, and whether test/unverified accounts exist in live Authentication cannot be verified locally.
3. **Cloudinary Upload Preset Settings Unknown:** Remote configuration of `PROFILE_UPLOAD_PRESET` and `ITEM_UPLOAD_PRESET` (unsigned mode enabled, allowed formats, byte size cap, unique filenames, disallow custom `public_id`, overwrite disabled, folder isolation) could not be verified from local files.
4. **Live Firestore Data & Indexes Unknown:** Existing production/demo Firestore documents, legacy records, suspended user flags, and live composite indexes in the Firebase Console were not queried or inspected.
