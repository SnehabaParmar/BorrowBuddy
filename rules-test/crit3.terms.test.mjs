import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { after, before, beforeEach, describe, test } from 'node:test';
import assert from 'node:assert/strict';
import {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment,
} from '@firebase/rules-unit-testing';
import {
  doc,
  getDoc,
  runTransaction,
  serverTimestamp,
  setDoc,
  setLogLevel,
  updateDoc,
  writeBatch,
} from 'firebase/firestore';

const __dirname = dirname(fileURLToPath(import.meta.url));
const RULES_PATH = resolve(__dirname, '../firestore.rules');
const PROJECT_ID = 'demo-borrowbuddy';

const OWNER_UID = 'owner_1';
const BORROWER_1_UID = 'borrower_1';
const BORROWER_2_UID = 'borrower_2';

const HOUR_MS = 3_600_000;
const DAY_MS = 86_400_000;

let testEnv;

function makeItem(overrides = {}) {
  return {
    ownerUid: OWNER_UID,
    title: 'Digital Multimeter',
    category: 'LAB',
    priceLabel: 'INR 50/day',
    isFree: false,
    securityDeposit: 'INR 500 (Refundable)',
    pickupSpot: 'NRS Lab',
    maxDuration: 'Up to 2 days',
    isAvailable: true,
    activeExchangeId: '',
    updatedAt: 1000,
    ...overrides,
  };
}

function makeExchange(overrides = {}) {
  return {
    ownerUid: OWNER_UID,
    borrowerUid: BORROWER_1_UID,
    itemId: 'item_paid',
    title: 'Digital Multimeter',
    category: 'LAB',
    priceLabel: 'INR 50/day',
    isFree: false,
    securityDeposit: 'INR 500 (Refundable)',
    pickupSpot: 'NRS Lab',
    duration: 'Up to 2 days',
    requestedDurationMillis: DAY_MS,
    expectedReturnDate: 'Within 1 day of pickup',
    status: 'AWAITING_RESPONSE',
    currentStepIndex: 1,
    createdAt: serverTimestamp(),
    updatedAt: serverTimestamp(),
    borrowerAcknowledged: true,
    borrowerAcknowledgementVersion: '1.0',
    borrowerAcknowledgedAt: serverTimestamp(),
    ...overrides,
  };
}

function dbFor(uid) {
  return testEnv.authenticatedContext(uid).firestore();
}

async function seedDocs({ items = {}, exchanges = {}, secrets = {} }) {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    for (const [itemId, data] of Object.entries(items)) {
      await setDoc(doc(db, 'items', itemId), data);
    }
    for (const [exchangeId, data] of Object.entries(exchanges)) {
      await setDoc(doc(db, 'exchanges', exchangeId), data);
    }
    for (const [exchangeId, data] of Object.entries(secrets)) {
      await setDoc(doc(db, 'exchanges', exchangeId, 'secrets', 'handover'), data);
    }
  });
}

function createExchangeWithSecretBatch(
  db,
  { exchangeId = 'ex_1', pin = '7420', borrowerUid = BORROWER_1_UID, ...exchangeOverrides } = {},
) {
  const data = makeExchange({ borrowerUid, ...exchangeOverrides });
  const batch = writeBatch(db);
  batch.set(doc(db, 'exchanges', exchangeId), data);
  batch.set(doc(db, 'exchanges', exchangeId, 'secrets', 'handover'), {
    borrowerUid,
    pin,
  });
  return batch.commit();
}

