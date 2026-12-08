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
  Timestamp,
  deleteField,
  doc,
  getDoc,
  runTransaction,
  serverTimestamp,
  setLogLevel,
  setDoc,
  updateDoc,
  writeBatch,
} from 'firebase/firestore';

const __dirname = dirname(fileURLToPath(import.meta.url));
const RULES_PATH = resolve(__dirname, '../firestore.rules');
const PROJECT_ID = 'demo-borrowbuddy';

const OWNER_UID = 'owner_1';
const BORROWER_1_UID = 'borrower_1';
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
    itemId: 'item_1',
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

function dbFor(uid) {
  return testEnv.authenticatedContext(uid).firestore();
}

describe('CRIT-3 Phase 2B Firestore server-authoritative lifecycle timestamp rules', () => {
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
      await setDoc(doc(db, 'users', BORROWER_1_UID), {
        uid: BORROWER_1_UID,
        name: BORROWER_1_UID,
        email: `${BORROWER_1_UID}@example.edu`,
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
    });
  });

  test('1. Exchange creation succeeds with serverTimestamp() createdAt/updatedAt and rejects client-supplied or pre-seeded timestamps', async () => {
    await seedDocs({ items: { item_1: makeItem() } });
    const borrowerDb = dbFor(BORROWER_1_UID);

    await assertSucceeds(
      createExchangeWithSecretBatch(borrowerDb, { exchangeId: 'ex_valid_ts' }),
    );
    const validSnap = await assertSucceeds(getDoc(doc(borrowerDb, 'exchanges', 'ex_valid_ts')));
    assert.ok(validSnap.data().createdAt instanceof Timestamp);
    assert.ok(validSnap.data().updatedAt instanceof Timestamp);

    // Reject client numeric, Date, Timestamp.fromMillis, null, and missing createdAt/updatedAt
    const pastTs = Timestamp.fromMillis(1700000000000);
    const futureTs = Timestamp.fromMillis(Date.now() + DAY_MS * 30);
    for (const [suffix, overrides] of [
      ['num_created', { createdAt: 1700000000000 }],
      ['num_updated', { updatedAt: 1700000000000 }],
      ['past_ts_created', { createdAt: pastTs }],
      ['future_ts_updated', { updatedAt: futureTs }],
      ['date_created', { createdAt: new Date(1700000000000) }],
      ['date_updated', { updatedAt: new Date(1700000000000) }],
      ['null_created', { createdAt: null }],
      ['null_updated', { updatedAt: null }],
      ['null_handover_date', { handoverDate: null }],
    ]) {
      await assertFails(
        createExchangeWithSecretBatch(borrowerDb, {
          exchangeId: `ex_bad_${suffix}`,
          ...overrides,
        }),
      );
    }

    // Reject omitted createdAt or omitted updatedAt
    for (const omittedField of ['createdAt', 'updatedAt']) {
      const missingData = makeExchange();
      delete missingData[omittedField];
      const missingBatch = writeBatch(borrowerDb);
      missingBatch.set(doc(borrowerDb, 'exchanges', `ex_missing_${omittedField}`), missingData);
      missingBatch.set(doc(borrowerDb, 'exchanges', `ex_missing_${omittedField}`, 'secrets', 'handover'), {
        borrowerUid: BORROWER_1_UID,
        pin: '7420',
      });
      await assertFails(missingBatch.commit());
    }

    // Reject pre-seeded milestone timestamps (both serverTimestamp() and explicit null) or non-empty handoverDate on create
    for (const milestone of [
      'acceptedAt',
      'declinedAt',
      'handoverAt',
      'returnInitiatedAt',
      'completedAt',
      'cancelledAt',
    ]) {
      await assertFails(
        createExchangeWithSecretBatch(borrowerDb, {
          exchangeId: `ex_pre_${milestone}`,
          [milestone]: serverTimestamp(),
        }),
      );
      await assertFails(
        createExchangeWithSecretBatch(borrowerDb, {
          exchangeId: `ex_pre_null_${milestone}`,
          [milestone]: null,
        }),
      );
    }

    await assertFails(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_pre_handover_date',
        handoverDate: '01 Jan 2020',
      }),
    );
  });

  test('2. ACCEPT requires serverTimestamp() acceptedAt & updatedAt alongside CRIT-1 atomic item lock', async () => {
    await seedDocs({
      items: { item_1: makeItem() },
      exchanges: {
        ex_1: {
          ...makeExchange(),
          createdAt: Timestamp.fromMillis(1733000000000),
          updatedAt: Timestamp.fromMillis(1733000000000),
        },
      },
    });
    const ownerDb = dbFor(OWNER_UID);

    const runAccept = (exchangeUpdates) =>
      runTransaction(ownerDb, async (tx) => {
        const exRef = doc(ownerDb, 'exchanges', 'ex_1');
        const itemRef = doc(ownerDb, 'items', 'item_1');
        await tx.get(exRef);
        await tx.get(itemRef);
        tx.update(exRef, exchangeUpdates);
        tx.update(itemRef, { isAvailable: false, activeExchangeId: 'ex_1', updatedAt: 2000 });
      });

    // Missing acceptedAt rejected
    await assertFails(
      runAccept({ status: 'HANDOVER_PENDING', currentStepIndex: 3, updatedAt: serverTimestamp() }),
    );
    // Client-supplied numeric or past Timestamp acceptedAt rejected
    await assertFails(
      runAccept({
        status: 'HANDOVER_PENDING',
        currentStepIndex: 3,
        updatedAt: serverTimestamp(),
        acceptedAt: 2000,
      }),
    );
    await assertFails(
      runAccept({
        status: 'HANDOVER_PENDING',
        currentStepIndex: 3,
        updatedAt: serverTimestamp(),
        acceptedAt: Timestamp.fromMillis(1733000001000),
      }),
    );
    // Forged updatedAt rejected even with valid acceptedAt
    await assertFails(
      runAccept({
        status: 'HANDOVER_PENDING',
        currentStepIndex: 3,
        updatedAt: 2000,
        acceptedAt: serverTimestamp(),
      }),
    );
    // Setting unrelated milestone rejected
    await assertFails(
      runAccept({
        status: 'HANDOVER_PENDING',
        currentStepIndex: 3,
        updatedAt: serverTimestamp(),
        acceptedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
      }),
    );

    // Valid ACCEPT with CRIT-1 lock + server timestamps succeeds
    await assertSucceeds(
      runAccept({
        status: 'HANDOVER_PENDING',
        currentStepIndex: 3,
        updatedAt: serverTimestamp(),
        acceptedAt: serverTimestamp(),
      }),
    );
    const snap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_1')));
    assert.equal(snap.data().status, 'HANDOVER_PENDING');
    assert.ok(snap.data().acceptedAt instanceof Timestamp);
    assert.ok(snap.data().updatedAt instanceof Timestamp);
  });

  test('3. DECLINE requires serverTimestamp() declinedAt & updatedAt and rejects unrelated or forged timestamps', async () => {
    await seedDocs({
      items: { item_1: makeItem() },
      exchanges: {
        ex_dec: {
          ...makeExchange(),
          createdAt: Timestamp.fromMillis(1733000000000),
          updatedAt: Timestamp.fromMillis(1733000000000),
        },
      },
    });
    const ownerDb = dbFor(OWNER_UID);

    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_dec'), {
        status: 'DECLINED',
        currentStepIndex: 1,
        updatedAt: serverTimestamp(),
      }),
    );
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_dec'), {
        status: 'DECLINED',
        currentStepIndex: 1,
        updatedAt: serverTimestamp(),
        declinedAt: 2000,
      }),
    );
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_dec'), {
        status: 'DECLINED',
        currentStepIndex: 1,
        updatedAt: 2000,
        declinedAt: serverTimestamp(),
      }),
    );
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_dec'), {
        status: 'DECLINED',
        currentStepIndex: 1,
        updatedAt: serverTimestamp(),
        declinedAt: serverTimestamp(),
        cancelledAt: serverTimestamp(),
      }),
    );

    await assertSucceeds(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_dec'), {
        status: 'DECLINED',
        currentStepIndex: 1,
        updatedAt: serverTimestamp(),
        declinedAt: serverTimestamp(),
      }),
    );
    const snap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_dec')));
    assert.equal(snap.data().status, 'DECLINED');
    assert.ok(snap.data().declinedAt instanceof Timestamp);
  });

  test('4. BORROWED requires serverTimestamp() handoverAt & updatedAt while enforcing CRIT-2 PIN verification', async () => {
    await seedDocs({
      items: { item_1: makeItem({ isAvailable: false, activeExchangeId: 'ex_ho' }) },
      exchanges: {
        ex_ho: {
          ...makeExchange({ status: 'HANDOVER_PENDING', currentStepIndex: 3 }),
          createdAt: Timestamp.fromMillis(1733000000000),
          updatedAt: Timestamp.fromMillis(1733000010000),
          acceptedAt: Timestamp.fromMillis(1733000010000),
        },
      },
      secrets: {
        ex_ho: { borrowerUid: BORROWER_1_UID, pin: '7420' },
      },
    });
    const ownerDb = dbFor(OWNER_UID);

    // Missing handoverAt rejected
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_ho'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverDate: 'Just now',
        handoverVerifiedPin: '7420',
        handoverVerificationMethod: 'QR_SCAN',
      }),
    );
    // Forged past/numeric handoverAt rejected
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_ho'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: Timestamp.fromMillis(1600000000000),
        handoverDate: 'Just now',
        handoverVerifiedPin: '7420',
        handoverVerificationMethod: 'QR_SCAN',
      }),
    );
    // Wrong PIN still rejected even with valid serverTimestamp()s (CRIT-2 intact)
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_ho'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverDate: 'Just now',
        handoverVerifiedPin: '0000',
        handoverVerificationMethod: 'MANUAL_OTP',
      }),
    );
    // Unrelated milestone or oversized handoverDate rejected
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_ho'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        completedAt: serverTimestamp(),
        handoverDate: 'Just now',
        handoverVerifiedPin: '7420',
        handoverVerificationMethod: 'QR_SCAN',
      }),
    );
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_ho'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverDate: 'x'.repeat(41),
        handoverVerifiedPin: '7420',
        handoverVerificationMethod: 'QR_SCAN',
      }),
    );
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_ho'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverDate: null,
        handoverVerifiedPin: '7420',
        handoverVerificationMethod: 'QR_SCAN',
      }),
    );

    // Cannot overwrite an already-populated non-empty handoverDate during BORROWED
    await seedDocs({
      items: { item_pop: makeItem({ isAvailable: false, activeExchangeId: 'ex_ho_pop' }) },
      exchanges: {
        ex_ho_pop: {
          ...makeExchange({ itemId: 'item_pop', status: 'HANDOVER_PENDING', currentStepIndex: 3, handoverDate: '15 Nov 2026' }),
          createdAt: Timestamp.fromMillis(1733000000000),
          updatedAt: Timestamp.fromMillis(1733000010000),
          acceptedAt: Timestamp.fromMillis(1733000010000),
        },
      },
      secrets: {
        ex_ho_pop: { borrowerUid: BORROWER_1_UID, pin: '7420' },
      },
    });
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_ho_pop'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverDate: '01 Jan 2027',
        handoverVerifiedPin: '7420',
        handoverVerificationMethod: 'QR_SCAN',
      }),
    );
    await assertSucceeds(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_ho_pop'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverVerifiedPin: '7420',
        handoverVerificationMethod: 'QR_SCAN',
      }),
    );
    const popSnap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_ho_pop')));
    assert.equal(popSnap.data().handoverDate, '15 Nov 2026');

    // Valid BORROWED transition succeeds
    await assertSucceeds(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_ho'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverDate: 'Just now',
        handoverVerifiedPin: '7420',
        handoverVerificationMethod: 'QR_SCAN',
      }),
    );
    const snap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_ho')));
    assert.equal(snap.data().status, 'BORROWED');
    assert.ok(snap.data().handoverAt instanceof Timestamp);
    assert.equal(snap.data().acceptedAt.toMillis(), 1733000010000);
  });

  test('5. RETURN_PENDING & COMPLETED enforce returnInitiatedAt/completedAt, protect handoverAt/createdAt, and retain CRIT-1 unlock', async () => {
    const tCreated = Timestamp.fromMillis(1733000000000);
    const tAccepted = Timestamp.fromMillis(1733000010000);
    const tHandover = Timestamp.fromMillis(1733000020000);

    await seedDocs({
      items: { item_1: makeItem({ isAvailable: false, activeExchangeId: 'ex_ret' }) },
      exchanges: {
        ex_ret: {
          ...makeExchange({ status: 'BORROWED', currentStepIndex: 4 }),
          createdAt: tCreated,
          updatedAt: tHandover,
          acceptedAt: tAccepted,
          handoverAt: tHandover,
        },
      },
    });
    const borrowerDb = dbFor(BORROWER_1_UID);
    const ownerDb = dbFor(OWNER_UID);

    // Missing or forged returnInitiatedAt rejected; modifying handoverAt rejected
    await assertFails(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_ret'), {
        status: 'RETURN_PENDING',
        currentStepIndex: 5,
        updatedAt: serverTimestamp(),
      }),
    );
    await assertFails(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_ret'), {
        status: 'RETURN_PENDING',
        currentStepIndex: 5,
        updatedAt: serverTimestamp(),
        returnInitiatedAt: 1733000030000,
      }),
    );
    await assertFails(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_ret'), {
        status: 'RETURN_PENDING',
        currentStepIndex: 5,
        updatedAt: serverTimestamp(),
        returnInitiatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
      }),
    );
    await assertFails(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_ret'), {
        status: 'RETURN_PENDING',
        currentStepIndex: 5,
        updatedAt: serverTimestamp(),
        returnInitiatedAt: serverTimestamp(),
        handoverAt: deleteField(),
      }),
    );
    await assertFails(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_ret'), {
        status: 'RETURN_PENDING',
        currentStepIndex: 5,
        updatedAt: serverTimestamp(),
        returnInitiatedAt: serverTimestamp(),
        createdAt: serverTimestamp(),
      }),
    );
    await assertFails(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_ret'), {
        status: 'RETURN_PENDING',
        currentStepIndex: 5,
        updatedAt: serverTimestamp(),
        returnInitiatedAt: serverTimestamp(),
        completedAt: serverTimestamp(),
      }),
    );

    await assertSucceeds(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_ret'), {
        status: 'RETURN_PENDING',
        currentStepIndex: 5,
        updatedAt: serverTimestamp(),
        returnInitiatedAt: serverTimestamp(),
      }),
    );

    const runComplete = (exchangeUpdates) =>
      runTransaction(ownerDb, async (tx) => {
        const exRef = doc(ownerDb, 'exchanges', 'ex_ret');
        const itemRef = doc(ownerDb, 'items', 'item_1');
        await tx.get(exRef);
        await tx.get(itemRef);
        tx.update(exRef, exchangeUpdates);
        tx.update(itemRef, { isAvailable: true, activeExchangeId: '', updatedAt: 3000 });
      });

    // Missing/forged completedAt, mutated handoverAt/returnInitiatedAt, or forged updatedAt fail
    await assertFails(
      runComplete({ status: 'COMPLETED', currentStepIndex: 7, updatedAt: serverTimestamp() }),
    );
    await assertFails(
      runComplete({
        status: 'COMPLETED',
        currentStepIndex: 7,
        updatedAt: serverTimestamp(),
        completedAt: 1733000040000,
      }),
    );
    await assertFails(
      runComplete({
        status: 'COMPLETED',
        currentStepIndex: 7,
        updatedAt: 1733000040000,
        completedAt: serverTimestamp(),
      }),
    );
    await assertFails(
      runComplete({
        status: 'COMPLETED',
        currentStepIndex: 7,
        updatedAt: serverTimestamp(),
        completedAt: serverTimestamp(),
        handoverAt: Timestamp.fromMillis(1733000099000),
      }),
    );
    await assertFails(
      runComplete({
        status: 'COMPLETED',
        currentStepIndex: 7,
        updatedAt: serverTimestamp(),
        completedAt: serverTimestamp(),
        returnInitiatedAt: deleteField(),
      }),
    );

    // Valid atomic completion + CRIT-1 unlock succeeds and preserves earlier milestones verbatim
    await assertSucceeds(
      runComplete({
        status: 'COMPLETED',
        currentStepIndex: 7,
        updatedAt: serverTimestamp(),
        completedAt: serverTimestamp(),
      }),
    );
    const completedSnap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_ret')));
    assert.equal(completedSnap.data().status, 'COMPLETED');
    assert.equal(completedSnap.data().createdAt.toMillis(), tCreated.toMillis());
    assert.equal(completedSnap.data().acceptedAt.toMillis(), tAccepted.toMillis());
    assert.equal(completedSnap.data().handoverAt.toMillis(), tHandover.toMillis());
    assert.ok(completedSnap.data().returnInitiatedAt instanceof Timestamp);
    assert.ok(completedSnap.data().completedAt instanceof Timestamp);
    assert.ok(completedSnap.data().updatedAt instanceof Timestamp);
  });

  test('6. CANCELLED enforces serverTimestamp() cancelledAt & updatedAt for both awaiting and locked exchanges', async () => {
    await seedDocs({
      items: {
        item_unlocked: makeItem(),
        item_locked: makeItem({ isAvailable: false, activeExchangeId: 'ex_locked' }),
      },
      exchanges: {
        ex_awaiting: {
          ...makeExchange({ itemId: 'item_unlocked', status: 'AWAITING_RESPONSE', currentStepIndex: 1 }),
          createdAt: Timestamp.fromMillis(1733000000000),
          updatedAt: Timestamp.fromMillis(1733000000000),
        },
        ex_locked: {
          ...makeExchange({ itemId: 'item_locked', status: 'HANDOVER_PENDING', currentStepIndex: 3 }),
          createdAt: Timestamp.fromMillis(1733000000000),
          updatedAt: Timestamp.fromMillis(1733000010000),
          acceptedAt: Timestamp.fromMillis(1733000010000),
        },
      },
    });
    const borrowerDb = dbFor(BORROWER_1_UID);

    await assertFails(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_awaiting'), {
        status: 'CANCELLED',
        currentStepIndex: 1,
        updatedAt: serverTimestamp(),
      }),
    );
    await assertFails(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_awaiting'), {
        status: 'CANCELLED',
        currentStepIndex: 1,
        updatedAt: serverTimestamp(),
        cancelledAt: 2000,
      }),
    );
    await assertSucceeds(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_awaiting'), {
        status: 'CANCELLED',
        currentStepIndex: 1,
        updatedAt: serverTimestamp(),
        cancelledAt: serverTimestamp(),
      }),
    );

    const runLockedCancel = (exchangeUpdates) =>
      runTransaction(borrowerDb, async (tx) => {
        const exRef = doc(borrowerDb, 'exchanges', 'ex_locked');
        const itemRef = doc(borrowerDb, 'items', 'item_locked');
        await tx.get(exRef);
        await tx.get(itemRef);
        tx.update(exRef, exchangeUpdates);
        tx.update(itemRef, { isAvailable: true, activeExchangeId: '', updatedAt: 2500 });
      });

    await assertFails(
      runLockedCancel({ status: 'CANCELLED', currentStepIndex: 1, updatedAt: serverTimestamp() }),
    );
    await assertFails(
      runLockedCancel({
        status: 'CANCELLED',
        currentStepIndex: 1,
        updatedAt: serverTimestamp(),
        cancelledAt: serverTimestamp(),
        acceptedAt: deleteField(),
      }),
    );
    await assertSucceeds(
      runLockedCancel({
        status: 'CANCELLED',
        currentStepIndex: 1,
        updatedAt: serverTimestamp(),
        cancelledAt: serverTimestamp(),
      }),
    );
    const snap = await assertSucceeds(getDoc(doc(borrowerDb, 'exchanges', 'ex_locked')));
    assert.equal(snap.data().status, 'CANCELLED');
    assert.equal(snap.data().acceptedAt.toMillis(), 1733000010000);
    assert.ok(snap.data().cancelledAt instanceof Timestamp);
  });

  test('7. Legacy exchanges lacking milestone fields remain cleanly updatable across all transitions', async () => {
    await seedDocs({
      items: {
        item_legacy_ho: makeItem({ isAvailable: false, activeExchangeId: 'ex_legacy_ho' }),
        item_legacy_overdue: makeItem({ isAvailable: false, activeExchangeId: 'ex_legacy_overdue' }),
      },
      exchanges: {
        ex_legacy_ho: {
          ownerUid: OWNER_UID,
          borrowerUid: BORROWER_1_UID,
          itemId: 'item_legacy_ho',
          title: 'Legacy Calculator',
          status: 'HANDOVER_PENDING',
          currentStepIndex: 3,
          pin: '4321',
          createdAt: 1700000000000,
          updatedAt: 1700000005000,
        },
        ex_legacy_overdue: {
          ownerUid: OWNER_UID,
          borrowerUid: BORROWER_1_UID,
          itemId: 'item_legacy_overdue',
          title: 'Legacy Tripod',
          status: 'OVERDUE',
          currentStepIndex: 4,
          pin: '1111',
          createdAt: 1700000000000,
          updatedAt: 1700000009000,
        },
      },
    });
    const ownerDb = dbFor(OWNER_UID);
    const borrowerDb = dbFor(BORROWER_1_UID);

    // Legacy HANDOVER_PENDING missing acceptedAt still completes CRIT-2 PIN handover -> BORROWED
    await assertSucceeds(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_legacy_ho'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverDate: 'Just now',
        handoverVerifiedPin: '4321',
        handoverVerificationMethod: 'MANUAL_OTP',
      }),
    );

    // Legacy BORROWED without handoverAt & legacy OVERDUE can still initiate return -> RETURN_PENDING
    await assertSucceeds(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_legacy_overdue'), {
        status: 'RETURN_PENDING',
        currentStepIndex: 5,
        updatedAt: serverTimestamp(),
        returnInitiatedAt: serverTimestamp(),
      }),
    );

    // Completing legacy exchange unlocks item atomically without fabricating handoverAt
    await assertSucceeds(
      runTransaction(ownerDb, async (tx) => {
        const exRef = doc(ownerDb, 'exchanges', 'ex_legacy_overdue');
        const itemRef = doc(ownerDb, 'items', 'item_legacy_overdue');
        await tx.get(exRef);
        await tx.get(itemRef);
        tx.update(exRef, {
          status: 'COMPLETED',
          currentStepIndex: 7,
          updatedAt: serverTimestamp(),
          completedAt: serverTimestamp(),
        });
        tx.update(itemRef, { isAvailable: true, activeExchangeId: '', updatedAt: 4000 });
      }),
    );

    const legacyDone = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_legacy_overdue')));
    assert.equal(legacyDone.data().status, 'COMPLETED');
    assert.equal(legacyDone.data().createdAt, 1700000000000);
    assert.equal('handoverAt' in legacyDone.data(), false);
    assert.ok(legacyDone.data().returnInitiatedAt instanceof Timestamp);
    assert.ok(legacyDone.data().completedAt instanceof Timestamp);
  });

  test('8. Table-driven negative matrix covers missing/null/forged updatedAt & milestones, unrelated injection, and overwrite across all transitions', async () => {
    const tCreated = Timestamp.fromMillis(1733000000000);
    const tAccepted = Timestamp.fromMillis(1733000010000);
    const tHandover = Timestamp.fromMillis(1733000020000);
    const tReturnInit = Timestamp.fromMillis(1733000030000);
    const arbitraryTs = Timestamp.fromMillis(1733000099000);

    await seedDocs({
      items: {
        item_acc: makeItem(),
        item_dec: makeItem(),
        item_ho: makeItem({ isAvailable: false, activeExchangeId: 'ex_m_ho' }),
        item_ret: makeItem({ isAvailable: false, activeExchangeId: 'ex_m_ret' }),
        item_comp: makeItem({ isAvailable: false, activeExchangeId: 'ex_m_comp' }),
        item_can: makeItem({ isAvailable: false, activeExchangeId: 'ex_m_can' }),
      },
      exchanges: {
        ex_m_acc: { ...makeExchange({ itemId: 'item_acc' }), createdAt: tCreated, updatedAt: tCreated },
        ex_m_dec: { ...makeExchange({ itemId: 'item_dec' }), createdAt: tCreated, updatedAt: tCreated },
        ex_m_ho: {
          ...makeExchange({ itemId: 'item_ho', status: 'HANDOVER_PENDING', currentStepIndex: 3 }),
          createdAt: tCreated,
          updatedAt: tAccepted,
          acceptedAt: tAccepted,
        },
        ex_m_ret: {
          ...makeExchange({ itemId: 'item_ret', status: 'BORROWED', currentStepIndex: 4 }),
          createdAt: tCreated,
          updatedAt: tHandover,
          acceptedAt: tAccepted,
          handoverAt: tHandover,
        },
        ex_m_comp: {
          ...makeExchange({ itemId: 'item_comp', status: 'RETURN_PENDING', currentStepIndex: 5 }),
          createdAt: tCreated,
          updatedAt: tReturnInit,
          acceptedAt: tAccepted,
          handoverAt: tHandover,
          returnInitiatedAt: tReturnInit,
        },
        ex_m_can: {
          ...makeExchange({ itemId: 'item_can', status: 'HANDOVER_PENDING', currentStepIndex: 3 }),
          createdAt: tCreated,
          updatedAt: tAccepted,
          acceptedAt: tAccepted,
        },
      },
      secrets: {
        ex_m_ho: { borrowerUid: BORROWER_1_UID, pin: '7420' },
      },
    });

    const ownerDb = dbFor(OWNER_UID);
    const borrowerDb = dbFor(BORROWER_1_UID);

    const transitions = [
      {
        name: 'ACCEPT',
        db: ownerDb,
        exId: 'ex_m_acc',
        milestone: 'acceptedAt',
        unrelated: 'handoverAt',
        existingToProtect: 'createdAt',
        base: { status: 'HANDOVER_PENDING', currentStepIndex: 3 },
        exec: (db, exId, payload) =>
          runTransaction(db, async (tx) => {
            const exRef = doc(db, 'exchanges', exId);
            const itemRef = doc(db, 'items', 'item_acc');
            await tx.get(exRef);
            await tx.get(itemRef);
            tx.update(exRef, payload);
            tx.update(itemRef, { isAvailable: false, activeExchangeId: exId, updatedAt: 2000 });
          }),
      },
      {
        name: 'DECLINE',
        db: ownerDb,
        exId: 'ex_m_dec',
        milestone: 'declinedAt',
        unrelated: 'cancelledAt',
        existingToProtect: 'createdAt',
        base: { status: 'DECLINED', currentStepIndex: 1 },
        exec: (db, exId, payload) => updateDoc(doc(db, 'exchanges', exId), payload),
      },
      {
        name: 'BORROWED',
        db: ownerDb,
        exId: 'ex_m_ho',
        milestone: 'handoverAt',
        unrelated: 'completedAt',
        existingToProtect: 'acceptedAt',
        base: {
          status: 'BORROWED',
          currentStepIndex: 4,
          handoverDate: 'Just now',
          handoverVerifiedPin: '7420',
          handoverVerificationMethod: 'QR_SCAN',
        },
        exec: (db, exId, payload) => updateDoc(doc(db, 'exchanges', exId), payload),
      },
      {
        name: 'RETURN_PENDING',
        db: borrowerDb,
        exId: 'ex_m_ret',
        milestone: 'returnInitiatedAt',
        unrelated: 'completedAt',
        existingToProtect: 'handoverAt',
        base: { status: 'RETURN_PENDING', currentStepIndex: 5 },
        exec: (db, exId, payload) => updateDoc(doc(db, 'exchanges', exId), payload),
      },
      {
        name: 'COMPLETED',
        db: ownerDb,
        exId: 'ex_m_comp',
        milestone: 'completedAt',
        unrelated: 'cancelledAt',
        existingToProtect: 'handoverAt',
        base: { status: 'COMPLETED', currentStepIndex: 7 },
        exec: (db, exId, payload) =>
          runTransaction(db, async (tx) => {
            const exRef = doc(db, 'exchanges', exId);
            const itemRef = doc(db, 'items', 'item_comp');
            await tx.get(exRef);
            await tx.get(itemRef);
            tx.update(exRef, payload);
            tx.update(itemRef, { isAvailable: true, activeExchangeId: '', updatedAt: 3000 });
          }),
      },
      {
        name: 'CANCELLED',
        db: borrowerDb,
        exId: 'ex_m_can',
        milestone: 'cancelledAt',
        unrelated: 'declinedAt',
        existingToProtect: 'acceptedAt',
        base: { status: 'CANCELLED', currentStepIndex: 1 },
        exec: (db, exId, payload) =>
          runTransaction(db, async (tx) => {
            const exRef = doc(db, 'exchanges', exId);
            const itemRef = doc(db, 'items', 'item_can');
            await tx.get(exRef);
            await tx.get(itemRef);
            tx.update(exRef, payload);
            tx.update(itemRef, { isAvailable: true, activeExchangeId: '', updatedAt: 4000 });
          }),
      },
    ];

    for (const t of transitions) {
      const valid = { ...t.base, updatedAt: serverTimestamp(), [t.milestone]: serverTimestamp() };
      const { [t.milestone]: _omitMilestone, ...missingMilestone } = valid;
      const { updatedAt: _omitUpdated, ...missingUpdated } = valid;

      const badPayloads = [
        missingMilestone,
        { ...valid, [t.milestone]: null },
        { ...valid, [t.milestone]: 2000 },
        { ...valid, [t.milestone]: arbitraryTs },
        missingUpdated,
        { ...valid, updatedAt: null },
        { ...valid, updatedAt: 2000 },
        { ...valid, updatedAt: arbitraryTs },
        { ...valid, [t.unrelated]: serverTimestamp() },
        { ...valid, [t.existingToProtect]: serverTimestamp() },
        { ...valid, [t.existingToProtect]: deleteField() },
      ];

      for (const payload of badPayloads) {
        await assertFails(t.exec(t.db, t.exId, payload));
      }

      // After all negative probes fail, the legitimate transition still succeeds cleanly
      await assertSucceeds(t.exec(t.db, t.exId, valid));
    }
  });

  test('9. L-1: Legacy documents with explicit null lifecycle & handoverDate fields transition cleanly while preserving immutability of non-null milestones', async () => {
    const tCreated = Timestamp.fromMillis(1700000000000);
    await seedDocs({
      items: {
        item_ln_acc: makeItem(),
        item_ln_dec: makeItem(),
        item_ln_ho: makeItem({ isAvailable: false, activeExchangeId: 'ex_ln_ho' }),
        item_ln_can: makeItem({ isAvailable: false, activeExchangeId: 'ex_ln_can' }),
      },
      exchanges: {
        ex_ln_flow: {
          ...makeExchange({ itemId: 'item_ln_acc', status: 'AWAITING_RESPONSE', currentStepIndex: 1 }),
          createdAt: tCreated,
          updatedAt: 1700000001000,
          acceptedAt: null,
          handoverAt: null,
          returnInitiatedAt: null,
          completedAt: null,
          cancelledAt: null,
          declinedAt: null,
          handoverDate: null,
        },
        ex_ln_dec: {
          ...makeExchange({ itemId: 'item_ln_dec', status: 'AWAITING_RESPONSE', currentStepIndex: 1 }),
          createdAt: 1700000000000,
          updatedAt: 1700000001000,
          declinedAt: null,
        },
        ex_ln_ho: {
          ...makeExchange({ itemId: 'item_ln_ho', status: 'HANDOVER_PENDING', currentStepIndex: 3 }),
          pin: '4321',
          createdAt: 1700000000000,
          updatedAt: 1700000001000,
          acceptedAt: Timestamp.fromMillis(1700000002000),
          handoverAt: null,
          handoverDate: null,
        },
        ex_ln_can: {
          ...makeExchange({ itemId: 'item_ln_can', status: 'HANDOVER_PENDING', currentStepIndex: 3 }),
          createdAt: 1700000000000,
          updatedAt: 1700000001000,
          acceptedAt: Timestamp.fromMillis(1700000002000),
          cancelledAt: null,
        },
      },
    });
    const ownerDb = dbFor(OWNER_UID);
    const borrowerDb = dbFor(BORROWER_1_UID);

    // 1. Legacy null acceptedAt -> serverTimestamp() succeeds (forged null/number still fails)
    await assertFails(
      runTransaction(ownerDb, async (tx) => {
        const exRef = doc(ownerDb, 'exchanges', 'ex_ln_flow');
        const itemRef = doc(ownerDb, 'items', 'item_ln_acc');
        await tx.get(exRef);
        await tx.get(itemRef);
        tx.update(exRef, { status: 'HANDOVER_PENDING', currentStepIndex: 3, updatedAt: serverTimestamp(), acceptedAt: null });
        tx.update(itemRef, { isAvailable: false, activeExchangeId: 'ex_ln_flow', updatedAt: 2000 });
      }),
    );
    await assertSucceeds(
      runTransaction(ownerDb, async (tx) => {
        const exRef = doc(ownerDb, 'exchanges', 'ex_ln_flow');
        const itemRef = doc(ownerDb, 'items', 'item_ln_acc');
        await tx.get(exRef);
        await tx.get(itemRef);
        tx.update(exRef, { status: 'HANDOVER_PENDING', currentStepIndex: 3, updatedAt: serverTimestamp(), acceptedAt: serverTimestamp() });
        tx.update(itemRef, { isAvailable: false, activeExchangeId: 'ex_ln_flow', updatedAt: 2000 });
      }),
    );

    // 2. Legacy explicit null handoverDate & null handoverAt -> BORROWED succeeds with string handoverDate, rejects null handoverAt & bad handoverDate
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_ln_ho'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: null,
        handoverDate: 'Just now',
        handoverVerifiedPin: '4321',
        handoverVerificationMethod: 'MANUAL_OTP',
      }),
    );
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_ln_ho'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverDate: 'x'.repeat(41),
        handoverVerifiedPin: '4321',
        handoverVerificationMethod: 'MANUAL_OTP',
      }),
    );
    await assertSucceeds(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_ln_ho'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverDate: 'Just now',
        handoverVerifiedPin: '4321',
        handoverVerificationMethod: 'MANUAL_OTP',
      }),
    );

    // Non-null handoverAt & acceptedAt remain strictly immutable during subsequent transitions
    await assertFails(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_ln_ho'), {
        status: 'RETURN_PENDING',
        currentStepIndex: 5,
        updatedAt: serverTimestamp(),
        returnInitiatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
      }),
    );
    await assertSucceeds(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_ln_ho'), {
        status: 'RETURN_PENDING',
        currentStepIndex: 5,
        updatedAt: serverTimestamp(),
        returnInitiatedAt: serverTimestamp(),
      }),
    );
    await assertSucceeds(
      runTransaction(ownerDb, async (tx) => {
        const exRef = doc(ownerDb, 'exchanges', 'ex_ln_ho');
        const itemRef = doc(ownerDb, 'items', 'item_ln_ho');
        await tx.get(exRef);
        await tx.get(itemRef);
        tx.update(exRef, { status: 'COMPLETED', currentStepIndex: 7, updatedAt: serverTimestamp(), completedAt: serverTimestamp() });
        tx.update(itemRef, { isAvailable: true, activeExchangeId: '', updatedAt: 3000 });
      }),
    );

    // 3. Legacy null declinedAt and null cancelledAt succeed with serverTimestamp()
    await assertSucceeds(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_ln_dec'), {
        status: 'DECLINED',
        currentStepIndex: 1,
        updatedAt: serverTimestamp(),
        declinedAt: serverTimestamp(),
      }),
    );
    await assertSucceeds(
      runTransaction(borrowerDb, async (tx) => {
        const exRef = doc(borrowerDb, 'exchanges', 'ex_ln_can');
        const itemRef = doc(borrowerDb, 'items', 'item_ln_can');
        await tx.get(exRef);
        await tx.get(itemRef);
        tx.update(exRef, { status: 'CANCELLED', currentStepIndex: 1, updatedAt: serverTimestamp(), cancelledAt: serverTimestamp() });
        tx.update(itemRef, { isAvailable: true, activeExchangeId: '', updatedAt: 4000 });
      }),
    );

    // Legacy document with handoverDate: null can also complete BORROWED cleanly without modifying handoverDate
    await seedDocs({
      items: { item_ln_ho_keep: makeItem({ isAvailable: false, activeExchangeId: 'ex_ln_ho_keep' }) },
      exchanges: {
        ex_ln_ho_keep: {
          ...makeExchange({ itemId: 'item_ln_ho_keep', status: 'HANDOVER_PENDING', currentStepIndex: 3 }),
          pin: '4321',
          createdAt: 1700000000000,
          updatedAt: 1700000001000,
          acceptedAt: Timestamp.fromMillis(1700000002000),
          handoverAt: null,
          handoverDate: null,
        },
      },
    });
    await assertSucceeds(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_ln_ho_keep'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverVerifiedPin: '4321',
        handoverVerificationMethod: 'MANUAL_OTP',
      }),
    );
    const keepNullSnap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_ln_ho_keep')));
    assert.equal(keepNullSnap.data().status, 'BORROWED');
    assert.equal(keepNullSnap.data().handoverDate, null);

    const finalSnap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_ln_ho')));
    assert.equal(finalSnap.data().status, 'COMPLETED');
    assert.equal(finalSnap.data().acceptedAt.toMillis(), 1700000002000);
    assert.ok(finalSnap.data().handoverAt instanceof Timestamp);
    assert.ok(finalSnap.data().returnInitiatedAt instanceof Timestamp);
    assert.ok(finalSnap.data().completedAt instanceof Timestamp);
    assert.equal(finalSnap.data().handoverDate, 'Just now');
  });
});
