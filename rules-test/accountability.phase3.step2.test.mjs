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
  setDoc,
  setLogLevel,
  updateDoc,
  writeBatch,
} from 'firebase/firestore';

const __dirname = dirname(fileURLToPath(import.meta.url));
const RULES_PATH = resolve(__dirname, '../firestore.rules');
const PROJECT_ID = 'demo-borrowbuddy';

const OWNER_UID = 'owner_1';
const BORROWER_UID = 'borrower_1';
const DAY_MS = 86_400_000;

let testEnv;

function makeItem(overrides = {}) {
  return {
    ownerUid: OWNER_UID,
    title: 'Oscilloscope Probe',
    category: 'LAB',
    priceLabel: 'INR 40/day',
    isFree: false,
    securityDeposit: 'INR 400',
    pickupSpot: 'Science Block',
    maxDuration: 'Up to 3 days',
    isAvailable: true,
    activeExchangeId: '',
    updatedAt: 1000,
    ...overrides,
  };
}

function makeExchange(overrides = {}) {
  return {
    ownerUid: OWNER_UID,
    borrowerUid: BORROWER_UID,
    itemId: 'item_1',
    title: 'Oscilloscope Probe',
    category: 'LAB',
    priceLabel: 'INR 40/day',
    isFree: false,
    securityDeposit: 'INR 400',
    pickupSpot: 'Science Block',
    duration: 'Up to 3 days',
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
  { exchangeId = 'ex_ack', pin = '6248', ...exchangeOverrides } = {},
) {
  const data = makeExchange(exchangeOverrides);
  const batch = writeBatch(db);
  batch.set(doc(db, 'exchanges', exchangeId), data);
  batch.set(doc(db, 'exchanges', exchangeId, 'secrets', 'handover'), {
    borrowerUid: BORROWER_UID,
    pin,
  });
  return batch.commit();
}

function dbFor(uid) {
  return testEnv.authenticatedContext(uid).firestore();
}

async function seedDocs({ items = {}, exchanges = {}, secrets = {} }) {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    const consentTs = Timestamp.fromMillis(1733600000000);
    await setDoc(doc(db, 'users', BORROWER_UID), {
      uid: BORROWER_UID,
      name: 'Riya Desai',
      email: 'riya@example.edu',
      createdAt: consentTs,
      profileImage: '',
      accountStatus: 'active',
      termsAccepted: true,
      termsPolicyVersion: '1.0',
      termsAcceptedAt: consentTs,
      privacyPolicyAccepted: true,
      privacyPolicyVersion: '1.0',
      privacyPolicyAcceptedAt: consentTs,
    });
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

describe('BorrowBuddy Accountability Stage B: Borrower Exchange Acknowledgement Rules', () => {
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
  });

  test('1. Valid acknowledgement succeeds and records serverTimestamp()', async () => {
    await seedDocs({ items: { item_1: makeItem() } });
    const borrowerDb = dbFor(BORROWER_UID);

    await assertSucceeds(createExchangeWithSecretBatch(borrowerDb, { exchangeId: 'ex_ack_ok' }));

    const snap = await assertSucceeds(getDoc(doc(borrowerDb, 'exchanges', 'ex_ack_ok')));
    assert.equal(snap.data().borrowerAcknowledged, true);
    assert.equal(snap.data().borrowerAcknowledgementVersion, '1.0');
    assert.ok(snap.data().borrowerAcknowledgedAt instanceof Timestamp);
    assert.equal(snap.data().pin, undefined);
  });

  test('2-4. Missing, false, or non-boolean borrowerAcknowledged is rejected', async () => {
    await seedDocs({ items: { item_1: makeItem() } });
    const borrowerDb = dbFor(BORROWER_UID);

    const missingData = makeExchange();
    delete missingData.borrowerAcknowledged;
    await assertFails(
      (() => {
        const batch = writeBatch(borrowerDb);
        batch.set(doc(borrowerDb, 'exchanges', 'ex_missing_ack'), missingData);
        batch.set(doc(borrowerDb, 'exchanges', 'ex_missing_ack', 'secrets', 'handover'), {
          borrowerUid: BORROWER_UID,
          pin: '6248',
        });
        return batch.commit();
      })(),
    );

    await assertFails(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_false_ack',
        borrowerAcknowledged: false,
      }),
    );

    await assertFails(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_string_ack',
        borrowerAcknowledged: 'true',
      }),
    );
  });

  test('5-6. Missing or incorrect borrowerAcknowledgementVersion is rejected', async () => {
    await seedDocs({ items: { item_1: makeItem() } });
    const borrowerDb = dbFor(BORROWER_UID);

    const missingVersion = makeExchange();
    delete missingVersion.borrowerAcknowledgementVersion;
    await assertFails(
      (() => {
        const batch = writeBatch(borrowerDb);
        batch.set(doc(borrowerDb, 'exchanges', 'ex_missing_ver'), missingVersion);
        batch.set(doc(borrowerDb, 'exchanges', 'ex_missing_ver', 'secrets', 'handover'), {
          borrowerUid: BORROWER_UID,
          pin: '6248',
        });
        return batch.commit();
      })(),
    );

    for (const [idx, badVer] of ['0.9', '2.0', '', null, 1.0].entries()) {
      await assertFails(
        createExchangeWithSecretBatch(borrowerDb, {
          exchangeId: `ex_bad_ver_${idx}`,
          borrowerAcknowledgementVersion: badVer,
        }),
      );
    }
  });

  test('7-9. Missing, client-supplied, or non-request.time borrowerAcknowledgedAt is rejected', async () => {
    await seedDocs({ items: { item_1: makeItem() } });
    const borrowerDb = dbFor(BORROWER_UID);

    const missingTs = makeExchange();
    delete missingTs.borrowerAcknowledgedAt;
    await assertFails(
      (() => {
        const batch = writeBatch(borrowerDb);
        batch.set(doc(borrowerDb, 'exchanges', 'ex_missing_ts'), missingTs);
        batch.set(doc(borrowerDb, 'exchanges', 'ex_missing_ts', 'secrets', 'handover'), {
          borrowerUid: BORROWER_UID,
          pin: '6248',
        });
        return batch.commit();
      })(),
    );

    const pastTs = Timestamp.fromMillis(1733000000000);
    const futureTs = Timestamp.fromMillis(Date.now() + DAY_MS * 10);
    for (const [idx, badTs] of [pastTs, futureTs, Date.now(), null, '2026-12-08'].entries()) {
      await assertFails(
        createExchangeWithSecretBatch(borrowerDb, {
          exchangeId: `ex_bad_ts_${idx}`,
          borrowerAcknowledgedAt: badTs,
        }),
      );
    }
  });

  test('10-11. Post-creation modification or deletion of acknowledgement fields is rejected across transitions', async () => {
    await seedDocs({
      items: { item_1: makeItem() },
    });
    const borrowerDb = dbFor(BORROWER_UID);
    const ownerDb = dbFor(OWNER_UID);

    await assertSucceeds(createExchangeWithSecretBatch(borrowerDb, { exchangeId: 'ex_immut' }));

    // Standalone or in-transition edits/deletions fail
    await assertFails(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_immut'), {
        status: 'CANCELLED',
        currentStepIndex: 1,
        updatedAt: serverTimestamp(),
        cancelledAt: serverTimestamp(),
        borrowerAcknowledged: false,
      }),
    );
    await assertFails(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_immut'), {
        status: 'CANCELLED',
        currentStepIndex: 1,
        updatedAt: serverTimestamp(),
        cancelledAt: serverTimestamp(),
        borrowerAcknowledgementVersion: '2.0',
      }),
    );
    await assertFails(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_immut'), {
        status: 'CANCELLED',
        currentStepIndex: 1,
        updatedAt: serverTimestamp(),
        cancelledAt: serverTimestamp(),
        borrowerAcknowledgedAt: serverTimestamp(),
      }),
    );
    await assertFails(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_immut'), {
        status: 'CANCELLED',
        currentStepIndex: 1,
        updatedAt: serverTimestamp(),
        cancelledAt: serverTimestamp(),
        borrowerAcknowledgedAt: deleteField(),
      }),
    );

    await assertFails(
      runTransaction(ownerDb, async (tx) => {
        const exRef = doc(ownerDb, 'exchanges', 'ex_immut');
        const itemRef = doc(ownerDb, 'items', 'item_1');
        await tx.get(exRef);
        await tx.get(itemRef);
        tx.update(exRef, {
          status: 'HANDOVER_PENDING',
          currentStepIndex: 3,
          updatedAt: serverTimestamp(),
          acceptedAt: serverTimestamp(),
          borrowerAcknowledged: deleteField(),
        });
        tx.update(itemRef, { isAvailable: false, activeExchangeId: 'ex_immut', updatedAt: 2000 });
      }),
    );
  });

  test('12. Legacy exchanges without acknowledgement fields still complete existing lifecycle transitions', async () => {
    const legacyTs = Timestamp.fromMillis(1732000000000);
    await seedDocs({
      items: { item_legacy: makeItem() },
      exchanges: {
        ex_legacy_no_ack: {
          ownerUid: OWNER_UID,
          borrowerUid: BORROWER_UID,
          itemId: 'item_legacy',
          title: 'Oscilloscope Probe',
          category: 'LAB',
          priceLabel: 'INR 40/day',
          isFree: false,
          securityDeposit: 'INR 400',
          pickupSpot: 'Science Block',
          duration: 'Up to 3 days',
          requestedDurationMillis: DAY_MS,
          expectedReturnDate: 'Within 1 day of pickup',
          status: 'AWAITING_RESPONSE',
          currentStepIndex: 1,
          createdAt: legacyTs,
          updatedAt: legacyTs,
        },
      },
      secrets: {
        ex_legacy_no_ack: { borrowerUid: BORROWER_UID, pin: '6248' },
      },
    });

    const ownerDb = dbFor(OWNER_UID);
    const borrowerDb = dbFor(BORROWER_UID);

    await assertSucceeds(
      runTransaction(ownerDb, async (tx) => {
        const exRef = doc(ownerDb, 'exchanges', 'ex_legacy_no_ack');
        const itemRef = doc(ownerDb, 'items', 'item_legacy');
        await tx.get(exRef);
        await tx.get(itemRef);
        tx.update(exRef, {
          status: 'HANDOVER_PENDING',
          currentStepIndex: 3,
          updatedAt: serverTimestamp(),
          acceptedAt: serverTimestamp(),
        });
        tx.update(itemRef, { isAvailable: false, activeExchangeId: 'ex_legacy_no_ack', updatedAt: 2000 });
      }),
    );

    await assertSucceeds(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_legacy_no_ack'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverDate: 'Just now',
        handoverVerifiedPin: '6248',
        handoverVerificationMethod: 'QR_SCAN',
      }),
    );

    await assertSucceeds(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_legacy_no_ack'), {
        status: 'RETURN_PENDING',
        currentStepIndex: 5,
        updatedAt: serverTimestamp(),
        returnInitiatedAt: serverTimestamp(),
      }),
    );

    await assertSucceeds(
      runTransaction(ownerDb, async (tx) => {
        const exRef = doc(ownerDb, 'exchanges', 'ex_legacy_no_ack');
        const itemRef = doc(ownerDb, 'items', 'item_legacy');
        await tx.get(exRef);
        await tx.get(itemRef);
        tx.update(exRef, {
          status: 'COMPLETED',
          currentStepIndex: 7,
          updatedAt: serverTimestamp(),
          completedAt: serverTimestamp(),
        });
        tx.update(itemRef, { isAvailable: true, activeExchangeId: '', updatedAt: 3000 });
      }),
    );
  });
});
