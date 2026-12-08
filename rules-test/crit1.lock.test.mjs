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
  deleteDoc,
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
const BORROWER_3_UID = 'borrower_3';

let testEnv;

function makeItem(overrides = {}) {
  return {
    ownerUid: OWNER_UID,
    title: 'Scientific Calculator',
    priceLabel: 'INR 20/day',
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
    title: 'Scientific Calculator',
    category: 'TECH',
    priceLabel: 'INR 20/day',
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

function createExchangeWithSecretBatch(db, { exchangeId, pin = '1234', ...exchangeOverrides }) {
  const exchangeData = makeExchange(exchangeOverrides);
  const batch = writeBatch(db);
  batch.set(doc(db, 'exchanges', exchangeId), exchangeData);
  batch.set(doc(db, 'exchanges', exchangeId, 'secrets', 'handover'), {
    borrowerUid: exchangeData.borrowerUid,
    pin,
  });
  return batch.commit();
}

async function seedDocs({ items = {}, exchanges = {} }) {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    for (const [itemId, data] of Object.entries(items)) {
      await setDoc(doc(db, 'items', itemId), data);
    }
    for (const [exchangeId, data] of Object.entries(exchanges)) {
      await setDoc(doc(db, 'exchanges', exchangeId), data);
    }
  });
}

function dbFor(uid) {
  return testEnv.authenticatedContext(uid).firestore();
}

function acceptExchangeWithBatch(db, { exchangeId, itemId, activeExchangeId = exchangeId, isAvailable = false, ts = 2000 }) {
  const batch = writeBatch(db);
  batch.update(doc(db, 'exchanges', exchangeId), {
    status: 'HANDOVER_PENDING',
    currentStepIndex: 3,
    updatedAt: serverTimestamp(),
    acceptedAt: serverTimestamp(),
  });
  batch.update(doc(db, 'items', itemId), {
    isAvailable,
    activeExchangeId,
    updatedAt: ts,
  });
  return batch.commit();
}

function cancelExchangeWithBatch(db, { exchangeId, itemId, isAvailable = true, activeExchangeId = '', ts = 2000 }) {
  const batch = writeBatch(db);
  batch.update(doc(db, 'exchanges', exchangeId), {
    status: 'CANCELLED',
    currentStepIndex: 1,
    updatedAt: serverTimestamp(),
    cancelledAt: serverTimestamp(),
  });
  batch.update(doc(db, 'items', itemId), {
    isAvailable,
    activeExchangeId,
    updatedAt: ts,
  });
  return batch.commit();
}

function completeReturnWithBatch(db, { exchangeId, itemId, isAvailable = true, activeExchangeId = '', ts = 2000 }) {
  const batch = writeBatch(db);
  batch.update(doc(db, 'exchanges', exchangeId), {
    status: 'COMPLETED',
    currentStepIndex: 7,
    updatedAt: serverTimestamp(),
    completedAt: serverTimestamp(),
  });
  batch.update(doc(db, 'items', itemId), {
    isAvailable,
    activeExchangeId,
    updatedAt: ts,
  });
  return batch.commit();
}

