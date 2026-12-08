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
  serverTimestamp,
  setDoc,
  setLogLevel,
  updateDoc,
} from 'firebase/firestore';

const __dirname = dirname(fileURLToPath(import.meta.url));
const RULES_PATH = resolve(__dirname, '../firestore.rules');
const PROJECT_ID = 'demo-borrowbuddy';

const USER_1_UID = 'student_1';
const USER_2_UID = 'student_2';
const LEGACY_UID = 'student_legacy';

let testEnv;

function makeRegistrationUserDoc(uid = USER_1_UID, overrides = {}) {
  return {
    uid,
    name: 'Aarav Patel',
    email: 'aarav.patel@example.edu',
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

function dbFor(uid) {
  return testEnv.authenticatedContext(uid).firestore();
}

function unauthDb() {
  return testEnv.unauthenticatedContext().firestore();
}

describe('BorrowBuddy Accountability Phase 2: Registration Consent & users/{userId} Rules', () => {
  before(async () => {
    setLogLevel('error');
    testEnv = await initializeTestEnvironment({
      projectId: PROJECT_ID,
      firestore: {
        rules: readFileSync(RULES_PATH, 'utf8'),
      },
    });
  });

  after(async () => {
    await testEnv.cleanup();
  });

  beforeEach(async () => {
    await testEnv.clearFirestore();
  });

  test('1. Successful new registration creates users/{uid} with server timestamps and cannot be created unauthenticated or cross-UID', async () => {
    const user1Db = dbFor(USER_1_UID);

    await assertFails(setDoc(doc(unauthDb(), 'users', USER_1_UID), makeRegistrationUserDoc(USER_1_UID)));
    await assertFails(setDoc(doc(dbFor(USER_2_UID), 'users', USER_1_UID), makeRegistrationUserDoc(USER_1_UID)));
    await assertFails(setDoc(doc(user1Db, 'users', USER_1_UID), makeRegistrationUserDoc(USER_2_UID)));

    await assertSucceeds(setDoc(doc(user1Db, 'users', USER_1_UID), makeRegistrationUserDoc(USER_1_UID)));

    const saved = await assertSucceeds(getDoc(doc(user1Db, 'users', USER_1_UID)));
    assert.equal(saved.data().termsAccepted, true);
    assert.equal(saved.data().termsPolicyVersion, '1.0');
    assert.equal(saved.data().privacyPolicyAccepted, true);
    assert.equal(saved.data().privacyPolicyVersion, '1.0');
    assert.ok(saved.data().createdAt instanceof Timestamp);
    assert.ok(saved.data().termsAcceptedAt instanceof Timestamp);
    assert.ok(saved.data().privacyPolicyAcceptedAt instanceof Timestamp);

    // Other users still cannot read private user document
    await assertFails(getDoc(doc(dbFor(USER_2_UID), 'users', USER_1_UID)));
  });

  test('2. Missing or false Terms / Privacy acceptance is rejected', async () => {
    const user1Db = dbFor(USER_1_UID);

    const missingTerms = makeRegistrationUserDoc(USER_1_UID);
    delete missingTerms.termsAccepted;
    await assertFails(setDoc(doc(user1Db, 'users', USER_1_UID), missingTerms));

    const missingPrivacy = makeRegistrationUserDoc(USER_1_UID);
    delete missingPrivacy.privacyPolicyAccepted;
    await assertFails(setDoc(doc(user1Db, 'users', USER_1_UID), missingPrivacy));

    await assertFails(
      setDoc(doc(user1Db, 'users', USER_1_UID), makeRegistrationUserDoc(USER_1_UID, { termsAccepted: false })),
    );
    await assertFails(
      setDoc(doc(user1Db, 'users', USER_1_UID), makeRegistrationUserDoc(USER_1_UID, { privacyPolicyAccepted: false })),
    );
    await assertFails(
      setDoc(doc(user1Db, 'users', USER_1_UID), makeRegistrationUserDoc(USER_1_UID, { termsAccepted: 'true' })),
    );
  });

  test('3. Missing or incorrect policy versions and password fields are rejected', async () => {
    const user1Db = dbFor(USER_1_UID);

    const missingTermsVer = makeRegistrationUserDoc(USER_1_UID);
    delete missingTermsVer.termsPolicyVersion;
    await assertFails(setDoc(doc(user1Db, 'users', USER_1_UID), missingTermsVer));

    const missingPrivacyVer = makeRegistrationUserDoc(USER_1_UID);
    delete missingPrivacyVer.privacyPolicyVersion;
    await assertFails(setDoc(doc(user1Db, 'users', USER_1_UID), missingPrivacyVer));

    await assertFails(
      setDoc(doc(user1Db, 'users', USER_1_UID), makeRegistrationUserDoc(USER_1_UID, { termsPolicyVersion: '0.9' })),
    );
    await assertFails(
      setDoc(doc(user1Db, 'users', USER_1_UID), makeRegistrationUserDoc(USER_1_UID, { privacyPolicyVersion: '2.0' })),
    );
    await assertFails(
      setDoc(doc(user1Db, 'users', USER_1_UID), makeRegistrationUserDoc(USER_1_UID, { password: 'plaintext_password' })),
    );
  });

  test('4. Client-generated createdAt, termsAcceptedAt, and privacyPolicyAcceptedAt timestamps are rejected', async () => {
    const user1Db = dbFor(USER_1_UID);
    const forgedTimestamp = Timestamp.fromMillis(1733000000000);

    for (const fieldName of ['createdAt', 'termsAcceptedAt', 'privacyPolicyAcceptedAt']) {
      await assertFails(
        setDoc(doc(user1Db, 'users', USER_1_UID), makeRegistrationUserDoc(USER_1_UID, { [fieldName]: forgedTimestamp })),
      );
      await assertFails(
        setDoc(doc(user1Db, 'users', USER_1_UID), makeRegistrationUserDoc(USER_1_UID, { [fieldName]: Date.now() })),
      );
      await assertFails(
        setDoc(doc(user1Db, 'users', USER_1_UID), makeRegistrationUserDoc(USER_1_UID, { [fieldName]: null })),
      );
      const omitted = makeRegistrationUserDoc(USER_1_UID);
      delete omitted[fieldName];
      await assertFails(setDoc(doc(user1Db, 'users', USER_1_UID), omitted));
    }
  });

  test('5. Legitimate profile updates (name and profileImage) succeed for new and legacy accounts, while consent/identity tampering or deletion is rejected', async () => {
    const user1Db = dbFor(USER_1_UID);
    const legacyDb = dbFor(LEGACY_UID);

    await assertSucceeds(setDoc(doc(user1Db, 'users', USER_1_UID), makeRegistrationUserDoc(USER_1_UID)));

    await testEnv.withSecurityRulesDisabled(async (context) => {
      await setDoc(doc(context.firestore(), 'users', LEGACY_UID), {
        uid: LEGACY_UID,
        name: 'Legacy Student',
        email: 'legacy@example.edu',
        createdAt: Timestamp.fromMillis(1730000000000),
        profileImage: '',
        accountStatus: 'active',
      });
    });

    // StudentProfileRepository merges { name, profileImage } on profile save
    await assertSucceeds(
      setDoc(
        doc(user1Db, 'users', USER_1_UID),
        {
          name: 'Aarav P.',
          profileImage: 'https://res.cloudinary.com/t2nvzeyq/image/upload/v1/avatar.jpg',
        },
        { merge: true },
      ),
    );
    await assertSucceeds(
      setDoc(
        doc(legacyDb, 'users', LEGACY_UID),
        {
          name: 'Legacy Student Updated',
          profileImage: '',
        },
        { merge: true },
      ),
    );

    // Modifying, forging, or deleting legal consent or immutable account fields fails
    await assertFails(updateDoc(doc(user1Db, 'users', USER_1_UID), { termsAccepted: false }));
    await assertFails(updateDoc(doc(user1Db, 'users', USER_1_UID), { privacyPolicyAccepted: false }));
    await assertFails(updateDoc(doc(user1Db, 'users', USER_1_UID), { termsPolicyVersion: '2.0' }));
    await assertFails(updateDoc(doc(user1Db, 'users', USER_1_UID), { privacyPolicyVersion: '0.9' }));
    await assertFails(updateDoc(doc(user1Db, 'users', USER_1_UID), { termsAcceptedAt: serverTimestamp() }));
    await assertFails(updateDoc(doc(user1Db, 'users', USER_1_UID), { privacyPolicyAcceptedAt: serverTimestamp() }));
    await assertFails(updateDoc(doc(user1Db, 'users', USER_1_UID), { termsAcceptedAt: deleteField() }));
    await assertFails(updateDoc(doc(user1Db, 'users', USER_1_UID), { createdAt: serverTimestamp() }));
    await assertFails(updateDoc(doc(user1Db, 'users', USER_1_UID), { accountStatus: 'verified' }));
    await assertFails(updateDoc(doc(user1Db, 'users', USER_1_UID), { uid: USER_2_UID }));
    await assertFails(deleteDoc(doc(user1Db, 'users', USER_1_UID)));
  });
});
