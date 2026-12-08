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
  deleteDoc,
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
const BORROWER_VALID_UID = 'borrower_valid';
const BORROWER_NO_DOC_UID = 'borrower_no_doc';
const BORROWER_NO_CONSENT_UID = 'borrower_no_consent';
const BORROWER_PARTIAL_UID = 'borrower_partial';
const BORROWER_BAD_VERSION_UID = 'borrower_bad_version';
const BORROWER_FALSE_UID = 'borrower_false';

const DAY_MS = 86_400_000;

let testEnv;

function makeRegistrationUserDoc(uid, overrides = {}) {
  return {
    uid,
    name: 'Diya Shah',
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
    ...overrides,
  };
}

function makeItem(overrides = {}) {
  return {
    ownerUid: OWNER_UID,
    title: 'Scientific Calculator',
    category: 'TECH',
    priceLabel: 'INR 25/day',
    isFree: false,
    securityDeposit: 'INR 300 (Refundable)',
    pickupSpot: 'Main Library',
    maxDuration: 'Up to 3 days',
    isAvailable: true,
    activeExchangeId: '',
    updatedAt: 1000,
    ...overrides,
  };
}

function makeExchange(borrowerUid = BORROWER_VALID_UID, overrides = {}) {
  return {
    ownerUid: OWNER_UID,
    borrowerUid,
    itemId: 'item_1',
    title: 'Scientific Calculator',
    category: 'TECH',
    priceLabel: 'INR 25/day',
    isFree: false,
    securityDeposit: 'INR 300 (Refundable)',
    pickupSpot: 'Main Library',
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
  {
    exchangeId = 'ex_1',
    borrowerUid = BORROWER_VALID_UID,
    pin = '4829',
    ...exchangeOverrides
  } = {},
) {
  const data = makeExchange(borrowerUid, exchangeOverrides);
  const batch = writeBatch(db);
  batch.set(doc(db, 'exchanges', exchangeId), data);
  batch.set(doc(db, 'exchanges', exchangeId, 'secrets', 'handover'), {
    borrowerUid,
    pin,
  });
  return batch.commit();
}

function dbFor(uid) {
  return testEnv.authenticatedContext(uid).firestore();
}

async function seedDocs({ users = {}, items = {} }) {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    for (const [uid, data] of Object.entries(users)) {
      await setDoc(doc(db, 'users', uid), data);
    }
    for (const [itemId, data] of Object.entries(items)) {
      await setDoc(doc(db, 'items', itemId), data);
    }
  });
}