describe('CRIT-1 Firestore item & exchange locking rules', () => {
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
      for (const uid of [BORROWER_1_UID, BORROWER_2_UID, BORROWER_3_UID]) {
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

  test('1. Multiple borrowers can create pending requests for one available unlocked item', async () => {
    await seedDocs({
      items: {
        item_1: makeItem(),
        item_legacy: {
          ownerUid: OWNER_UID,
          title: 'Legacy Drafting Kit',
          updatedAt: 1000,
        },
      },
    });

    const borrower1Db = dbFor(BORROWER_1_UID);
    const borrower2Db = dbFor(BORROWER_2_UID);
    const ownerDb = dbFor(OWNER_UID);

    await assertSucceeds(
      createExchangeWithSecretBatch(borrower1Db, {
        exchangeId: 'ex_1',
        borrowerUid: BORROWER_1_UID,
        itemId: 'item_1',
        pin: '1111',
      }),
    );
    await assertSucceeds(
      createExchangeWithSecretBatch(borrower2Db, {
        exchangeId: 'ex_2',
        borrowerUid: BORROWER_2_UID,
        itemId: 'item_1',
        pin: '2222',
      }),
    );

    await assertSucceeds(
      createExchangeWithSecretBatch(borrower1Db, {
        exchangeId: 'ex_legacy_1',
        borrowerUid: BORROWER_1_UID,
        itemId: 'item_legacy',
        title: 'Legacy Drafting Kit',
        priceLabel: 'FREE',
        isFree: true,
        pin: '3333',
      }),
    );
    await assertSucceeds(
      createExchangeWithSecretBatch(borrower2Db, {
        exchangeId: 'ex_legacy_2',
        borrowerUid: BORROWER_2_UID,
        itemId: 'item_legacy',
        title: 'Legacy Drafting Kit',
        priceLabel: 'FREE',
        isFree: true,
        pin: '4444',
      }),
    );

    const itemSnap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_1')));
    const ex1Snap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_1')));
    const ex2Snap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_2')));

    assert.equal(itemSnap.data().isAvailable, true);
    assert.equal(itemSnap.data().activeExchangeId, '');
    assert.equal(ex1Snap.data().status, 'AWAITING_RESPONSE');
    assert.equal(ex2Snap.data().status, 'AWAITING_RESPONSE');
  });

  test('2. Owner can accept one pending request and lock the item, cannot accept a second, and borrower cannot accept', async () => {
    await seedDocs({
      items: {
        item_1: makeItem(),
        item_tx: makeItem(),
      },
      exchanges: {
        ex_1: makeExchange({ borrowerUid: BORROWER_1_UID, itemId: 'item_1' }),
        ex_2: makeExchange({ borrowerUid: BORROWER_2_UID, itemId: 'item_1', pin: '5678' }),
        ex_tx_1: makeExchange({ borrowerUid: BORROWER_1_UID, itemId: 'item_tx' }),
        ex_tx_2: makeExchange({ borrowerUid: BORROWER_2_UID, itemId: 'item_tx', pin: '6789' }),
      },
    });

    const ownerDb = dbFor(OWNER_UID);
    const borrower1Db = dbFor(BORROWER_1_UID);

    // Borrower must not be allowed to accept an exchange (even with a matching item update)
    await assertFails(
      acceptExchangeWithBatch(borrower1Db, { exchangeId: 'ex_1', itemId: 'item_1' }),
    );
    await assertFails(
      updateDoc(doc(borrower1Db, 'exchanges', 'ex_1'), {
        status: 'HANDOVER_PENDING',
        currentStepIndex: 3,
        updatedAt: serverTimestamp(),
        acceptedAt: serverTimestamp(),
      }),
    );

    // Owner accepts the first pending request with atomic batch lock
    await assertSucceeds(
      acceptExchangeWithBatch(ownerDb, { exchangeId: 'ex_1', itemId: 'item_1' }),
    );

    // Owner cannot accept the second pending request for the now-locked item
    await assertFails(
      acceptExchangeWithBatch(ownerDb, { exchangeId: 'ex_2', itemId: 'item_1', ts: 2500 }),
    );

    // Verify runTransaction enforces the same one-lock-per-item rule
    await assertSucceeds(
      runTransaction(ownerDb, async (tx) => {
        const itemRef = doc(ownerDb, 'items', 'item_tx');
        const exRef = doc(ownerDb, 'exchanges', 'ex_tx_1');
        await tx.get(itemRef);
        await tx.get(exRef);
        tx.update(exRef, { status: 'HANDOVER_PENDING', currentStepIndex: 3, updatedAt: serverTimestamp(), acceptedAt: serverTimestamp() });
        tx.update(itemRef, { isAvailable: false, activeExchangeId: 'ex_tx_1', updatedAt: 2100 });
      }),
    );

    await assertFails(
      runTransaction(ownerDb, async (tx) => {
        const itemRef = doc(ownerDb, 'items', 'item_tx');
        const exRef = doc(ownerDb, 'exchanges', 'ex_tx_2');
        await tx.get(itemRef);
        await tx.get(exRef);
        tx.update(exRef, { status: 'HANDOVER_PENDING', currentStepIndex: 3, updatedAt: serverTimestamp(), acceptedAt: serverTimestamp() });
        tx.update(itemRef, { isAvailable: false, activeExchangeId: 'ex_tx_2', updatedAt: 2600 });
      }),
    );

    const itemSnap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_1')));
    const ex1Snap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_1')));
    const ex2Snap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_2')));
    const itemTxSnap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_tx')));
    const exTx1Snap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_tx_1')));
    const exTx2Snap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_tx_2')));

    assert.equal(itemSnap.data().isAvailable, false);
    assert.equal(itemSnap.data().activeExchangeId, 'ex_1');
    assert.equal(ex1Snap.data().status, 'HANDOVER_PENDING');
    assert.equal(ex2Snap.data().status, 'AWAITING_RESPONSE');
    assert.equal(itemTxSnap.data().isAvailable, false);
    assert.equal(itemTxSnap.data().activeExchangeId, 'ex_tx_1');
    assert.equal(exTx1Snap.data().status, 'HANDOVER_PENDING');
    assert.equal(exTx2Snap.data().status, 'AWAITING_RESPONSE');
  });

  test('3. A locked item cannot be requested by another borrower or accepted for another exchange', async () => {
    await seedDocs({
      items: {
        item_1: makeItem({ isAvailable: false, activeExchangeId: 'ex_1' }),
      },
      exchanges: {
        ex_1: makeExchange({
          borrowerUid: BORROWER_1_UID,
          itemId: 'item_1',
          status: 'BORROWED',
          currentStepIndex: 4,
        }),
        ex_2: makeExchange({
          borrowerUid: BORROWER_2_UID,
          itemId: 'item_1',
          pin: '5678',
          status: 'AWAITING_RESPONSE',
          currentStepIndex: 1,
        }),
      },
    });

    const ownerDb = dbFor(OWNER_UID);
    const borrower3Db = dbFor(BORROWER_3_UID);

    await assertFails(
      createExchangeWithSecretBatch(borrower3Db, {
        exchangeId: 'ex_3',
        borrowerUid: BORROWER_3_UID,
        itemId: 'item_1',
        pin: '9999',
      }),
    );

    await assertFails(
      acceptExchangeWithBatch(ownerDb, { exchangeId: 'ex_2', itemId: 'item_1' }),
    );

    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_2'), {
        status: 'HANDOVER_PENDING',
        currentStepIndex: 3,
        updatedAt: serverTimestamp(),
        acceptedAt: serverTimestamp(),
      }),
    );

    const itemSnap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_1')));
    const ex2Snap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_2')));
    assert.equal(itemSnap.data().isAvailable, false);
    assert.equal(itemSnap.data().activeExchangeId, 'ex_1');
    assert.equal(ex2Snap.data().status, 'AWAITING_RESPONSE');
  });

  test('4. Owner cannot edit fields, restore availability, clear lock, or delete a locked item', async () => {
    await seedDocs({
      items: {
        item_1: makeItem({ isAvailable: false, activeExchangeId: 'ex_1' }),
      },
      exchanges: {
        ex_1: makeExchange({
          borrowerUid: BORROWER_1_UID,
          itemId: 'item_1',
          status: 'BORROWED',
          currentStepIndex: 4,
        }),
      },
    });

    const ownerDb = dbFor(OWNER_UID);
    const itemRef = doc(ownerDb, 'items', 'item_1');

    await assertFails(updateDoc(itemRef, { title: 'Edited Title', updatedAt: 2000 }));
    await assertFails(updateDoc(itemRef, { isAvailable: true, updatedAt: 2000 }));
    await assertFails(updateDoc(itemRef, { activeExchangeId: '', updatedAt: 2000 }));
    await assertFails(
      updateDoc(itemRef, { isAvailable: true, activeExchangeId: '', updatedAt: 2000 }),
    );
    await assertFails(deleteDoc(itemRef));

    const itemSnap = await assertSucceeds(getDoc(itemRef));
    assert.equal(itemSnap.exists(), true);
    assert.equal(itemSnap.data().title, 'Scientific Calculator');
    assert.equal(itemSnap.data().isAvailable, false);
    assert.equal(itemSnap.data().activeExchangeId, 'ex_1');
  });

  test('5. Owner acceptance requires an atomic matching item lock', async () => {
    await seedDocs({
      items: {
        item_1: makeItem(),
        item_2: makeItem(),
      },
      exchanges: {
        ex_1: makeExchange({ borrowerUid: BORROWER_1_UID, itemId: 'item_1' }),
        ex_2: makeExchange({ borrowerUid: BORROWER_2_UID, itemId: 'item_2', pin: '5678' }),
      },
    });

    const ownerDb = dbFor(OWNER_UID);

    // Exchange update without locking the item fails
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_1'), {
        status: 'HANDOVER_PENDING',
        currentStepIndex: 3,
        updatedAt: serverTimestamp(),
        acceptedAt: serverTimestamp(),
      }),
    );

    // Item lock update without updating the exchange fails
    await assertFails(
      updateDoc(doc(ownerDb, 'items', 'item_1'), {
        isAvailable: false,
        activeExchangeId: 'ex_1',
        updatedAt: 2000,
      }),
    );

    // Mismatched lock ID in batch fails
    await assertFails(
      acceptExchangeWithBatch(ownerDb, {
        exchangeId: 'ex_1',
        itemId: 'item_1',
        activeExchangeId: 'ex_wrong',
      }),
    );

    // Batch keeping item available fails
    await assertFails(
      acceptExchangeWithBatch(ownerDb, {
        exchangeId: 'ex_1',
        itemId: 'item_1',
        isAvailable: true,
      }),
    );

    const unchangedItem1Snap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_1')));
    const unchangedEx1Snap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_1')));
    assert.equal(unchangedItem1Snap.data().isAvailable, true);
    assert.equal(unchangedItem1Snap.data().activeExchangeId, '');
    assert.equal(unchangedEx1Snap.data().status, 'AWAITING_RESPONSE');

    // Matching atomic batch succeeds
    await assertSucceeds(
      acceptExchangeWithBatch(ownerDb, { exchangeId: 'ex_1', itemId: 'item_1' }),
    );

    // Matching atomic transaction succeeds
    await assertSucceeds(
      runTransaction(ownerDb, async (tx) => {
        const itemRef = doc(ownerDb, 'items', 'item_2');
        const exRef = doc(ownerDb, 'exchanges', 'ex_2');
        await tx.get(itemRef);
        await tx.get(exRef);
        tx.update(exRef, { status: 'HANDOVER_PENDING', currentStepIndex: 3, updatedAt: serverTimestamp(), acceptedAt: serverTimestamp() });
        tx.update(itemRef, { isAvailable: false, activeExchangeId: 'ex_2', updatedAt: 2100 });
      }),
    );

    const item1Snap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_1')));
    const ex1Snap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_1')));
    const item2Snap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_2')));
    const ex2Snap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_2')));
    assert.equal(item1Snap.data().isAvailable, false);
    assert.equal(item1Snap.data().activeExchangeId, 'ex_1');
    assert.equal(ex1Snap.data().status, 'HANDOVER_PENDING');
    assert.equal(item2Snap.data().isAvailable, false);
    assert.equal(item2Snap.data().activeExchangeId, 'ex_2');
    assert.equal(ex2Snap.data().status, 'HANDOVER_PENDING');
  });

  test('6. Cancelling AWAITING_RESPONSE succeeds standalone and cannot modify item lock', async () => {
    await seedDocs({
      items: {
        item_unlocked: makeItem(),
        item_locked: makeItem({ isAvailable: false, activeExchangeId: 'ex_active' }),
      },
      exchanges: {
        ex_unlocked_pending: makeExchange({
          borrowerUid: BORROWER_1_UID,
          itemId: 'item_unlocked',
        }),
        ex_active: makeExchange({
          borrowerUid: BORROWER_2_UID,
          itemId: 'item_locked',
          status: 'BORROWED',
          currentStepIndex: 4,
        }),
        ex_locked_pending_1: makeExchange({
          borrowerUid: BORROWER_1_UID,
          itemId: 'item_locked',
          pin: '5678',
        }),
        ex_locked_pending_2: makeExchange({
          borrowerUid: BORROWER_3_UID,
          itemId: 'item_locked',
          pin: '9012',
        }),
      },
    });

    const ownerDb = dbFor(OWNER_UID);
    const borrower1Db = dbFor(BORROWER_1_UID);
    const borrower3Db = dbFor(BORROWER_3_UID);

    await assertSucceeds(
      updateDoc(doc(borrower1Db, 'exchanges', 'ex_unlocked_pending'), {
        status: 'CANCELLED',
        currentStepIndex: 1,
        updatedAt: serverTimestamp(),
        cancelledAt: serverTimestamp(),
      }),
    );

    await assertSucceeds(
      updateDoc(doc(borrower1Db, 'exchanges', 'ex_locked_pending_1'), {
        status: 'CANCELLED',
        currentStepIndex: 1,
        updatedAt: serverTimestamp(),
        cancelledAt: serverTimestamp(),
      }),
    );

    // Borrower cancelling an AWAITING_RESPONSE request must not unlock the item
    await assertFails(
      cancelExchangeWithBatch(borrower3Db, {
        exchangeId: 'ex_locked_pending_2',
        itemId: 'item_locked',
      }),
    );

    const itemUnlockedSnap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_unlocked')));
    const itemLockedSnap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_locked')));
    const pending1Snap = await assertSucceeds(
      getDoc(doc(borrower1Db, 'exchanges', 'ex_locked_pending_1')),
    );
    const pending2Snap = await assertSucceeds(
      getDoc(doc(borrower3Db, 'exchanges', 'ex_locked_pending_2')),
    );

    assert.equal(itemUnlockedSnap.data().isAvailable, true);
    assert.equal(itemUnlockedSnap.data().activeExchangeId, '');
    assert.equal(itemLockedSnap.data().isAvailable, false);
    assert.equal(itemLockedSnap.data().activeExchangeId, 'ex_active');
    assert.equal(pending1Snap.data().status, 'CANCELLED');
    assert.equal(pending2Snap.data().status, 'AWAITING_RESPONSE');
  });

  test('7. Cancelling an accepted or handover-pending exchange requires atomic item unlocking', async () => {
    await seedDocs({
      items: {
        item_1: makeItem({ isAvailable: false, activeExchangeId: 'ex_1' }),
        item_tx: makeItem({ isAvailable: false, activeExchangeId: 'ex_tx' }),
      },
      exchanges: {
        ex_1: makeExchange({
          borrowerUid: BORROWER_1_UID,
          itemId: 'item_1',
          status: 'HANDOVER_PENDING',
          currentStepIndex: 3,
        }),
        ex_tx: makeExchange({
          borrowerUid: BORROWER_1_UID,
          itemId: 'item_tx',
          status: 'ACCEPTED',
          currentStepIndex: 3,
          pin: '5678',
        }),
      },
    });

    const ownerDb = dbFor(OWNER_UID);
    const borrower1Db = dbFor(BORROWER_1_UID);

    // Standalone exchange cancel without unlocking item fails
    await assertFails(
      updateDoc(doc(borrower1Db, 'exchanges', 'ex_1'), {
        status: 'CANCELLED',
        currentStepIndex: 1,
        updatedAt: serverTimestamp(),
        cancelledAt: serverTimestamp(),
      }),
    );

    // Borrower unlocking item without cancelling exchange fails
    await assertFails(
      updateDoc(doc(borrower1Db, 'items', 'item_1'), {
        isAvailable: true,
        activeExchangeId: '',
        updatedAt: 2000,
      }),
    );

    // Batch clearing activeExchangeId without restoring isAvailable fails
    await assertFails(
      cancelExchangeWithBatch(borrower1Db, {
        exchangeId: 'ex_1',
        itemId: 'item_1',
        isAvailable: false,
      }),
    );

    // Matching atomic batch cancel + unlock succeeds
    await assertSucceeds(
      cancelExchangeWithBatch(borrower1Db, { exchangeId: 'ex_1', itemId: 'item_1' }),
    );

    // Matching atomic transaction cancel + unlock succeeds
    await assertSucceeds(
      runTransaction(borrower1Db, async (tx) => {
        const itemRef = doc(borrower1Db, 'items', 'item_tx');
        const exRef = doc(borrower1Db, 'exchanges', 'ex_tx');
        await tx.get(itemRef);
        await tx.get(exRef);
        tx.update(exRef, { status: 'CANCELLED', currentStepIndex: 1, updatedAt: serverTimestamp(), cancelledAt: serverTimestamp() });
        tx.update(itemRef, { isAvailable: true, activeExchangeId: '', updatedAt: 2100 });
      }),
    );

    const item1Snap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_1')));
    const ex1Snap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_1')));
    const itemTxSnap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_tx')));
    const exTxSnap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_tx')));

    assert.equal(item1Snap.data().isAvailable, true);
    assert.equal(item1Snap.data().activeExchangeId, '');
    assert.equal(ex1Snap.data().status, 'CANCELLED');
    assert.equal(itemTxSnap.data().isAvailable, true);
    assert.equal(itemTxSnap.data().activeExchangeId, '');
    assert.equal(exTxSnap.data().status, 'CANCELLED');
  });

  test('8. Completing return requires atomic matching item unlocking', async () => {
    await seedDocs({
      items: {
        item_1: makeItem({ isAvailable: false, activeExchangeId: 'ex_1' }),
        item_tx: makeItem({ isAvailable: false, activeExchangeId: 'ex_tx' }),
      },
      exchanges: {
        ex_1: makeExchange({
          borrowerUid: BORROWER_1_UID,
          itemId: 'item_1',
          status: 'RETURN_PENDING',
          currentStepIndex: 5,
        }),
        ex_tx: makeExchange({
          borrowerUid: BORROWER_2_UID,
          itemId: 'item_tx',
          status: 'RETURN_PENDING',
          currentStepIndex: 5,
          pin: '5678',
        }),
      },
    });

    const ownerDb = dbFor(OWNER_UID);

    // Standalone return completion without unlocking item fails
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_1'), {
        status: 'COMPLETED',
        currentStepIndex: 7,
        updatedAt: serverTimestamp(),
        completedAt: serverTimestamp(),
      }),
    );

    // Standalone item unlock without completing exchange fails
    await assertFails(
      updateDoc(doc(ownerDb, 'items', 'item_1'), {
        isAvailable: true,
        activeExchangeId: '',
        updatedAt: 2000,
      }),
    );

    // Batch clearing activeExchangeId without setting isAvailable=true fails
    await assertFails(
      completeReturnWithBatch(ownerDb, {
        exchangeId: 'ex_1',
        itemId: 'item_1',
        isAvailable: false,
      }),
    );

    // Matching atomic batch completion + unlock succeeds
    await assertSucceeds(
      completeReturnWithBatch(ownerDb, { exchangeId: 'ex_1', itemId: 'item_1' }),
    );

    // Matching atomic transaction completion + unlock succeeds
    await assertSucceeds(
      runTransaction(ownerDb, async (tx) => {
        const itemRef = doc(ownerDb, 'items', 'item_tx');
        const exRef = doc(ownerDb, 'exchanges', 'ex_tx');
        await tx.get(itemRef);
        await tx.get(exRef);
        tx.update(exRef, { status: 'COMPLETED', currentStepIndex: 7, updatedAt: serverTimestamp(), completedAt: serverTimestamp() });
        tx.update(itemRef, { isAvailable: true, activeExchangeId: '', updatedAt: 2100 });
      }),
    );

    const item1Snap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_1')));
    const ex1Snap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_1')));
    const itemTxSnap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_tx')));
    const exTxSnap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_tx')));

    assert.equal(item1Snap.data().isAvailable, true);
    assert.equal(item1Snap.data().activeExchangeId, '');
    assert.equal(ex1Snap.data().status, 'COMPLETED');
    assert.equal(ex1Snap.data().currentStepIndex, 7);
    assert.equal(itemTxSnap.data().isAvailable, true);
    assert.equal(itemTxSnap.data().activeExchangeId, '');
    assert.equal(exTxSnap.data().status, 'COMPLETED');
    assert.equal(exTxSnap.data().currentStepIndex, 7);
  });

  test('9. One exchange cannot unlock or modify another exchange item lock', async () => {
    await seedDocs({
      items: {
        item_1: makeItem({ isAvailable: false, activeExchangeId: 'ex_active' }),
      },
      exchanges: {
        ex_active: makeExchange({
          borrowerUid: BORROWER_1_UID,
          itemId: 'item_1',
          status: 'BORROWED',
          currentStepIndex: 4,
        }),
        ex_other_return: makeExchange({
          borrowerUid: BORROWER_2_UID,
          itemId: 'item_1',
          pin: '5678',
          status: 'RETURN_PENDING',
          currentStepIndex: 5,
        }),
        ex_other_cancel: makeExchange({
          borrowerUid: BORROWER_2_UID,
          itemId: 'item_1',
          pin: '9012',
          status: 'HANDOVER_PENDING',
          currentStepIndex: 3,
        }),
      },
    });

    const ownerDb = dbFor(OWNER_UID);
    const borrower2Db = dbFor(BORROWER_2_UID);

    await assertFails(
      completeReturnWithBatch(ownerDb, {
        exchangeId: 'ex_other_return',
        itemId: 'item_1',
      }),
    );

    // Standalone completion of another exchange also fails while item_1 is locked by ex_active
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_other_return'), {
        status: 'COMPLETED',
        currentStepIndex: 7,
        updatedAt: serverTimestamp(),
        completedAt: serverTimestamp(),
      }),
    );

    await assertFails(
      cancelExchangeWithBatch(borrower2Db, {
        exchangeId: 'ex_other_cancel',
        itemId: 'item_1',
      }),
    );

    const itemSnap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_1')));
    const activeSnap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_active')));
    const otherReturnSnap = await assertSucceeds(
      getDoc(doc(ownerDb, 'exchanges', 'ex_other_return')),
    );
    const otherCancelSnap = await assertSucceeds(
      getDoc(doc(ownerDb, 'exchanges', 'ex_other_cancel')),
    );
    assert.equal(itemSnap.data().isAvailable, false);
    assert.equal(itemSnap.data().activeExchangeId, 'ex_active');
    assert.equal(activeSnap.data().status, 'BORROWED');
    assert.equal(otherReturnSnap.data().status, 'RETURN_PENDING');
    assert.equal(otherCancelSnap.data().status, 'HANDOVER_PENDING');
  });

  test('10. Owner can edit, pause/resume, and delete the item after return completion unlocks it', async () => {
    await seedDocs({
      items: {
        item_1: makeItem({ isAvailable: false, activeExchangeId: 'ex_1' }),
      },
      exchanges: {
        ex_1: makeExchange({
          borrowerUid: BORROWER_1_UID,
          itemId: 'item_1',
          status: 'RETURN_PENDING',
          currentStepIndex: 5,
        }),
      },
    });

    const ownerDb = dbFor(OWNER_UID);
    const itemRef = doc(ownerDb, 'items', 'item_1');

    await assertSucceeds(
      completeReturnWithBatch(ownerDb, { exchangeId: 'ex_1', itemId: 'item_1' }),
    );

    await assertSucceeds(
      updateDoc(itemRef, {
        title: 'Updated Scientific Calculator',
        isAvailable: false,
        updatedAt: 3000,
      }),
    );

    await assertSucceeds(
      updateDoc(itemRef, {
        isAvailable: true,
        updatedAt: 4000,
      }),
    );

    await assertSucceeds(deleteDoc(itemRef));

    const deletedItemSnap = await assertSucceeds(getDoc(itemRef));
    const ex1Snap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_1')));
    assert.equal(deletedItemSnap.exists(), false);
    assert.equal(ex1Snap.data().status, 'COMPLETED');
  });

  test('Orphan case: return completion and active cancellation succeed when item is missing without recreating it', async () => {
    await seedDocs({
      exchanges: {
        ex_orphan_return: makeExchange({
          borrowerUid: BORROWER_1_UID,
          itemId: 'missing_item_return',
          status: 'RETURN_PENDING',
          currentStepIndex: 5,
        }),
        ex_orphan_cancel: makeExchange({
          borrowerUid: BORROWER_2_UID,
          itemId: 'missing_item_cancel',
          pin: '5678',
          status: 'HANDOVER_PENDING',
          currentStepIndex: 3,
        }),
      },
    });

    const ownerDb = dbFor(OWNER_UID);
    const borrower2Db = dbFor(BORROWER_2_UID);

    // Borrower must not recreate a missing item during orphaned-item cancellation
    await assertFails(
      setDoc(
        doc(borrower2Db, 'items', 'missing_item_cancel'),
        makeItem({ ownerUid: OWNER_UID, isAvailable: true, activeExchangeId: '' }),
      ),
    );
    const forgedOrphanBatch = writeBatch(borrower2Db);
    forgedOrphanBatch.update(doc(borrower2Db, 'exchanges', 'ex_orphan_cancel'), {
      status: 'CANCELLED',
      currentStepIndex: 1,
      updatedAt: serverTimestamp(),
      cancelledAt: serverTimestamp(),
    });
    forgedOrphanBatch.set(
      doc(borrower2Db, 'items', 'missing_item_cancel'),
      makeItem({ ownerUid: OWNER_UID, isAvailable: true, activeExchangeId: '' }),
    );
    await assertFails(forgedOrphanBatch.commit());

    await assertSucceeds(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_orphan_return'), {
        status: 'COMPLETED',
        currentStepIndex: 7,
        updatedAt: serverTimestamp(),
        completedAt: serverTimestamp(),
      }),
    );

    await assertSucceeds(
      updateDoc(doc(borrower2Db, 'exchanges', 'ex_orphan_cancel'), {
        status: 'CANCELLED',
        currentStepIndex: 1,
        updatedAt: serverTimestamp(),
        cancelledAt: serverTimestamp(),
      }),
    );

    const missingReturnItemSnap = await assertSucceeds(
      getDoc(doc(ownerDb, 'items', 'missing_item_return')),
    );
    const missingCancelItemSnap = await assertSucceeds(
      getDoc(doc(ownerDb, 'items', 'missing_item_cancel')),
    );
    const orphanReturnSnap = await assertSucceeds(
      getDoc(doc(ownerDb, 'exchanges', 'ex_orphan_return')),
    );
    const orphanCancelSnap = await assertSucceeds(
      getDoc(doc(borrower2Db, 'exchanges', 'ex_orphan_cancel')),
    );

    assert.equal(missingReturnItemSnap.exists(), false);
    assert.equal(missingCancelItemSnap.exists(), false);
    assert.equal(orphanReturnSnap.data().status, 'COMPLETED');
    assert.equal(orphanCancelSnap.data().status, 'CANCELLED');
  });

  test('11. Item creation rejects non-empty or null activeExchangeId', async () => {
    const ownerDb = dbFor(OWNER_UID);

    await assertFails(
      setDoc(
        doc(ownerDb, 'items', 'item_non_empty_lock'),
        makeItem({ activeExchangeId: 'ex_forged' }),
      ),
    );
    await assertFails(
      setDoc(
        doc(ownerDb, 'items', 'item_null_lock'),
        makeItem({ activeExchangeId: null }),
      ),
    );

    await assertSucceeds(
      setDoc(doc(ownerDb, 'items', 'item_empty_lock'), makeItem({ activeExchangeId: '' })),
    );
    const { activeExchangeId: _omitted, ...legacyCreateItem } = makeItem();
    await assertSucceeds(setDoc(doc(ownerDb, 'items', 'item_omitted_lock'), legacyCreateItem));

    const badLockSnap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_non_empty_lock')));
    const nullLockSnap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_null_lock')));
    const emptyLockSnap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_empty_lock')));
    const omittedLockSnap = await assertSucceeds(
      getDoc(doc(ownerDb, 'items', 'item_omitted_lock')),
    );

    assert.equal(badLockSnap.exists(), false);
    assert.equal(nullLockSnap.exists(), false);
    assert.equal(emptyLockSnap.data().activeExchangeId, '');
    assert.equal(omittedLockSnap.exists(), true);
  });

  test('12. Paused unlocked item rejects borrow request creation and exchange acceptance', async () => {
    await seedDocs({
      items: {
        item_paused: makeItem({ isAvailable: false, activeExchangeId: '' }),
      },
      exchanges: {
        ex_pending: makeExchange({
          borrowerUid: BORROWER_1_UID,
          itemId: 'item_paused',
          status: 'AWAITING_RESPONSE',
          currentStepIndex: 1,
        }),
      },
    });

    const ownerDb = dbFor(OWNER_UID);
    const borrower2Db = dbFor(BORROWER_2_UID);

    await assertFails(
      createExchangeWithSecretBatch(borrower2Db, {
        exchangeId: 'ex_paused_req',
        borrowerUid: BORROWER_2_UID,
        itemId: 'item_paused',
        pin: '5678',
      }),
    );

    await assertFails(
      acceptExchangeWithBatch(ownerDb, { exchangeId: 'ex_pending', itemId: 'item_paused' }),
    );
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_pending'), {
        status: 'HANDOVER_PENDING',
        currentStepIndex: 3,
        updatedAt: serverTimestamp(),
        acceptedAt: serverTimestamp(),
      }),
    );

    const itemSnap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_paused')));
    const pendingSnap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_pending')));
    assert.equal(itemSnap.data().isAvailable, false);
    assert.equal(itemSnap.data().activeExchangeId, '');
    assert.equal(pendingSnap.data().status, 'AWAITING_RESPONSE');
  });

  test('13. Unauthorized actors cannot modify items, swap transition roles, or self-borrow', async () => {
    await seedDocs({
      items: {
        item_unlocked: makeItem(),
        item_hp: makeItem({ isAvailable: false, activeExchangeId: 'ex_hp' }),
        item_rp: makeItem({ isAvailable: false, activeExchangeId: 'ex_rp' }),
      },
      exchanges: {
        ex_hp: makeExchange({
          borrowerUid: BORROWER_1_UID,
          itemId: 'item_hp',
          status: 'HANDOVER_PENDING',
          currentStepIndex: 3,
        }),
        ex_rp: makeExchange({
          borrowerUid: BORROWER_2_UID,
          itemId: 'item_rp',
          pin: '5678',
          status: 'RETURN_PENDING',
          currentStepIndex: 5,
        }),
      },
    });

    const ownerDb = dbFor(OWNER_UID);
    const borrower2Db = dbFor(BORROWER_2_UID);
    const nonParticipantDb = dbFor(BORROWER_3_UID);

    // Non-participant cannot edit or delete another owner's unlocked or locked item
    await assertFails(
      updateDoc(doc(nonParticipantDb, 'items', 'item_unlocked'), {
        title: 'Hijacked',
        updatedAt: 2000,
      }),
    );
    await assertFails(deleteDoc(doc(nonParticipantDb, 'items', 'item_unlocked')));
    await assertFails(
      updateDoc(doc(nonParticipantDb, 'items', 'item_hp'), {
        isAvailable: true,
        activeExchangeId: '',
        updatedAt: 2000,
      }),
    );
    await assertFails(deleteDoc(doc(nonParticipantDb, 'items', 'item_hp')));

    // Owner cannot cancel borrower's HANDOVER_PENDING exchange (standalone or batch unlock)
    await assertFails(
      updateDoc(doc(ownerDb, 'exchanges', 'ex_hp'), {
        status: 'CANCELLED',
        currentStepIndex: 1,
        updatedAt: serverTimestamp(),
        cancelledAt: serverTimestamp(),
      }),
    );
    await assertFails(cancelExchangeWithBatch(ownerDb, { exchangeId: 'ex_hp', itemId: 'item_hp' }));

    // Borrower cannot complete RETURN_PENDING exchange (standalone or batch unlock)
    await assertFails(
      updateDoc(doc(borrower2Db, 'exchanges', 'ex_rp'), {
        status: 'COMPLETED',
        currentStepIndex: 7,
        updatedAt: serverTimestamp(),
        completedAt: serverTimestamp(),
      }),
    );
    await assertFails(
      completeReturnWithBatch(borrower2Db, { exchangeId: 'ex_rp', itemId: 'item_rp' }),
    );

    // Self-borrowing (ownerUid == borrowerUid) is rejected
    await assertFails(
      createExchangeWithSecretBatch(ownerDb, {
        exchangeId: 'ex_self',
        borrowerUid: OWNER_UID,
        ownerUid: OWNER_UID,
        itemId: 'item_unlocked',
      }),
    );

    const unlockedSnap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_unlocked')));
    const hpItemSnap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_hp')));
    const hpExSnap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_hp')));
    const rpItemSnap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_rp')));
    const rpExSnap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_rp')));

    assert.equal(unlockedSnap.exists(), true);
    assert.equal(unlockedSnap.data().title, 'Scientific Calculator');
    assert.equal(hpItemSnap.data().activeExchangeId, 'ex_hp');
    assert.equal(hpExSnap.data().status, 'HANDOVER_PENDING');
    assert.equal(rpItemSnap.data().activeExchangeId, 'ex_rp');
    assert.equal(rpExSnap.data().status, 'RETURN_PENDING');
  });

  test('14. Owner cannot edit fields or delete item during HANDOVER_PENDING or RETURN_PENDING', async () => {
    await seedDocs({
      items: {
        item_hp: makeItem({ isAvailable: false, activeExchangeId: 'ex_hp' }),
        item_rp: makeItem({ isAvailable: false, activeExchangeId: 'ex_rp' }),
      },
      exchanges: {
        ex_hp: makeExchange({
          borrowerUid: BORROWER_1_UID,
          itemId: 'item_hp',
          status: 'HANDOVER_PENDING',
          currentStepIndex: 3,
        }),
        ex_rp: makeExchange({
          borrowerUid: BORROWER_2_UID,
          itemId: 'item_rp',
          pin: '5678',
          status: 'RETURN_PENDING',
          currentStepIndex: 5,
        }),
      },
    });

    const ownerDb = dbFor(OWNER_UID);
    const hpRef = doc(ownerDb, 'items', 'item_hp');
    const rpRef = doc(ownerDb, 'items', 'item_rp');

    await assertFails(updateDoc(hpRef, { title: 'Edited During Handover', updatedAt: 2000 }));
    await assertFails(updateDoc(hpRef, { isAvailable: true, updatedAt: 2000 }));
    await assertFails(updateDoc(hpRef, { activeExchangeId: '', updatedAt: 2000 }));
    await assertFails(deleteDoc(hpRef));

    await assertFails(updateDoc(rpRef, { title: 'Edited During Return', updatedAt: 2000 }));
    await assertFails(updateDoc(rpRef, { isAvailable: true, updatedAt: 2000 }));
    await assertFails(updateDoc(rpRef, { activeExchangeId: '', updatedAt: 2000 }));
    await assertFails(deleteDoc(rpRef));

    const hpSnap = await assertSucceeds(getDoc(hpRef));
    const rpSnap = await assertSucceeds(getDoc(rpRef));
    assert.equal(hpSnap.exists(), true);
    assert.equal(hpSnap.data().title, 'Scientific Calculator');
    assert.equal(hpSnap.data().activeExchangeId, 'ex_hp');
    assert.equal(rpSnap.exists(), true);
    assert.equal(rpSnap.data().title, 'Scientific Calculator');
    assert.equal(rpSnap.data().activeExchangeId, 'ex_rp');
  });

  test('15. Transactions reject missing or mismatched atomic item lock and unlock operations', async () => {
    await seedDocs({
      items: {
        item_accept: makeItem(),
        item_cancel: makeItem({ isAvailable: false, activeExchangeId: 'ex_cancel' }),
        item_return: makeItem({ isAvailable: false, activeExchangeId: 'ex_return' }),
      },
      exchanges: {
        ex_accept: makeExchange({
          borrowerUid: BORROWER_1_UID,
          itemId: 'item_accept',
          status: 'AWAITING_RESPONSE',
          currentStepIndex: 1,
        }),
        ex_cancel: makeExchange({
          borrowerUid: BORROWER_1_UID,
          itemId: 'item_cancel',
          pin: '5678',
          status: 'HANDOVER_PENDING',
          currentStepIndex: 3,
        }),
        ex_return: makeExchange({
          borrowerUid: BORROWER_2_UID,
          itemId: 'item_return',
          pin: '9012',
          status: 'RETURN_PENDING',
          currentStepIndex: 5,
        }),
      },
    });

    const ownerDb = dbFor(OWNER_UID);
    const borrower1Db = dbFor(BORROWER_1_UID);

    // Accept transaction missing item lock
    await assertFails(
      runTransaction(ownerDb, async (tx) => {
        const exRef = doc(ownerDb, 'exchanges', 'ex_accept');
        await tx.get(exRef);
        tx.update(exRef, { status: 'HANDOVER_PENDING', currentStepIndex: 3, updatedAt: serverTimestamp(), acceptedAt: serverTimestamp() });
      }),
    );

    // Accept transaction with mismatched activeExchangeId
    await assertFails(
      runTransaction(ownerDb, async (tx) => {
        const itemRef = doc(ownerDb, 'items', 'item_accept');
        const exRef = doc(ownerDb, 'exchanges', 'ex_accept');
        await tx.get(itemRef);
        await tx.get(exRef);
        tx.update(exRef, { status: 'HANDOVER_PENDING', currentStepIndex: 3, updatedAt: serverTimestamp(), acceptedAt: serverTimestamp() });
        tx.update(itemRef, { isAvailable: false, activeExchangeId: 'ex_wrong', updatedAt: 2000 });
      }),
    );

    // Cancel transaction missing item unlock
    await assertFails(
      runTransaction(borrower1Db, async (tx) => {
        const exRef = doc(borrower1Db, 'exchanges', 'ex_cancel');
        await tx.get(exRef);
        tx.update(exRef, { status: 'CANCELLED', currentStepIndex: 1, updatedAt: serverTimestamp(), cancelledAt: serverTimestamp() });
      }),
    );

    // Cancel transaction clearing activeExchangeId while leaving isAvailable=false
    await assertFails(
      runTransaction(borrower1Db, async (tx) => {
        const itemRef = doc(borrower1Db, 'items', 'item_cancel');
        const exRef = doc(borrower1Db, 'exchanges', 'ex_cancel');
        await tx.get(itemRef);
        await tx.get(exRef);
        tx.update(exRef, { status: 'CANCELLED', currentStepIndex: 1, updatedAt: serverTimestamp(), cancelledAt: serverTimestamp() });
        tx.update(itemRef, { isAvailable: false, activeExchangeId: '', updatedAt: 2000 });
      }),
    );

    // Return completion transaction missing item unlock
    await assertFails(
      runTransaction(ownerDb, async (tx) => {
        const exRef = doc(ownerDb, 'exchanges', 'ex_return');
        await tx.get(exRef);
        tx.update(exRef, { status: 'COMPLETED', currentStepIndex: 7, updatedAt: serverTimestamp(), completedAt: serverTimestamp() });
      }),
    );

    // Return completion transaction clearing activeExchangeId while leaving isAvailable=false
    await assertFails(
      runTransaction(ownerDb, async (tx) => {
        const itemRef = doc(ownerDb, 'items', 'item_return');
        const exRef = doc(ownerDb, 'exchanges', 'ex_return');
        await tx.get(itemRef);
        await tx.get(exRef);
        tx.update(exRef, { status: 'COMPLETED', currentStepIndex: 7, updatedAt: serverTimestamp(), completedAt: serverTimestamp() });
        tx.update(itemRef, { isAvailable: false, activeExchangeId: '', updatedAt: 2000 });
      }),
    );

    const acceptItemSnap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_accept')));
    const acceptExSnap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_accept')));
    const cancelItemSnap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_cancel')));
    const cancelExSnap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_cancel')));
    const returnItemSnap = await assertSucceeds(getDoc(doc(ownerDb, 'items', 'item_return')));
    const returnExSnap = await assertSucceeds(getDoc(doc(ownerDb, 'exchanges', 'ex_return')));

    assert.equal(acceptItemSnap.data().isAvailable, true);
    assert.equal(acceptItemSnap.data().activeExchangeId, '');
    assert.equal(acceptExSnap.data().status, 'AWAITING_RESPONSE');
    assert.equal(cancelItemSnap.data().isAvailable, false);
    assert.equal(cancelItemSnap.data().activeExchangeId, 'ex_cancel');
    assert.equal(cancelExSnap.data().status, 'HANDOVER_PENDING');
    assert.equal(returnItemSnap.data().isAvailable, false);
    assert.equal(returnItemSnap.data().activeExchangeId, 'ex_return');
    assert.equal(returnExSnap.data().status, 'RETURN_PENDING');
  });
});