describe('CRIT-3 Phase 1 Firestore exchange terms integrity rules', () => {
  before(async () => {
    setLogLevel('error');
    testEnv = await initializeTestEnvironment({
      projectId: PROJECT_ID,
      firestore: {
        rules: readFileSync(RULES_PATH, 'utf8'),
        host: '127.0.0.1',
        port: 8080,
      },
    });
  });

  after(async () => {
    if (testEnv) {
      await testEnv.cleanup();
    }
  });

  beforeEach(async () => {
    await testEnv.clearFirestore();
    await testEnv.withSecurityRulesDisabled(async (context) => {
      const db = context.firestore();
      for (const uid of [BORROWER_1_UID, BORROWER_2_UID]) {
        await setDoc(doc(db, 'users', uid), {
          uid,
          name: uid,
          email: `${uid}@example.edu`,
          createdAt: serverTimestamp(),
          profileImage: '',
          accountStatus: 'active',
          termsAccepted: true,
          termsPolicyVersion: '1.0',
          termsAcceptedAt: serverTimestamp(),
          privacyPolicyAccepted: true,
          privacyPolicyVersion: '1.0',
          privacyPolicyAcceptedAt: serverTimestamp(),
        });
      }
    });
  });

  test('1. Matching exchange terms and legacy item defaults are accepted', async () => {
    await seedDocs({
      items: {
        item_paid: makeItem(),
        item_legacy_free: {
          ownerUid: OWNER_UID,
          title: 'Legacy Drafting Kit',
          updatedAt: 1000,
        },
        item_legacy_paid: {
          ownerUid: OWNER_UID,
          title: 'Legacy Lab Kit',
          priceLabel: 'INR 30/day',
          updatedAt: 1000,
        },
      },
    });

    const borrower1Db = dbFor(BORROWER_1_UID);
    const borrower2Db = dbFor(BORROWER_2_UID);

    await assertSucceeds(
      createExchangeWithSecretBatch(borrower1Db, {
        exchangeId: 'ex_paid_ok',
        itemId: 'item_paid',
      }),
    );

    // Legacy free item omitting optional fields resolves defaults safely
    await assertSucceeds(
      createExchangeWithSecretBatch(borrower1Db, {
        exchangeId: 'ex_legacy_free_ok',
        itemId: 'item_legacy_free',
        title: 'Legacy Drafting Kit',
        category: 'TECH',
        priceLabel: 'FREE',
        isFree: true,
        securityDeposit: 'None',
        pickupSpot: 'Main Library',
        duration: 'Up to 3 days',
        requestedDurationMillis: 2 * DAY_MS,
      }),
    );

    // Legacy paid item with omitted isFree derives isFree=false cleanly (and rejects forged isFree=true)
    await assertFails(
      createExchangeWithSecretBatch(borrower2Db, {
        exchangeId: 'ex_legacy_paid_forged_free',
        borrowerUid: BORROWER_2_UID,
        itemId: 'item_legacy_paid',
        title: 'Legacy Lab Kit',
        category: 'TECH',
        priceLabel: 'INR 30/day',
        isFree: true,
        securityDeposit: 'None',
        pickupSpot: 'Main Library',
        duration: 'Up to 3 days',
        requestedDurationMillis: DAY_MS,
      }),
    );

    await assertSucceeds(
      createExchangeWithSecretBatch(borrower2Db, {
        exchangeId: 'ex_legacy_paid_ok',
        borrowerUid: BORROWER_2_UID,
        itemId: 'item_legacy_paid',
        title: 'Legacy Lab Kit',
        category: 'TECH',
        priceLabel: 'INR 30/day',
        isFree: false,
        securityDeposit: 'None',
        pickupSpot: 'Main Library',
        duration: 'Up to 3 days',
        requestedDurationMillis: DAY_MS,
      }),
    );
  });

  test('2. Forged priceLabel, isFree, securityDeposit, pickupSpot, title, category, or duration are rejected', async () => {
    await seedDocs({
      items: {
        item_paid: makeItem(),
        item_legacy_spot: {
          ownerUid: OWNER_UID,
          title: 'Legacy Calculator',
          updatedAt: 1000,
        },
      },
    });

    const borrowerDb = dbFor(BORROWER_1_UID);

    await assertFails(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_forged_price',
        priceLabel: 'FREE',
      }),
    );
    await assertFails(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_forged_is_free',
        isFree: true,
      }),
    );
    await assertFails(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_forged_deposit',
        securityDeposit: 'None',
      }),
    );
    await assertFails(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_forged_spot',
        pickupSpot: 'Off-Campus',
      }),
    );
    await assertFails(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_forged_legacy_spot',
        itemId: 'item_legacy_spot',
        title: 'Legacy Calculator',
        category: 'TECH',
        priceLabel: 'FREE',
        isFree: true,
        securityDeposit: 'None',
        pickupSpot: 'Off-Campus',
        duration: 'Up to 3 days',
      }),
    );
    await assertFails(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_forged_title',
        title: 'Cheaper Calculator',
      }),
    );
    await assertFails(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_forged_category',
        category: 'BOOKS',
      }),
    );
    await assertFails(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_forged_duration_label',
        duration: '1 Week',
      }),
    );
  });

  test('3. Missing, zero, negative, non-integer, and excessive requestedDurationMillis are rejected', async () => {
    await seedDocs({
      items: {
        item_hours: makeItem({ maxDuration: 'A Few Hours' }),
        item_day: makeItem({ maxDuration: '1 Day' }),
        item_flexible: makeItem({ maxDuration: 'Flexible' }),
        item_bad_policy: makeItem({ maxDuration: '99 Years' }),
      },
    });

    const borrowerDb = dbFor(BORROWER_1_UID);

    // Missing requestedDurationMillis
    const missingBatch = writeBatch(borrowerDb);
    const { requestedDurationMillis: _omitted, ...noDuration } = makeExchange({
      itemId: 'item_hours',
      duration: 'A Few Hours',
    });
    missingBatch.set(doc(borrowerDb, 'exchanges', 'ex_missing_dur'), noDuration);
    missingBatch.set(doc(borrowerDb, 'exchanges', 'ex_missing_dur', 'secrets', 'handover'), {
      borrowerUid: BORROWER_1_UID,
      pin: '1234',
    });
    await assertFails(missingBatch.commit());

    for (const [suffix, badDuration] of [
      ['null', null],
      ['zero', 0],
      ['negative', -HOUR_MS],
      ['string', '3600000'],
      ['float', 3600000.5],
      ['over_hours', 6 * HOUR_MS + 1],
    ]) {
      await assertFails(
        createExchangeWithSecretBatch(borrowerDb, {
          exchangeId: `ex_bad_${suffix}`,
          itemId: 'item_hours',
          duration: 'A Few Hours',
          requestedDurationMillis: badDuration,
        }),
      );
    }

    await assertFails(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_over_day',
        itemId: 'item_day',
        duration: '1 Day',
        requestedDurationMillis: DAY_MS + 1,
      }),
    );

    // Flexible caps at 7 days matching UI & TimeManagementHelper (7d+1ms rejected)
    await assertFails(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_over_flex',
        itemId: 'item_flexible',
        duration: 'Flexible',
        requestedDurationMillis: 7 * DAY_MS + 1,
      }),
    );

    // Durations below 2 hours (7,200,000 ms) are rejected uniformly across policies
    for (const [suffix, shortDuration] of [
      ['below_min_ms', 2 * HOUR_MS - 1],
      ['one_hour', HOUR_MS],
      ['one_ms', 1],
    ]) {
      await assertFails(
        createExchangeWithSecretBatch(borrowerDb, {
          exchangeId: `ex_short_${suffix}`,
          itemId: 'item_hours',
          duration: 'A Few Hours',
          requestedDurationMillis: shortDuration,
        }),
      );
      await assertFails(
        createExchangeWithSecretBatch(borrowerDb, {
          exchangeId: `ex_short_flex_${suffix}`,
          itemId: 'item_flexible',
          duration: 'Flexible',
          requestedDurationMillis: shortDuration,
        }),
      );
    }

    // Unknown listing maxDuration fails closed
    await assertFails(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_unknown_policy',
        itemId: 'item_bad_policy',
        duration: '99 Years',
        requestedDurationMillis: 2 * HOUR_MS,
      }),
    );
  });

  test('4. Valid min (2h) and max boundaries succeed for all supported maxDuration policies', async () => {
    const policies = [
      ['item_h', 'A Few Hours', 6 * HOUR_MS],
      ['item_1d', '1 Day', 1 * DAY_MS],
      ['item_u1d', 'Up to 1 day', 1 * DAY_MS],
      ['item_u2d', 'Up to 2 days', 2 * DAY_MS],
      ['item_2d', '2 Days', 2 * DAY_MS],
      ['item_u3d', 'Up to 3 days', 3 * DAY_MS],
      ['item_3d', '3 Days', 3 * DAY_MS],
      ['item_1w', '1 Week', 7 * DAY_MS],
      ['item_7d', '7 Days', 7 * DAY_MS],
      ['item_flex', 'Flexible', 7 * DAY_MS],
    ];

    const items = {};
    for (const [id, policy] of policies) {
      items[id] = makeItem({ maxDuration: policy });
    }
    await seedDocs({ items });

    const borrowerDb = dbFor(BORROWER_1_UID);
    for (const [id, policy, maxMillis] of policies) {
      await assertSucceeds(
        createExchangeWithSecretBatch(borrowerDb, {
          exchangeId: `ex_min_${id}`,
          itemId: id,
          duration: policy,
          requestedDurationMillis: 2 * HOUR_MS,
        }),
      );
      await assertSucceeds(
        createExchangeWithSecretBatch(borrowerDb, {
          exchangeId: `ex_ok_${id}`,
          itemId: id,
          duration: policy,
          requestedDurationMillis: maxMillis,
        }),
      );
    }
  });

  test('5. expectedReturnDate is required, non-blank, <= 160 chars, and preserves borrower selection', async () => {
    await seedDocs({ items: { item_paid: makeItem() } });

    const borrowerDb = dbFor(BORROWER_1_UID);

    // Missing expectedReturnDate rejected
    const missingBatch = writeBatch(borrowerDb);
    const { expectedReturnDate: _omittedRet, ...noRet } = makeExchange({ itemId: 'item_paid' });
    missingBatch.set(doc(borrowerDb, 'exchanges', 'ex_missing_ret'), noRet);
    missingBatch.set(doc(borrowerDb, 'exchanges', 'ex_missing_ret', 'secrets', 'handover'), {
      borrowerUid: BORROWER_1_UID,
      pin: '1234',
    });
    await assertFails(missingBatch.commit());

    for (const [suffix, badReturnDate] of [
      ['null', null],
      ['empty', ''],
      ['whitespace', '   '],
      ['number', 12345],
      ['over_160', 'x'.repeat(161)],
    ]) {
      await assertFails(
        createExchangeWithSecretBatch(borrowerDb, {
          exchangeId: `ex_bad_ret_${suffix}`,
          itemId: 'item_paid',
          expectedReturnDate: badReturnDate,
        }),
      );
    }

    // Exact 160 chars and borrower-selected summary accepted cleanly
    await assertSucceeds(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_ret_160_ok',
        itemId: 'item_paid',
        expectedReturnDate: 'x'.repeat(160),
      }),
    );
    await assertSucceeds(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_ret_borrower_choice_ok',
        itemId: 'item_paid',
        requestedDurationMillis: 2 * HOUR_MS,
        expectedReturnDate: 'Within 2 hours of pickup',
      }),
    );
  });

  test('6. Whitespace-only item metadata uses canonical legacy defaults and rejects forged values', async () => {
    await seedDocs({
      items: {
        item_ws_legacy: {
          ownerUid: OWNER_UID,
          title: 'Legacy Drafting Board',
          category: '   ',
          priceLabel: '   ',
          securityDeposit: '   ',
          pickupSpot: '   ',
          maxDuration: '   ',
          isAvailable: true,
          activeExchangeId: '',
          updatedAt: 1000,
        },
      },
    });

    const borrowerDb = dbFor(BORROWER_1_UID);

    // Passing whitespace instead of canonical defaults fails
    await assertFails(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_ws_bad_cat',
        itemId: 'item_ws_legacy',
        title: 'Legacy Drafting Board',
        category: '   ',
        priceLabel: 'FREE',
        isFree: true,
        securityDeposit: 'None',
        pickupSpot: 'Main Library',
        duration: 'Up to 3 days',
      }),
    );
    await assertFails(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_ws_forged_paid',
        itemId: 'item_ws_legacy',
        title: 'Legacy Drafting Board',
        category: 'TECH',
        priceLabel: 'FREE',
        isFree: false,
        securityDeposit: 'None',
        pickupSpot: 'Main Library',
        duration: 'Up to 3 days',
      }),
    );

    // Matching Android ifBlank defaults succeeds
    await assertSucceeds(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_ws_ok',
        itemId: 'item_ws_legacy',
        title: 'Legacy Drafting Board',
        category: 'TECH',
        priceLabel: 'FREE',
        isFree: true,
        securityDeposit: 'None',
        pickupSpot: 'Main Library',
        duration: 'Up to 3 days',
        requestedDurationMillis: 3 * DAY_MS,
        expectedReturnDate: 'Within 3 days of pickup',
      }),
    );
  });

  test('7. Terms stay immutable after creation and CRIT-1 / CRIT-2 protections remain intact', async () => {
    await seedDocs({ items: { item_paid: makeItem() } });

    const borrowerDb = dbFor(BORROWER_1_UID);
    const ownerDb = dbFor(OWNER_UID);

    await assertSucceeds(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_flow',
        itemId: 'item_paid',
        pin: '7420',
      }),
    );

    // Owner accepts + locks item (CRIT-1)
    await assertSucceeds(
      runTransaction(ownerDb, async (tx) => {
        const exRef = doc(ownerDb, 'exchanges', 'ex_flow');
        const itemRef = doc(ownerDb, 'items', 'item_paid');
        await tx.get(exRef);
        await tx.get(itemRef);
        tx.update(exRef, { status: 'HANDOVER_PENDING', currentStepIndex: 3, updatedAt: serverTimestamp(), acceptedAt: serverTimestamp() });
        tx.update(itemRef, { isAvailable: false, activeExchangeId: 'ex_flow', updatedAt: 2000 });
      }),
    );

    // Neither owner nor borrower can alter snapshot terms during later updates
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_flow'), {
        priceLabel: 'INR 999/day',
        updatedAt: serverTimestamp(),
      }),
    );
    await assertFails(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_flow'), {
        requestedDurationMillis: 30 * DAY_MS,
        updatedAt: serverTimestamp(),
      }),
    );

    // Wrong PIN still blocked (CRIT-2); correct PIN succeeds
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_flow'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverVerifiedPin: '0000',
        handoverVerificationMethod: 'MANUAL_OTP',
      }),
    );
    await assertSucceeds(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_flow'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverDate: 'Just now',
        handoverVerifiedPin: '7420',
        handoverVerificationMethod: 'QR_SCAN',
      }),
    );

    // Return + unlock (CRIT-1) still works cleanly
    await assertSucceeds(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_flow'), {
        status: 'RETURN_PENDING',
        currentStepIndex: 5,
        updatedAt: serverTimestamp(),
        returnInitiatedAt: serverTimestamp(),
      }),
    );
    await assertSucceeds(
      runTransaction(ownerDb, async (tx) => {
        const exRef = doc(ownerDb, 'exchanges', 'ex_flow');
        const itemRef = doc(ownerDb, 'items', 'item_paid');
        await tx.get(exRef);
        await tx.get(itemRef);
        tx.update(exRef, { status: 'COMPLETED', currentStepIndex: 7, updatedAt: serverTimestamp(), completedAt: serverTimestamp() });
        tx.update(itemRef, { isAvailable: true, activeExchangeId: '', updatedAt: 5000 });
      }),
    );

    const finalSnap = await assertSucceeds(getDoc(doc(borrowerDb, 'exchanges', 'ex_flow')));
    assert.equal(finalSnap.data().status, 'COMPLETED');
    assert.equal(finalSnap.data().priceLabel, 'INR 50/day');
    assert.equal(finalSnap.data().requestedDurationMillis, DAY_MS);
  });

  test('8. Scheduled availability windows (DATE_RANGE / TIME_WINDOW) enforce request.time boundaries and fail closed on malformed bounds', async () => {
    const now = Date.now();
    await seedDocs({
      items: {
        item_upcoming: makeItem({
          availabilityMode: 'DATE_RANGE',
          availableFromMillis: now + 60_000,
          availableUntilMillis: now + 120_000,
        }),
        item_expired: makeItem({
          availabilityMode: 'TIME_WINDOW',
          availableFromMillis: now - 120_000,
          availableUntilMillis: now - 60_000,
        }),
        item_active_date: makeItem({
          availabilityMode: 'DATE_RANGE',
          availableFromMillis: now - 60_000,
          availableUntilMillis: now + 60_000,
        }),
        item_active_time: makeItem({
          availabilityMode: 'TIME_WINDOW',
          availableFromMillis: now - 60_000,
          availableUntilMillis: now + 60_000,
        }),
        item_open_start: makeItem({
          availabilityMode: 'DATE_RANGE',
          availableUntilMillis: now + 60_000,
        }),
        item_open_end: makeItem({
          availabilityMode: 'TIME_WINDOW',
          availableFromMillis: now - 60_000,
        }),
        item_manual_stale_bounds: makeItem({
          availabilityMode: 'MANUAL',
          availableFromMillis: now + 60_000,
          availableUntilMillis: now - 60_000,
        }),
        item_manual_default: makeItem(),
        item_bad_inverted: makeItem({
          availabilityMode: 'DATE_RANGE',
          availableFromMillis: now + 60_000,
          availableUntilMillis: now + 60_000,
        }),
        item_bad_zero_from: makeItem({
          availabilityMode: 'TIME_WINDOW',
          availableFromMillis: 0,
          availableUntilMillis: now + 60_000,
        }),
        item_bad_neg_until: makeItem({
          availabilityMode: 'DATE_RANGE',
          availableFromMillis: now - 60_000,
          availableUntilMillis: -1,
        }),
        item_bad_string: makeItem({
          availabilityMode: 'TIME_WINDOW',
          availableFromMillis: '2026-12-01',
          availableUntilMillis: now + 60_000,
        }),
        item_bad_float: makeItem({
          availabilityMode: 'DATE_RANGE',
          availableFromMillis: now - 60_000,
          availableUntilMillis: (now + 60_000) + 0.5,
        }),
      },
    });

    const borrower1Db = dbFor(BORROWER_1_UID);
    const borrower2Db = dbFor(BORROWER_2_UID);
    const ownerDb = dbFor(OWNER_UID);

    // 1 & 5. Before start (UPCOMING) and after end (EXPIRED) are rejected
    await assertFails(
      createExchangeWithSecretBatch(borrower1Db, {
        exchangeId: 'ex_sched_upcoming',
        itemId: 'item_upcoming',
      }),
    );
    await assertFails(
      createExchangeWithSecretBatch(borrower1Db, {
        exchangeId: 'ex_sched_expired',
        itemId: 'item_expired',
      }),
    );

    // 3. During active DATE_RANGE & TIME_WINDOW (and optional open bounds) are accepted
    await assertSucceeds(
      createExchangeWithSecretBatch(borrower1Db, {
        exchangeId: 'ex_sched_date_ok',
        itemId: 'item_active_date',
      }),
    );
    await assertSucceeds(
      createExchangeWithSecretBatch(borrower1Db, {
        exchangeId: 'ex_sched_time_ok',
        itemId: 'item_active_time',
      }),
    );
    await assertSucceeds(
      createExchangeWithSecretBatch(borrower1Db, {
        exchangeId: 'ex_sched_open_start_ok',
        itemId: 'item_open_start',
      }),
    );
    await assertSucceeds(
      createExchangeWithSecretBatch(borrower1Db, {
        exchangeId: 'ex_sched_open_end_ok',
        itemId: 'item_open_end',
      }),
    );

    // 6. MANUAL and legacy default always-available items continue working (even with stale bounds)
    await assertSucceeds(
      createExchangeWithSecretBatch(borrower1Db, {
        exchangeId: 'ex_manual_stale_ok',
        itemId: 'item_manual_stale_bounds',
      }),
    );
    await assertSucceeds(
      createExchangeWithSecretBatch(borrower1Db, {
        exchangeId: 'ex_manual_default_ok',
        itemId: 'item_manual_default',
      }),
    );

    // 7. Invalid or contradictory scheduled bounds fail closed
    for (const badItemId of [
      'item_bad_inverted',
      'item_bad_zero_from',
      'item_bad_neg_until',
      'item_bad_string',
      'item_bad_float',
    ]) {
      await assertFails(
        createExchangeWithSecretBatch(borrower1Db, {
          exchangeId: `ex_${badItemId}`,
          itemId: badItemId,
        }),
      );
    }

    // 2 & 4. Live boundary transitions across start (inclusive) and end (exclusive) via request.time
    const transitionStart = Date.now() + 2500;
    const transitionEnd = transitionStart + 4000;
    await seedDocs({
      items: {
        item_live_boundary: makeItem({
          availabilityMode: 'TIME_WINDOW',
          availableFromMillis: transitionStart,
          availableUntilMillis: transitionEnd,
        }),
      },
    });
    // Before start boundary -> rejected
    await assertFails(
      createExchangeWithSecretBatch(borrower1Db, {
        exchangeId: 'ex_boundary_before_start',
        itemId: 'item_live_boundary',
      }),
    );
    // Advance past start boundary into active window -> accepted
    while (Date.now() < transitionStart + 100) {
      await new Promise((r) => setTimeout(r, 100));
    }
    await assertSucceeds(
      createExchangeWithSecretBatch(borrower1Db, {
        exchangeId: 'ex_boundary_in_window',
        itemId: 'item_live_boundary',
      }),
    );
    await assertSucceeds(
      createExchangeWithSecretBatch(borrower2Db, {
        exchangeId: 'ex_boundary_competing',
        borrowerUid: BORROWER_2_UID,
        itemId: 'item_live_boundary',
      }),
    );
    // Advance past end boundary -> new creation rejected, while valid pending request can still be accepted & locked atomically (CRIT-1)
    while (Date.now() < transitionEnd + 100) {
      await new Promise((r) => setTimeout(r, 100));
    }
    await assertFails(
      createExchangeWithSecretBatch(borrower1Db, {
        exchangeId: 'ex_boundary_after_end',
        itemId: 'item_live_boundary',
      }),
    );

    // 8. Owner accepts first legitimate pending request even after window ends; competing acceptance fails atomically
    await assertSucceeds(
      runTransaction(ownerDb, async (tx) => {
        const exRef = doc(ownerDb, 'exchanges', 'ex_boundary_in_window');
        const itemRef = doc(ownerDb, 'items', 'item_live_boundary');
        await tx.get(exRef);
        await tx.get(itemRef);
        tx.update(exRef, { status: 'HANDOVER_PENDING', currentStepIndex: 3, updatedAt: serverTimestamp(), acceptedAt: serverTimestamp() });
        tx.update(itemRef, { isAvailable: false, activeExchangeId: 'ex_boundary_in_window', updatedAt: 2000 });
      }),
    );
    await assertFails(
      runTransaction(ownerDb, async (tx) => {
        const exRef = doc(ownerDb, 'exchanges', 'ex_boundary_competing');
        const itemRef = doc(ownerDb, 'items', 'item_live_boundary');
        await tx.get(exRef);
        await tx.get(itemRef);
        tx.update(exRef, { status: 'HANDOVER_PENDING', currentStepIndex: 3, updatedAt: serverTimestamp(), acceptedAt: serverTimestamp() });
        tx.update(itemRef, { isAvailable: false, activeExchangeId: 'ex_boundary_competing', updatedAt: 2000 });
      }),
    );
  });
});