describe('BorrowBuddy Accountability Phase 3 Step 1: Consent Rules & Exchange Creation Guard', () => {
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

  describe('Registration consent & profile update protection', () => {
    test('1. Valid registration with both policy acceptances succeeds', async () => {
      const db = dbFor(BORROWER_VALID_UID);
      await assertSucceeds(
        setDoc(doc(db, 'users', BORROWER_VALID_UID), makeRegistrationUserDoc(BORROWER_VALID_UID)),
      );

      const saved = await assertSucceeds(getDoc(doc(db, 'users', BORROWER_VALID_UID)));
      assert.equal(saved.data().termsAccepted, true);
      assert.equal(saved.data().termsPolicyVersion, '1.0');
      assert.equal(saved.data().privacyPolicyAccepted, true);
      assert.equal(saved.data().privacyPolicyVersion, '1.0');
      assert.ok(saved.data().createdAt instanceof Timestamp);
      assert.ok(saved.data().termsAcceptedAt instanceof Timestamp);
      assert.ok(saved.data().privacyPolicyAcceptedAt instanceof Timestamp);
    });

    test('2. Missing consent fields are rejected', async () => {
      const db = dbFor(BORROWER_VALID_UID);
      for (const requiredConsentField of [
        'termsAccepted',
        'termsPolicyVersion',
        'termsAcceptedAt',
        'privacyPolicyAccepted',
        'privacyPolicyVersion',
        'privacyPolicyAcceptedAt',
      ]) {
        const missing = makeRegistrationUserDoc(BORROWER_VALID_UID);
        delete missing[requiredConsentField];
        await assertFails(setDoc(doc(db, 'users', BORROWER_VALID_UID), missing));
      }
    });

    test('3. False or non-boolean acceptance values are rejected', async () => {
      const db = dbFor(BORROWER_VALID_UID);
      await assertFails(
        setDoc(
          doc(db, 'users', BORROWER_VALID_UID),
          makeRegistrationUserDoc(BORROWER_VALID_UID, { termsAccepted: false }),
        ),
      );
      await assertFails(
        setDoc(
          doc(db, 'users', BORROWER_VALID_UID),
          makeRegistrationUserDoc(BORROWER_VALID_UID, { privacyPolicyAccepted: false }),
        ),
      );
      await assertFails(
        setDoc(
          doc(db, 'users', BORROWER_VALID_UID),
          makeRegistrationUserDoc(BORROWER_VALID_UID, { termsAccepted: 'true' }),
        ),
      );
    });

    test('4. Incorrect policy versions are rejected', async () => {
      const db = dbFor(BORROWER_VALID_UID);
      await assertFails(
        setDoc(
          doc(db, 'users', BORROWER_VALID_UID),
          makeRegistrationUserDoc(BORROWER_VALID_UID, { termsPolicyVersion: '0.9' }),
        ),
      );
      await assertFails(
        setDoc(
          doc(db, 'users', BORROWER_VALID_UID),
          makeRegistrationUserDoc(BORROWER_VALID_UID, { privacyPolicyVersion: '2.0' }),
        ),
      );
    });

    test('5. Client-supplied timestamps on createdAt, termsAcceptedAt, and privacyPolicyAcceptedAt are rejected', async () => {
      const db = dbFor(BORROWER_VALID_UID);
      const clientTs = Timestamp.fromMillis(1733000000000);
      for (const tsField of ['createdAt', 'termsAcceptedAt', 'privacyPolicyAcceptedAt']) {
        await assertFails(
          setDoc(
            doc(db, 'users', BORROWER_VALID_UID),
            makeRegistrationUserDoc(BORROWER_VALID_UID, { [tsField]: clientTs }),
          ),
        );
        await assertFails(
          setDoc(
            doc(db, 'users', BORROWER_VALID_UID),
            makeRegistrationUserDoc(BORROWER_VALID_UID, { [tsField]: Date.now() }),
          ),
        );
        await assertFails(
          setDoc(
            doc(db, 'users', BORROWER_VALID_UID),
            makeRegistrationUserDoc(BORROWER_VALID_UID, { [tsField]: null }),
          ),
        );
      }
    });

    test('6. Existing profile updates (name, profileImage) work while consent and account fields remain immutable', async () => {
      const db = dbFor(BORROWER_VALID_UID);
      await assertSucceeds(
        setDoc(doc(db, 'users', BORROWER_VALID_UID), makeRegistrationUserDoc(BORROWER_VALID_UID)),
      );

      await assertSucceeds(
        setDoc(
          doc(db, 'users', BORROWER_VALID_UID),
          {
            name: 'Diya S.',
            profileImage: 'https://res.cloudinary.com/t2nvzeyq/image/upload/v1/profile.jpg',
          },
          { merge: true },
        ),
      );

      await assertFails(updateDoc(doc(db, 'users', BORROWER_VALID_UID), { termsAccepted: false }));
      await assertFails(updateDoc(doc(db, 'users', BORROWER_VALID_UID), { privacyPolicyAccepted: false }));
      await assertFails(updateDoc(doc(db, 'users', BORROWER_VALID_UID), { termsPolicyVersion: '2.0' }));
      await assertFails(updateDoc(doc(db, 'users', BORROWER_VALID_UID), { privacyPolicyVersion: '2.0' }));
      await assertFails(updateDoc(doc(db, 'users', BORROWER_VALID_UID), { termsAcceptedAt: serverTimestamp() }));
      await assertFails(updateDoc(doc(db, 'users', BORROWER_VALID_UID), { privacyPolicyAcceptedAt: deleteField() }));
      await assertFails(updateDoc(doc(db, 'users', BORROWER_VALID_UID), { createdAt: serverTimestamp() }));
      await assertFails(deleteDoc(doc(db, 'users', BORROWER_VALID_UID)));
    });
  });

  describe('Exchange creation policy consent guard', () => {
    beforeEach(async () => {
      const validTs = Timestamp.fromMillis(1733600000000);
      await seedDocs({
        users: {
          // Valid fully consented borrower
          [BORROWER_VALID_UID]: makeRegistrationUserDoc(BORROWER_VALID_UID, {
            createdAt: validTs,
            termsAcceptedAt: validTs,
            privacyPolicyAcceptedAt: validTs,
          }),
          // Legacy user document missing all consent fields
          [BORROWER_NO_CONSENT_UID]: {
            uid: BORROWER_NO_CONSENT_UID,
            name: 'Legacy User',
            email: 'legacy@example.edu',
            createdAt: validTs,
            profileImage: '',
            accountStatus: 'active',
          },
          // Partial consent (Terms accepted, Privacy missing; plus reverse case tested via update)
          [BORROWER_PARTIAL_UID]: {
            uid: BORROWER_PARTIAL_UID,
            name: 'Partial User',
            email: 'partial@example.edu',
            createdAt: validTs,
            profileImage: '',
            accountStatus: 'active',
            termsAccepted: true,
            termsPolicyVersion: '1.0',
            termsAcceptedAt: validTs,
          },
          // Outdated policy version
          [BORROWER_BAD_VERSION_UID]: makeRegistrationUserDoc(BORROWER_BAD_VERSION_UID, {
            createdAt: validTs,
            termsAcceptedAt: validTs,
            privacyPolicyAcceptedAt: validTs,
            termsPolicyVersion: '0.9',
            privacyPolicyVersion: '1.0',
          }),
          // False boolean acceptance or invalid non-timestamp
          [BORROWER_FALSE_UID]: makeRegistrationUserDoc(BORROWER_FALSE_UID, {
            createdAt: validTs,
            termsAccepted: true,
            termsAcceptedAt: validTs,
            privacyPolicyAccepted: false,
            privacyPolicyAcceptedAt: validTs,
          }),
        },
        items: {
          // Deliberately no users/{OWNER_UID} document so tests prove only requester consent is required
          item_1: makeItem(),
        },
      });
    });

    test('1. User without a users/{uid} document cannot create an exchange', async () => {
      await assertFails(
        createExchangeWithSecretBatch(dbFor(BORROWER_NO_DOC_UID), {
          exchangeId: 'ex_no_doc',
          borrowerUid: BORROWER_NO_DOC_UID,
        }),
      );
    });

    test('2. User without current consent (missing or false or non-timestamp) cannot create an exchange', async () => {
      await assertFails(
        createExchangeWithSecretBatch(dbFor(BORROWER_NO_CONSENT_UID), {
          exchangeId: 'ex_no_consent',
          borrowerUid: BORROWER_NO_CONSENT_UID,
        }),
      );
      await assertFails(
        createExchangeWithSecretBatch(dbFor(BORROWER_FALSE_UID), {
          exchangeId: 'ex_false_consent',
          borrowerUid: BORROWER_FALSE_UID,
        }),
      );

      // Non-timestamp termsAcceptedAt fails even when booleans/versions are present
      await testEnv.withSecurityRulesDisabled(async (context) => {
        await setDoc(doc(context.firestore(), 'users', 'borrower_bad_ts'), {
          uid: 'borrower_bad_ts',
          name: 'Bad Ts User',
          email: 'badts@example.edu',
          createdAt: Timestamp.fromMillis(1733600000000),
          profileImage: '',
          accountStatus: 'active',
          termsAccepted: true,
          termsPolicyVersion: '1.0',
          termsAcceptedAt: 1733600000000,
          privacyPolicyAccepted: true,
          privacyPolicyVersion: '1.0',
          privacyPolicyAcceptedAt: Timestamp.fromMillis(1733600000000),
        });
      });
      await assertFails(
        createExchangeWithSecretBatch(dbFor('borrower_bad_ts'), {
          exchangeId: 'ex_bad_ts_consent',
          borrowerUid: 'borrower_bad_ts',
        }),
      );
    });

    test('3. User with only partial consent cannot create an exchange', async () => {
      await assertFails(
        createExchangeWithSecretBatch(dbFor(BORROWER_PARTIAL_UID), {
          exchangeId: 'ex_partial_terms_only',
          borrowerUid: BORROWER_PARTIAL_UID,
        }),
      );

      // Privacy accepted only, Terms missing
      await testEnv.withSecurityRulesDisabled(async (context) => {
        const ts = Timestamp.fromMillis(1733600000000);
        await setDoc(doc(context.firestore(), 'users', 'borrower_privacy_only'), {
          uid: 'borrower_privacy_only',
          name: 'Privacy Only',
          email: 'privonly@example.edu',
          createdAt: ts,
          profileImage: '',
          accountStatus: 'active',
          privacyPolicyAccepted: true,
          privacyPolicyVersion: '1.0',
          privacyPolicyAcceptedAt: ts,
        });
      });
      await assertFails(
        createExchangeWithSecretBatch(dbFor('borrower_privacy_only'), {
          exchangeId: 'ex_partial_privacy_only',
          borrowerUid: 'borrower_privacy_only',
        }),
      );
    });

    test('4. User with incorrect policy versions cannot create an exchange', async () => {
      await assertFails(
        createExchangeWithSecretBatch(dbFor(BORROWER_BAD_VERSION_UID), {
          exchangeId: 'ex_bad_version_terms',
          borrowerUid: BORROWER_BAD_VERSION_UID,
        }),
      );

      await testEnv.withSecurityRulesDisabled(async (context) => {
        const ts = Timestamp.fromMillis(1733600000000);
        await setDoc(
          doc(context.firestore(), 'users', 'borrower_bad_privacy_ver'),
          makeRegistrationUserDoc('borrower_bad_privacy_ver', {
            createdAt: ts,
            termsAcceptedAt: ts,
            privacyPolicyAcceptedAt: ts,
            privacyPolicyVersion: '2.0',
          }),
        );
      });
      await assertFails(
        createExchangeWithSecretBatch(dbFor('borrower_bad_privacy_ver'), {
          exchangeId: 'ex_bad_version_privacy',
          borrowerUid: 'borrower_bad_privacy_ver',
        }),
      );
    });

    test('5. User with valid current consent can create a valid exchange even when owner has no users/{ownerUid} consent doc', async () => {
      const borrowerDb = dbFor(BORROWER_VALID_UID);
      await assertSucceeds(
        createExchangeWithSecretBatch(borrowerDb, {
          exchangeId: 'ex_valid_consented',
          borrowerUid: BORROWER_VALID_UID,
          pin: '4829',
        }),
      );

      const exSnap = await assertSucceeds(getDoc(doc(borrowerDb, 'exchanges', 'ex_valid_consented')));
      assert.equal(exSnap.data().status, 'AWAITING_RESPONSE');
      assert.equal(exSnap.data().pin, undefined);

      // Owner can accept and transition the exchange without requiring owner consent doc on update
      const ownerDb = dbFor(OWNER_UID);
      await assertSucceeds(
        runTransaction(ownerDb, async (tx) => {
          const exRef = doc(ownerDb, 'exchanges', 'ex_valid_consented');
          const itemRef = doc(ownerDb, 'items', 'item_1');
          await tx.get(exRef);
          await tx.get(itemRef);
          tx.update(exRef, {
            status: 'HANDOVER_PENDING',
            currentStepIndex: 3,
            updatedAt: serverTimestamp(),
            acceptedAt: serverTimestamp(),
          });
          tx.update(itemRef, {
            isAvailable: false,
            activeExchangeId: 'ex_valid_consented',
            updatedAt: 2000,
          });
        }),
      );
    });

    test('6. Existing CRIT-1, CRIT-2, and CRIT-3 protections remain strictly enforced for consented users', async () => {
      const borrowerDb = dbFor(BORROWER_VALID_UID);

      // CRIT-2: plaintext pin in parent doc rejected
      await assertFails(
        (() => {
          const batch = writeBatch(borrowerDb);
          batch.set(
            doc(borrowerDb, 'exchanges', 'ex_parent_pin'),
            makeExchange(BORROWER_VALID_UID, { pin: '4829' }),
          );
          batch.set(doc(borrowerDb, 'exchanges', 'ex_parent_pin', 'secrets', 'handover'), {
            borrowerUid: BORROWER_VALID_UID,
            pin: '4829',
          });
          return batch.commit();
        })(),
      );

      // CRIT-3: forged priceLabel rejected
      await assertFails(
        createExchangeWithSecretBatch(borrowerDb, {
          exchangeId: 'ex_forged_price',
          borrowerUid: BORROWER_VALID_UID,
          priceLabel: 'FREE',
          isFree: true,
        }),
      );

      // CRIT-3: client timestamp rejected
      await assertFails(
        createExchangeWithSecretBatch(borrowerDb, {
          exchangeId: 'ex_client_ts',
          borrowerUid: BORROWER_VALID_UID,
          createdAt: Timestamp.fromMillis(1733600000000),
        }),
      );

      // CRIT-1: locked item rejected
      await seedDocs({
        items: {
          item_locked: makeItem({ isAvailable: false, activeExchangeId: 'ex_other' }),
        },
      });
      await assertFails(
        createExchangeWithSecretBatch(borrowerDb, {
          exchangeId: 'ex_locked_item',
          borrowerUid: BORROWER_VALID_UID,
          itemId: 'item_locked',
        }),
      );
    });
  });
});
