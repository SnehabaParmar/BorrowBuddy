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
  collection,
  deleteDoc,
  doc,
  getDoc,
  getDocs,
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
const THIRD_PARTY_UID = 'student_3';

let testEnv;

function makeItem(overrides = {}) {
  return {
    ownerUid: OWNER_UID,
    title: 'Oscilloscope Probe Kit',
    priceLabel: 'INR 40/day',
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
    title: 'Oscilloscope Probe Kit',
    category: 'TECH',
    priceLabel: 'INR 40/day',
    isFree: false,
    securityDeposit: 'None',
    pickupSpot: 'Main Library',
    duration: 'Up to 3 days',
    requestedDurationMillis: 86400000,
    expectedReturnDate: '1 day after pickup',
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
  const batch = writeBatch(db);
  batch.set(
    doc(db, 'exchanges', exchangeId),
    makeExchange({ borrowerUid, ...exchangeOverrides }),
  );
  batch.set(doc(db, 'exchanges', exchangeId, 'secrets', 'handover'), {
    borrowerUid,
    pin,
  });
  return batch.commit();
}

describe('CRIT-2 Firestore handover PIN secret isolation & verification rules', () => {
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
      for (const uid of [BORROWER_1_UID, THIRD_PARTY_UID]) {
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

  test('1. Borrower creates exchange without parent pin and atomically writes borrower-only handover secret', async () => {
    await seedDocs({ items: { item_1: makeItem() } });

    const borrowerDb = dbFor(BORROWER_1_UID);
    const ownerDb = dbFor(OWNER_UID);

    await assertSucceeds(createExchangeWithSecretBatch(borrowerDb, { exchangeId: 'ex_1', pin: '7420' }));

    const parentSnap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_1')));
    const secretSnap = await assertSucceeds(
      getDoc(doc(borrowerDb, 'exchanges', 'ex_1', 'secrets', 'handover')),
    );

    assert.equal(parentSnap.exists(), true);
    assert.equal('pin' in parentSnap.data(), false);
    assert.equal(secretSnap.exists(), true);
    assert.equal(secretSnap.data().borrowerUid, BORROWER_1_UID);
    assert.equal(secretSnap.data().pin, '7420');
  });

  test('2. Parent exchange create rejects plaintext pin, missing secret, or standalone secret creation', async () => {
    await seedDocs({ items: { item_1: makeItem() } });

    const borrowerDb = dbFor(BORROWER_1_UID);

    // Reject parent exchange missing secret subdocument
    await assertFails(setDoc(doc(borrowerDb, 'exchanges', 'ex_no_secret'), makeExchange()));

    // Reject parent exchange that still includes plaintext pin (even with secret subdoc)
    const batchWithParentPin = writeBatch(borrowerDb);
    batchWithParentPin.set(
      doc(borrowerDb, 'exchanges', 'ex_parent_pin'),
      makeExchange({ pin: '1234' }),
    );
    batchWithParentPin.set(doc(borrowerDb, 'exchanges', 'ex_parent_pin', 'secrets', 'handover'), {
      borrowerUid: BORROWER_1_UID,
      pin: '1234',
    });
    await assertFails(batchWithParentPin.commit());

    // Reject standalone secret creation without parent exchange creation
    await assertFails(
      setDoc(doc(borrowerDb, 'exchanges', 'ex_orphan_secret', 'secrets', 'handover'), {
        borrowerUid: BORROWER_1_UID,
        pin: '1234',
      }),
    );
  });

  test('3. Secret creation validates secretId, 4-digit format, field whitelist, and blocks retroactive secret attach on legacy docs', async () => {
    await seedDocs({
      items: { item_1: makeItem() },
      exchanges: {
        ex_legacy: makeExchange({
          pin: '5555',
          status: 'HANDOVER_PENDING',
          currentStepIndex: 3,
        }),
      },
    });

    const borrowerDb = dbFor(BORROWER_1_UID);

    // Wrong secret doc ID
    const badIdBatch = writeBatch(borrowerDb);
    badIdBatch.set(doc(borrowerDb, 'exchanges', 'ex_bad_id'), makeExchange());
    badIdBatch.set(doc(borrowerDb, 'exchanges', 'ex_bad_id', 'secrets', 'other'), {
      borrowerUid: BORROWER_1_UID,
      pin: '1234',
    });
    await assertFails(badIdBatch.commit());

    // Non-4-digit / non-numeric PINs
    for (const [suffix, badPin] of [
      ['short', '123'],
      ['long', '12345'],
      ['alpha', '12ab'],
      ['null', null],
    ]) {
      const badPinBatch = writeBatch(borrowerDb);
      badPinBatch.set(doc(borrowerDb, 'exchanges', `ex_bad_${suffix}`), makeExchange());
      badPinBatch.set(doc(borrowerDb, 'exchanges', `ex_bad_${suffix}`, 'secrets', 'handover'), {
        borrowerUid: BORROWER_1_UID,
        pin: badPin,
      });
      await assertFails(badPinBatch.commit());
    }

    // Extra field in secret doc
    const extraFieldBatch = writeBatch(borrowerDb);
    extraFieldBatch.set(doc(borrowerDb, 'exchanges', 'ex_extra'), makeExchange());
    extraFieldBatch.set(doc(borrowerDb, 'exchanges', 'ex_extra', 'secrets', 'handover'), {
      borrowerUid: BORROWER_1_UID,
      pin: '1234',
      extra: 'nope',
    });
    await assertFails(extraFieldBatch.commit());

    // Mismatched borrowerUid in secret doc
    const forgedUidBatch = writeBatch(borrowerDb);
    forgedUidBatch.set(doc(borrowerDb, 'exchanges', 'ex_forged_uid'), makeExchange());
    forgedUidBatch.set(doc(borrowerDb, 'exchanges', 'ex_forged_uid', 'secrets', 'handover'), {
      borrowerUid: THIRD_PARTY_UID,
      pin: '1234',
    });
    await assertFails(forgedUidBatch.commit());

    // Cannot retroactively attach a secret doc to an already-existing legacy exchange
    await assertFails(
      setDoc(doc(borrowerDb, 'exchanges', 'ex_legacy', 'secrets', 'handover'), {
        borrowerUid: BORROWER_1_UID,
        pin: '9999',
      }),
    );
  });

  test('4. Only the borrower can read secrets/handover; owner, third party, unauthenticated, and list queries are denied', async () => {
    await seedDocs({
      items: { item_1: makeItem() },
      exchanges: {
        ex_1: makeExchange({ status: 'HANDOVER_PENDING', currentStepIndex: 3 }),
        ex_legacy: makeExchange({ pin: '4321', status: 'HANDOVER_PENDING', currentStepIndex: 3 }),
      },
      secrets: {
        ex_1: { borrowerUid: BORROWER_1_UID, pin: '7420' },
      },
    });

    const borrowerDb = dbFor(BORROWER_1_UID);
    const ownerDb = dbFor(OWNER_UID);
    const strangerDb = dbFor(THIRD_PARTY_UID);
    const unauthDb = testEnv.unauthenticatedContext().firestore();

    // Borrower reads existing secret and cleanly checks absent legacy secret without PERMISSION_DENIED
    const borrowerSecret = await assertSucceeds(
      getDoc(doc(borrowerDb, 'exchanges', 'ex_1', 'secrets', 'handover')),
    );
    assert.equal(borrowerSecret.data().pin, '7420');

    const borrowerLegacyCheck = await assertSucceeds(
      getDoc(doc(borrowerDb, 'exchanges', 'ex_legacy', 'secrets', 'handover')),
    );
    assert.equal(borrowerLegacyCheck.exists(), false);

    // Owner, third-party, and unauthenticated readers are denied
    await assertFails(getDoc(doc(ownerDb, 'exchanges', 'ex_1', 'secrets', 'handover')));
    await assertFails(getDoc(doc(ownerDb, 'exchanges', 'ex_legacy', 'secrets', 'handover')));
    await assertFails(getDoc(doc(strangerDb, 'exchanges', 'ex_1', 'secrets', 'handover')));
    await assertFails(getDoc(doc(unauthDb, 'exchanges', 'ex_1', 'secrets', 'handover')));

    // Listing secrets subcollection is denied for everyone including the borrower
    await assertFails(getDocs(collection(borrowerDb, 'exchanges', 'ex_1', 'secrets')));
    await assertFails(getDocs(collection(ownerDb, 'exchanges', 'ex_1', 'secrets')));
  });

  test('5. Secret document cannot be updated or deleted after creation', async () => {
    await seedDocs({
      items: { item_1: makeItem() },
      exchanges: {
        ex_1: makeExchange({ status: 'HANDOVER_PENDING', currentStepIndex: 3 }),
      },
      secrets: {
        ex_1: { borrowerUid: BORROWER_1_UID, pin: '7420' },
      },
    });

    const borrowerDb = dbFor(BORROWER_1_UID);
    const ownerDb = dbFor(OWNER_UID);

    await assertFails(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_1', 'secrets', 'handover'), { pin: '0000' }),
    );
    await assertFails(deleteDoc(doc(borrowerDb, 'exchanges', 'ex_1', 'secrets', 'handover')));
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_1', 'secrets', 'handover'), { pin: '0000' }),
    );
    await assertFails(deleteDoc(doc(ownerDb, 'exchanges', 'ex_1', 'secrets', 'handover')));
  });

  test('6. Owner can confirm BORROWED via QR_SCAN or MANUAL_OTP with matching secret PIN while wrong PIN and non-owner are rejected', async () => {
    await seedDocs({
      items: {
        item_1: makeItem({ isAvailable: false, activeExchangeId: 'ex_qr' }),
        item_2: makeItem({ isAvailable: false, activeExchangeId: 'ex_otp' }),
      },
      exchanges: {
        ex_qr: makeExchange({
          itemId: 'item_1',
          status: 'HANDOVER_PENDING',
          currentStepIndex: 3,
        }),
        ex_otp: makeExchange({
          itemId: 'item_2',
          status: 'ACCEPTED',
          currentStepIndex: 3,
        }),
      },
      secrets: {
        ex_qr: { borrowerUid: BORROWER_1_UID, pin: '7420' },
        ex_otp: { borrowerUid: BORROWER_1_UID, pin: '0908' },
      },
    });

    const ownerDb = dbFor(OWNER_UID);
    const borrowerDb = dbFor(BORROWER_1_UID);
    const strangerDb = dbFor(THIRD_PARTY_UID);

    // Wrong PIN rejected
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_qr'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverDate: '06 Dec, 10:00 AM',
        handoverVerifiedPin: '9999',
        handoverVerificationMethod: 'QR_SCAN',
      }),
    );

    // Invalid verification method rejected even with correct PIN
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_qr'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverDate: '06 Dec, 10:00 AM',
        handoverVerifiedPin: '7420',
        handoverVerificationMethod: 'BYPASS',
      }),
    );

    // Missing handoverVerifiedPin rejected
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_qr'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
      }),
    );

    // Injecting parent 'pin' on update is rejected
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_qr'), {
        pin: '7420',
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverVerifiedPin: '7420',
        handoverVerificationMethod: 'QR_SCAN',
      }),
    );

    // Borrower and third party cannot self-confirm BORROWED even with the right PIN
    await assertFails(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_qr'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverVerifiedPin: '7420',
        handoverVerificationMethod: 'QR_SCAN',
      }),
    );
    await assertFails(
      updateDoc(doc(strangerDb, 'exchanges', 'ex_qr'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverVerifiedPin: '7420',
        handoverVerificationMethod: 'QR_SCAN',
      }),
    );

    // Owner confirms ex_qr via QR_SCAN with exact secret PIN
    await assertSucceeds(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_qr'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverDate: '06 Dec, 10:05 AM',
        handoverVerifiedPin: '7420',
        handoverVerificationMethod: 'QR_SCAN',
      }),
    );

    // Owner confirms ex_otp via MANUAL_OTP with leading-zero secret PIN
    await assertSucceeds(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_otp'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverDate: '06 Dec, 10:06 AM',
        handoverVerifiedPin: '0908',
        handoverVerificationMethod: 'MANUAL_OTP',
      }),
    );

    const qrSnap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_qr')));
    const otpSnap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_otp')));
    assert.equal(qrSnap.data().status, 'BORROWED');
    assert.equal(otpSnap.data().status, 'BORROWED');

    // Secret doc remains unreadable by owner even after handover completion
    await assertFails(getDoc(doc(ownerDb, 'exchanges', 'ex_qr', 'secrets', 'handover')));
  });

  test('7. Legacy exchanges with parent pin and no secrets subdocument preserve handover verification and pin immutability', async () => {
    await seedDocs({
      items: {
        item_legacy: makeItem({ isAvailable: false, activeExchangeId: 'ex_legacy' }),
      },
      exchanges: {
        ex_legacy: makeExchange({
          itemId: 'item_legacy',
          pin: '4321',
          status: 'HANDOVER_PENDING',
          currentStepIndex: 3,
        }),
      },
    });

    const ownerDb = dbFor(OWNER_UID);

    // Wrong PIN fails
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_legacy'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverVerifiedPin: '1111',
        handoverVerificationMethod: 'MANUAL_OTP',
      }),
    );

    // Cannot mutate legacy parent PIN
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_legacy'), {
        pin: '9999',
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverVerifiedPin: '9999',
        handoverVerificationMethod: 'MANUAL_OTP',
      }),
    );

    // Matching legacy parent PIN succeeds
    await assertSucceeds(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_legacy'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverDate: '06 Dec, 11:00 AM',
        handoverVerifiedPin: '4321',
        handoverVerificationMethod: 'MANUAL_OTP',
      }),
    );
  });

  test('8. Full CRIT-1 + CRIT-2 lifecycle works end-to-end without parent pin', async () => {
    await seedDocs({ items: { item_flow: makeItem() } });

    const ownerDb = dbFor(OWNER_UID);
    const borrowerDb = dbFor(BORROWER_1_UID);

    // 1. Borrower submits request + secret atomically
    await assertSucceeds(
      createExchangeWithSecretBatch(borrowerDb, {
        exchangeId: 'ex_flow',
        itemId: 'item_flow',
        pin: '8192',
      }),
    );

    // 2. Owner accepts & locks item atomically
    await assertSucceeds(
      runTransaction(ownerDb, async (tx) => {
        const exRef = doc(ownerDb, 'exchanges', 'ex_flow');
        const itemRef = doc(ownerDb, 'items', 'item_flow');
        await tx.get(exRef);
        await tx.get(itemRef);
        tx.update(exRef, { status: 'HANDOVER_PENDING', currentStepIndex: 3, updatedAt: serverTimestamp(), acceptedAt: serverTimestamp() });
        tx.update(itemRef, { isAvailable: false, activeExchangeId: 'ex_flow', updatedAt: 2000 });
      }),
    );

    // 3. Owner confirms handover using borrower's PIN
    await assertSucceeds(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_flow'), {
        status: 'BORROWED',
        currentStepIndex: 4,
        updatedAt: serverTimestamp(),
        handoverAt: serverTimestamp(),
        handoverDate: '06 Dec, 12:00 PM',
        handoverVerifiedPin: '8192',
        handoverVerificationMethod: 'QR_SCAN',
      }),
    );

    // 4. Borrower requests return
    await assertSucceeds(
      updateDoc(doc(borrowerDb, 'exchanges', 'ex_flow'), {
        status: 'RETURN_PENDING',
        currentStepIndex: 5,
        updatedAt: serverTimestamp(),
        returnInitiatedAt: serverTimestamp(),
      }),
    );

    // 5. Owner completes return & unlocks item atomically
    await assertSucceeds(
      runTransaction(ownerDb, async (tx) => {
        const exRef = doc(ownerDb, 'exchanges', 'ex_flow');
        const itemRef = doc(ownerDb, 'items', 'item_flow');
        await tx.get(exRef);
        await tx.get(itemRef);
        tx.update(exRef, { status: 'COMPLETED', currentStepIndex: 7, updatedAt: serverTimestamp(), completedAt: serverTimestamp() });
        tx.update(itemRef, { isAvailable: true, activeExchangeId: '', updatedAt: 5000 });
      }),
    );

    const finalEx = await assertSucceeds(getDoc(doc(borrowerDb, 'exchanges', 'ex_flow')));
    const finalItem = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_flow')));
    assert.equal(finalEx.data().status, 'COMPLETED');
    assert.equal('pin' in finalEx.data(), false);
    assert.equal(finalItem.data().isAvailable, true);
    assert.equal(finalItem.data().activeExchangeId, '');
  });
});
