package com.borrowbuddy.app

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.ExchangeItem
import com.borrowbuddy.app.model.ExchangeRepository
import com.borrowbuddy.app.model.ExchangeStatus
import com.borrowbuddy.app.model.ItemRepository
import com.borrowbuddy.app.model.NotificationRepository
import com.borrowbuddy.app.model.StudentProfileRepository
import com.borrowbuddy.app.ui.ExchangeTimePresenter
import com.borrowbuddy.app.ui.HandoverVerificationMethod
import com.borrowbuddy.app.util.ActivityHelper
import com.borrowbuddy.app.util.QRCodeHelper
import com.borrowbuddy.app.util.TimeManagementHelper
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import com.google.firebase.firestore.Source
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class Crit1FirestoreEmulatorTest {

    companion object {
        private const val EXPECTED_PROJECT_ID = "borrowbuddy-420fd"
        private const val FIRESTORE_PORT = 8080
        private const val AUTH_PORT = 9099
        private const val TEST_PASSWORD = "TestPassword123!"
        private const val TIMEOUT_SECONDS = 45L

        private val httpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()

        private lateinit var appContext: Context
        private lateinit var emulatorHost: String
        private lateinit var firestore: FirebaseFirestore
        private lateinit var auth: FirebaseAuth

        private lateinit var ownerEmail: String
        private lateinit var borrower1Email: String
        private lateinit var borrower2Email: String
        private lateinit var ownerUid: String
        private lateinit var borrower1Uid: String
        private lateinit var borrower2Uid: String

        @JvmStatic
        @BeforeClass
        fun setUpEmulators() {
            appContext = InstrumentationRegistry.getInstrumentation().targetContext
            val args = InstrumentationRegistry.getArguments()
            emulatorHost = args.getString("emulatorHost")?.takeIf { it.isNotBlank() } ?: "10.0.2.2"

            val app = FirebaseApp.getInstance()
            assertEquals(
                "Tests must target borrowbuddy-420fd project configuration",
                EXPECTED_PROJECT_ID,
                app.options.projectId
            )

            // Fail fast if local Auth and Firestore emulators are not reachable before configuring SDKs
            assertEmulatorReachable(emulatorHost, FIRESTORE_PORT, "Firestore")
            assertEmulatorReachable(emulatorHost, AUTH_PORT, "Auth")

            firestore = FirebaseFirestore.getInstance()
            firestore.useEmulator(emulatorHost, FIRESTORE_PORT)
            firestore.firestoreSettings = FirebaseFirestoreSettings.Builder(firestore.firestoreSettings)
                .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
                .build()

            auth = FirebaseAuth.getInstance()
            auth.useEmulator(emulatorHost, AUTH_PORT)

            // Guard against any accidental fallback to production Firebase endpoints
            assertTrue(
                "Firestore host must point to local emulator ($emulatorHost)",
                firestore.firestoreSettings.host.contains(emulatorHost)
            )
            assertFalse(
                "Firestore emulator connection must not use production SSL",
                firestore.firestoreSettings.isSslEnabled
            )

            clearEmulatorAccounts()
            val runTag = System.currentTimeMillis()
            ownerEmail = "owner_$runTag@borrowbuddy.test"
            borrower1Email = "borrower1_$runTag@borrowbuddy.test"
            borrower2Email = "borrower2_$runTag@borrowbuddy.test"

            ownerUid = createEmulatorUser(ownerEmail)
            borrower1Uid = createEmulatorUser(borrower1Email)
            borrower2Uid = createEmulatorUser(borrower2Email)
            auth.signOut()
        }

        private fun assertEmulatorReachable(host: String, port: Int, name: String) {
            val request = Request.Builder()
                .url("http://$host:$port/")
                .get()
                .build()
            try {
                httpClient.newCall(request).execute().use { /* Any HTTP response proves socket connectivity */ }
            } catch (e: Exception) {
                throw AssertionError(
                    "$name Emulator not reachable at http://$host:$port. " +
                        "Aborting to prevent touching production Firebase.",
                    e
                )
            }
        }

        private fun clearEmulatorAccounts() {
            val request = Request.Builder()
                .url("http://$emulatorHost:$AUTH_PORT/emulator/v1/projects/$EXPECTED_PROJECT_ID/accounts")
                .delete()
                .build()
            httpClient.newCall(request).execute().use { response ->
                assertTrue(
                    "Failed to clear Auth Emulator accounts: HTTP ${response.code}",
                    response.isSuccessful
                )
            }
        }

        private fun clearEmulatorFirestore() {
            val request = Request.Builder()
                .url(
                    "http://$emulatorHost:$FIRESTORE_PORT/emulator/v1/projects/" +
                        "$EXPECTED_PROJECT_ID/databases/(default)/documents"
                )
                .delete()
                .build()
            var lastError: Throwable? = null
            for (attempt in 1..3) {
                try {
                    httpClient.newCall(request).execute().use { response ->
                        if (response.isSuccessful) {
                            return
                        }
                        lastError = AssertionError("Failed to clear Firestore Emulator data: HTTP ${response.code}")
                        if (response.code < 500 || attempt == 3) {
                            throw lastError!!
                        }
                    }
                } catch (e: java.io.IOException) {
                    lastError = e
                    if (attempt == 3) {
                        throw AssertionError("Failed to clear Firestore Emulator data after $attempt attempts", e)
                    }
                }
                Thread.sleep(400L)
            }
            if (lastError != null) {
                throw lastError!!
            }
        }

        private fun createEmulatorUser(email: String): String {
            auth.signOut()
            val result = Tasks.await(
                auth.createUserWithEmailAndPassword(email, TEST_PASSWORD),
                TIMEOUT_SECONDS,
                TimeUnit.SECONDS
            )
            val uid = result.user?.uid
            assertNotNull("Expected non-null UID for created emulator user $email", uid)
            return uid!!
        }
    }

    @Before
    fun setUp() {
        resetLocalRepositories()
        auth.signOut()
        clearEmulatorFirestore()
        seedConsentedUserDoc(borrower1Email, borrower1Uid, "Borrower One")
        seedConsentedUserDoc(borrower2Email, borrower2Uid, "Borrower Two")
        auth.signOut()
    }

    private fun seedConsentedUserDoc(email: String, uid: String, fullName: String) {
        signInAs(email, uid)
        val userPayload = RegisterActivity.buildNewUserDocumentMap(
            uid = uid,
            fullName = fullName,
            email = email
        )
        Tasks.await(
            firestore.collection("users").document(uid).set(userPayload),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
    }

    @After
    fun tearDown() {
        resetLocalRepositories()
        auth.signOut()
    }

    private fun resetLocalRepositories() {
        ExchangeRepository.clearSession()
        ItemRepository.clearSession()
        StudentProfileRepository.clearSession(appContext)
        NotificationRepository.clearSession(appContext)
    }

    private fun signInAs(email: String, expectedUid: String) {
        ExchangeRepository.clearSession()
        auth.signOut()
        val result = Tasks.await(
            auth.signInWithEmailAndPassword(email, TEST_PASSWORD),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        assertEquals(expectedUid, result.user?.uid)
    }

    private fun createItemAsOwner(itemId: String): CampusItem {
        signInAs(ownerEmail, ownerUid)
        val item = CampusItem(
            id = itemId,
            title = "Scientific Calculator",
            description = "Casio fx-991EX",
            category = "TECH",
            priceLabel = "FREE",
            isFree = true,
            pickupSpot = "Central Library",
            ownerName = "Owner Student",
            ownerUid = ownerUid,
            maxDuration = "Up to 3 days",
            isAvailable = true
        )
        val latch = CountDownLatch(1)
        val okRef = AtomicBoolean(false)
        val errRef = AtomicReference<String?>(null)
        ItemRepository.createItem(item) { ok, err ->
            okRef.set(ok)
            errRef.set(err)
            latch.countDown()
        }
        assertTrue("Timed out waiting for ItemRepository.createItem", latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        assertTrue("Item creation failed: ${errRef.get()}", okRef.get())
        return item
    }

    private fun submitBorrowRequestAs(
        borrowerEmail: String,
        borrowerUid: String,
        item: CampusItem,
        pin: String = "1234",
        requestedDurationMillis: Long = TimeManagementHelper.MILLIS_PER_DAY
    ): ExchangeItem {
        signInAs(borrowerEmail, borrowerUid)
        val latch = CountDownLatch(1)
        val okRef = AtomicBoolean(false)
        val errRef = AtomicReference<String?>(null)
        val exchange = ExchangeRepository.addBorrowRequest(
            item = item,
            returnTime = "Within 24 hours",
            borrowerNote = "Need for exam prep",
            pin = pin,
            requestedDurationMillis = requestedDurationMillis,
            borrowerAcknowledged = true
        ) { ok, err ->
            okRef.set(ok)
            errRef.set(err)
            latch.countDown()
        }
        assertTrue("Timed out waiting for addBorrowRequest", latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        assertTrue("addBorrowRequest failed: ${errRef.get()}", okRef.get())
        return exchange
    }

    private fun waitForExchangeInSession(exchangeId: String, expectedStatus: ExchangeStatus) {
        val latch = CountDownLatch(1)
        fun isSynced(): Boolean =
            ExchangeRepository.findById(exchangeId)?.status == expectedStatus

        val listener: () -> Unit = {
            if (isSynced()) {
                latch.countDown()
            }
        }
        ExchangeRepository.registerListener(listener)
        try {
            ExchangeRepository.startListening()
            if (!isSynced()) {
                assertTrue(
                    "Timed out waiting for exchange $exchangeId to sync in status $expectedStatus",
                    latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                )
            }
        } finally {
            ExchangeRepository.unregisterListener(listener)
        }
    }

    private fun awaitTransition(trigger: ((Boolean, String?) -> Unit) -> Unit): Pair<Boolean, String?> {
        val latch = CountDownLatch(1)
        val okRef = AtomicBoolean(false)
        val errRef = AtomicReference<String?>(null)
        trigger { ok, err ->
            okRef.set(ok)
            errRef.set(err)
            latch.countDown()
        }
        assertTrue("Timed out waiting for ExchangeRepository transition", latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        return okRef.get() to errRef.get()
    }

    private fun awaitItemAction(trigger: ((Boolean, String?) -> Unit) -> Unit): Pair<Boolean, String?> {
        val latch = CountDownLatch(1)
        val okRef = AtomicBoolean(false)
        val errRef = AtomicReference<String?>(null)
        trigger { ok, err ->
            okRef.set(ok)
            errRef.set(err)
            latch.countDown()
        }
        assertTrue("Timed out waiting for ItemRepository action", latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        return okRef.get() to errRef.get()
    }

    @Test
    fun scenario1_ownerAcceptsPendingRequest_locksItemAtomically() {
        val item = createItemAsOwner("item_accept_1")
        val ex1 = submitBorrowRequestAs(borrower1Email, borrower1Uid, item)

        signInAs(ownerEmail, ownerUid)
        waitForExchangeInSession(ex1.id, ExchangeStatus.AWAITING_RESPONSE)

        val (ok, err) = awaitTransition { cb -> ExchangeRepository.acceptRequest(ex1.id, cb) }
        assertTrue("Expected acceptRequest to succeed, got error=$err", ok)

        val exSnap = Tasks.await(
            firestore.collection(ExchangeRepository.COLLECTION_EXCHANGES).document(ex1.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        val itemSnap = Tasks.await(
            firestore.collection(ItemRepository.COLLECTION_ITEMS).document(item.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )

        assertEquals("HANDOVER_PENDING", exSnap.getString("status"))
        assertEquals(3L, exSnap.getLong("currentStepIndex"))
        assertEquals(false, itemSnap.getBoolean("isAvailable"))
        assertEquals(ex1.id, itemSnap.getString("activeExchangeId"))
    }

    @Test
    fun scenario2_competingAcceptRejected_originalLockPreserved() {
        val item = createItemAsOwner("item_compete_2")
        val ex1 = submitBorrowRequestAs(borrower1Email, borrower1Uid, item, pin = "1111")
        val ex2 = submitBorrowRequestAs(borrower2Email, borrower2Uid, item, pin = "2222")

        // Owner accepts ex1 first
        signInAs(ownerEmail, ownerUid)
        waitForExchangeInSession(ex1.id, ExchangeStatus.AWAITING_RESPONSE)
        waitForExchangeInSession(ex2.id, ExchangeStatus.AWAITING_RESPONSE)
        val (firstOk, firstErr) = awaitTransition { cb -> ExchangeRepository.acceptRequest(ex1.id, cb) }
        assertTrue("Expected first acceptRequest to succeed, got $firstErr", firstOk)

        // Another borrower cannot accept the competing request
        signInAs(borrower2Email, borrower2Uid)
        waitForExchangeInSession(ex2.id, ExchangeStatus.AWAITING_RESPONSE)
        val (borrowerAcceptOk, borrowerAcceptErr) = awaitTransition { cb ->
            ExchangeRepository.acceptRequest(ex2.id, cb)
        }
        assertFalse("Expected borrower acceptRequest to fail", borrowerAcceptOk)
        assertNotNull("Expected non-null error when borrower attempts accept", borrowerAcceptErr)

        // Even the owner cannot accept competing ex2 while item is locked by ex1
        signInAs(ownerEmail, ownerUid)
        waitForExchangeInSession(ex2.id, ExchangeStatus.AWAITING_RESPONSE)
        val (secondOwnerAcceptOk, secondOwnerAcceptErr) = awaitTransition { cb ->
            ExchangeRepository.acceptRequest(ex2.id, cb)
        }
        assertFalse("Expected second owner acceptRequest on locked item to fail", secondOwnerAcceptOk)
        assertNotNull("Expected meaningful error when accepting locked item", secondOwnerAcceptErr)

        val itemSnap = Tasks.await(
            firestore.collection(ItemRepository.COLLECTION_ITEMS).document(item.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        assertEquals(false, itemSnap.getBoolean("isAvailable"))
        assertEquals(ex1.id, itemSnap.getString("activeExchangeId"))

        // Verify ex2 remains AWAITING_RESPONSE on server
        signInAs(borrower2Email, borrower2Uid)
        val ex2Snap = Tasks.await(
            firestore.collection(ExchangeRepository.COLLECTION_EXCHANGES).document(ex2.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        assertEquals("AWAITING_RESPONSE", ex2Snap.getString("status"))
    }

    @Test
    fun scenario3_ownerConfirmsReturn_unlocksItemAtomically() {
        val item = createItemAsOwner("item_return_3")
        val ex1 = submitBorrowRequestAs(borrower1Email, borrower1Uid, item, pin = "4321")

        // Owner accepts and verifies handover -> BORROWED
        signInAs(ownerEmail, ownerUid)
        waitForExchangeInSession(ex1.id, ExchangeStatus.AWAITING_RESPONSE)
        val (acceptOk, acceptErr) = awaitTransition { cb -> ExchangeRepository.acceptRequest(ex1.id, cb) }
        assertTrue("Accept failed: $acceptErr", acceptOk)

        waitForExchangeInSession(ex1.id, ExchangeStatus.HANDOVER_PENDING)
        val (handoverOk, handoverErr) = awaitTransition { cb ->
            ExchangeRepository.confirmHandoverWithVerification(
                exchangeId = ex1.id,
                enteredPin = "4321",
                verificationMethod = HandoverVerificationMethod.MANUAL_OTP,
                onComplete = cb
            )
        }
        assertTrue("Handover verification failed: $handoverErr", handoverOk)

        // Borrower initiates return -> RETURN_PENDING
        signInAs(borrower1Email, borrower1Uid)
        waitForExchangeInSession(ex1.id, ExchangeStatus.BORROWED)
        val (initReturnOk, initReturnErr) = awaitTransition { cb ->
            ExchangeRepository.initiateReturn(ex1.id, cb)
        }
        assertTrue("Initiate return failed: $initReturnErr", initReturnOk)

        // Owner confirms return -> COMPLETED + atomic item unlock
        signInAs(ownerEmail, ownerUid)
        waitForExchangeInSession(ex1.id, ExchangeStatus.RETURN_PENDING)
        val (confirmReturnOk, confirmReturnErr) = awaitTransition { cb ->
            ExchangeRepository.confirmReturn(ex1.id, cb)
        }
        assertTrue("Confirm return failed: $confirmReturnErr", confirmReturnOk)

        val exSnap = Tasks.await(
            firestore.collection(ExchangeRepository.COLLECTION_EXCHANGES).document(ex1.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        val itemSnap = Tasks.await(
            firestore.collection(ItemRepository.COLLECTION_ITEMS).document(item.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )

        assertEquals("COMPLETED", exSnap.getString("status"))
        assertEquals(7L, exSnap.getLong("currentStepIndex"))
        assertEquals(true, itemSnap.getBoolean("isAvailable"))
        assertEquals("", itemSnap.getString("activeExchangeId"))
    }

    @Test
    fun scenario4_ownerCannotPauseResumeOrDeleteLockedItem() {
        val item = createItemAsOwner("item_locked_4")
        val ex1 = submitBorrowRequestAs(borrower1Email, borrower1Uid, item)

        signInAs(ownerEmail, ownerUid)
        waitForExchangeInSession(ex1.id, ExchangeStatus.AWAITING_RESPONSE)
        val (acceptOk, acceptErr) = awaitTransition { cb -> ExchangeRepository.acceptRequest(ex1.id, cb) }
        assertTrue("Accept failed: $acceptErr", acceptOk)

        // Clear local repository session so ItemRepository hits the Firestore transaction instead of local cache
        ExchangeRepository.clearSession()
        StudentProfileRepository.clearSession(appContext)

        val (pauseOk, pauseErr) = awaitItemAction { cb ->
            ItemRepository.updateItemAvailability(
                item = item.copy(isAvailable = true),
                isAvailable = false,
                actorUid = ownerUid,
                onComplete = cb
            )
        }
        assertFalse("Expected pause on locked item to fail", pauseOk)
        assertNotNull("Expected meaningful error when pausing locked item", pauseErr)

        val (resumeOk, resumeErr) = awaitItemAction { cb ->
            ItemRepository.updateItemAvailability(
                item = item.copy(isAvailable = false),
                isAvailable = true,
                actorUid = ownerUid,
                onComplete = cb
            )
        }
        assertFalse("Expected resume on locked item to fail", resumeOk)
        assertNotNull("Expected meaningful error when resuming locked item", resumeErr)

        val (deleteOk, deleteErr) = awaitItemAction { cb ->
            ItemRepository.deleteItem(item.id, cb)
        }
        assertFalse("Expected deleteItem on locked item to fail", deleteOk)
        assertNotNull("Expected meaningful error when deleting locked item", deleteErr)

        val itemSnap = Tasks.await(
            firestore.collection(ItemRepository.COLLECTION_ITEMS).document(item.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        assertTrue("Locked item must still exist", itemSnap.exists())
        assertEquals(false, itemSnap.getBoolean("isAvailable"))
        assertEquals(ex1.id, itemSnap.getString("activeExchangeId"))
    }

    @Test
    fun scenario5_borrowerCancelsAwaitingResponse_itemRemainsUnlocked() {
        val item = createItemAsOwner("item_cancel_5")
        val ex1 = submitBorrowRequestAs(borrower1Email, borrower1Uid, item)

        signInAs(borrower1Email, borrower1Uid)
        waitForExchangeInSession(ex1.id, ExchangeStatus.AWAITING_RESPONSE)

        val (cancelOk, cancelErr) = awaitTransition { cb ->
            ExchangeRepository.cancelRequest(ex1.id, cb)
        }
        assertTrue("Expected cancelRequest on AWAITING_RESPONSE to succeed, got $cancelErr", cancelOk)

        val exSnap = Tasks.await(
            firestore.collection(ExchangeRepository.COLLECTION_EXCHANGES).document(ex1.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        val itemSnap = Tasks.await(
            firestore.collection(ItemRepository.COLLECTION_ITEMS).document(item.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )

        assertEquals("CANCELLED", exSnap.getString("status"))
        assertEquals(1L, exSnap.getLong("currentStepIndex"))
        assertEquals(true, itemSnap.getBoolean("isAvailable"))
        val lockValue = itemSnap.getString("activeExchangeId").orEmpty()
        assertEquals("", lockValue)
    }

    @Test
    fun scenario6_borrowRequestIsolatesPinSecret_ownerCannotReadSecret() {
        val item = createItemAsOwner("item_secret_6")
        val ex1 = submitBorrowRequestAs(borrower1Email, borrower1Uid, item, pin = "7420")

        // Verify parent exchange doc does NOT contain plaintext pin
        signInAs(borrower1Email, borrower1Uid)
        val parentSnap = Tasks.await(
            firestore.collection(ExchangeRepository.COLLECTION_EXCHANGES).document(ex1.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        assertTrue(parentSnap.exists())
        assertFalse("Parent exchange document must not store plaintext pin", parentSnap.contains("pin"))

        // Verify borrower can read the private secret subdocument
        val borrowerSecretSnap = Tasks.await(
            firestore.collection(ExchangeRepository.COLLECTION_EXCHANGES)
                .document(ex1.id)
                .collection(ExchangeRepository.SUBCOLLECTION_SECRETS)
                .document(ExchangeRepository.DOC_HANDOVER_SECRET)
                .get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        assertTrue(borrowerSecretSnap.exists())
        assertEquals(borrower1Uid, borrowerSecretSnap.getString("borrowerUid"))
        assertEquals("7420", borrowerSecretSnap.getString("pin"))

        // Verify owner is denied reading secrets/handover and never gets a cached borrow PIN
        signInAs(ownerEmail, ownerUid)
        waitForExchangeInSession(ex1.id, ExchangeStatus.AWAITING_RESPONSE)
        assertEquals(null, ExchangeRepository.getCachedBorrowPin(ex1.id))

        var readDenied = false
        try {
            Tasks.await(
                firestore.collection(ExchangeRepository.COLLECTION_EXCHANGES)
                    .document(ex1.id)
                    .collection(ExchangeRepository.SUBCOLLECTION_SECRETS)
                    .document(ExchangeRepository.DOC_HANDOVER_SECRET)
                    .get(Source.SERVER),
                TIMEOUT_SECONDS,
                TimeUnit.SECONDS
            )
        } catch (e: Exception) {
            val cause = e.cause
            readDenied = cause is FirebaseFirestoreException &&
                cause.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
        }
        assertTrue("Owner must receive PERMISSION_DENIED when reading secrets/handover", readDenied)
    }

    @Test
    fun scenario7_borrowerPinHydratesAcrossSessionRestart_preservesQrFormat() {
        val item = createItemAsOwner("item_hydrate_7")
        val ex1 = submitBorrowRequestAs(borrower1Email, borrower1Uid, item, pin = "0842")

        // Simulate app restart / fresh session
        signInAs(borrower1Email, borrower1Uid)
        waitForExchangeInSession(ex1.id, ExchangeStatus.AWAITING_RESPONSE)

        val latch = CountDownLatch(1)
        val fetchedPinRef = AtomicReference<String?>(null)
        val errRef = AtomicReference<String?>(null)
        ExchangeRepository.fetchHandoverPinForBorrower(ex1.id) { fetchedPin, err ->
            fetchedPinRef.set(fetchedPin)
            errRef.set(err)
            latch.countDown()
        }
        assertTrue("Timed out hydrating borrower PIN", latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        assertEquals(null, errRef.get())
        assertEquals("0842", fetchedPinRef.get())

        val qrPayload = QRCodeHelper.buildHandoverPayload(ex1.id, fetchedPinRef.get().orEmpty())
        assertEquals("BB_HANDOVER|${ex1.id}|0842", qrPayload)
    }

    @Test
    fun scenario8_ownerHandoverRejectsWrongPin_thenSucceedsWithCorrectPin() {
        val item = createItemAsOwner("item_handover_8")
        val ex1 = submitBorrowRequestAs(borrower1Email, borrower1Uid, item, pin = "7420")

        signInAs(ownerEmail, ownerUid)
        waitForExchangeInSession(ex1.id, ExchangeStatus.AWAITING_RESPONSE)
        val (acceptOk, acceptErr) = awaitTransition { cb -> ExchangeRepository.acceptRequest(ex1.id, cb) }
        assertTrue("Expected acceptRequest to succeed, got $acceptErr", acceptOk)

        // Wrong PIN rejected cleanly without exposing the stored PIN
        val (wrongOk, wrongErr) = awaitTransition { cb ->
            ExchangeRepository.confirmHandoverWithVerification(
                exchangeId = ex1.id,
                enteredPin = "9999",
                verificationMethod = HandoverVerificationMethod.MANUAL_OTP,
                onComplete = cb
            )
        }
        assertFalse("Wrong handover PIN must be rejected", wrongOk)
        assertEquals("Incorrect handover PIN or verification failed.", wrongErr)

        val midSnap = Tasks.await(
            firestore.collection(ExchangeRepository.COLLECTION_EXCHANGES).document(ex1.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        assertEquals("HANDOVER_PENDING", midSnap.getString("status"))

        // Correct PIN via QR scan transitions cleanly to BORROWED
        val (rightOk, rightErr) = awaitTransition { cb ->
            ExchangeRepository.confirmHandoverWithVerification(
                exchangeId = ex1.id,
                enteredPin = "7420",
                verificationMethod = HandoverVerificationMethod.QR_SCAN,
                onComplete = cb
            )
        }
        assertTrue("Expected correct PIN handover to succeed, got $rightErr", rightOk)

        val finalSnap = Tasks.await(
            firestore.collection(ExchangeRepository.COLLECTION_EXCHANGES).document(ex1.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        assertEquals("BORROWED", finalSnap.getString("status"))
        assertEquals(4L, finalSnap.getLong("currentStepIndex"))
        assertEquals("7420", finalSnap.getString("handoverVerifiedPin"))
        assertEquals("QR_SCAN", finalSnap.getString("handoverVerificationMethod"))
        assertFalse("Parent exchange doc must remain without plaintext pin", finalSnap.contains("pin"))
    }

    @Test
    fun scenario9_fullLifecycleWritesServerTimestampsAndPreservesHandoverAtAcrossCompletion() {
        val item = createItemAsOwner("item_timestamps_9")
        val ex1 = submitBorrowRequestAs(borrower1Email, borrower1Uid, item, pin = "6543")

        val createdSnap = Tasks.await(
            firestore.collection(ExchangeRepository.COLLECTION_EXCHANGES).document(ex1.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        assertNotNull("createdAt must be server Timestamp", createdSnap.getTimestamp("createdAt"))
        assertNotNull("updatedAt must be server Timestamp", createdSnap.getTimestamp("updatedAt"))
        assertEquals(true, createdSnap.getBoolean("borrowerAcknowledged"))
        assertEquals(com.borrowbuddy.app.model.LegalDocuments.CURRENT_POLICY_VERSION, createdSnap.getString("borrowerAcknowledgementVersion"))
        assertNotNull("borrowerAcknowledgedAt must be server Timestamp", createdSnap.getTimestamp("borrowerAcknowledgedAt"))
        assertEquals(null, createdSnap.getTimestamp("acceptedAt"))
        assertEquals(null, createdSnap.getTimestamp("handoverAt"))

        // 1. Owner accepts -> acceptedAt server Timestamp
        signInAs(ownerEmail, ownerUid)
        waitForExchangeInSession(ex1.id, ExchangeStatus.AWAITING_RESPONSE)
        val (acceptOk, acceptErr) = awaitTransition { cb -> ExchangeRepository.acceptRequest(ex1.id, cb) }
        assertTrue("acceptRequest failed: $acceptErr", acceptOk)

        val acceptedSnap = Tasks.await(
            firestore.collection(ExchangeRepository.COLLECTION_EXCHANGES).document(ex1.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        val acceptedAt = acceptedSnap.getTimestamp("acceptedAt")
        assertNotNull("acceptedAt must be server Timestamp", acceptedAt)
        assertEquals(null, acceptedSnap.getTimestamp("handoverAt"))

        // 2. Owner confirms handover -> handoverAt server Timestamp
        val (handoverOk, handoverErr) = awaitTransition { cb ->
            ExchangeRepository.confirmHandoverWithVerification(
                exchangeId = ex1.id,
                enteredPin = "6543",
                verificationMethod = HandoverVerificationMethod.QR_SCAN,
                onComplete = cb
            )
        }
        assertTrue("confirmHandoverWithVerification failed: $handoverErr", handoverOk)

        val borrowedSnap = Tasks.await(
            firestore.collection(ExchangeRepository.COLLECTION_EXCHANGES).document(ex1.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        val handoverAt = borrowedSnap.getTimestamp("handoverAt")
        assertNotNull("handoverAt must be server Timestamp", handoverAt)

        // 3. Borrower initiates return -> returnInitiatedAt set, handoverAt preserved
        signInAs(borrower1Email, borrower1Uid)
        waitForExchangeInSession(ex1.id, ExchangeStatus.BORROWED)
        val (retInitOk, retInitErr) = awaitTransition { cb -> ExchangeRepository.initiateReturn(ex1.id, cb) }
        assertTrue("initiateReturn failed: $retInitErr", retInitOk)

        val returnPendingSnap = Tasks.await(
            firestore.collection(ExchangeRepository.COLLECTION_EXCHANGES).document(ex1.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        assertNotNull("returnInitiatedAt must be server Timestamp", returnPendingSnap.getTimestamp("returnInitiatedAt"))
        assertEquals(handoverAt, returnPendingSnap.getTimestamp("handoverAt"))

        // 4. Owner confirms return -> completedAt set, handoverAt & returnInitiatedAt preserved
        signInAs(ownerEmail, ownerUid)
        waitForExchangeInSession(ex1.id, ExchangeStatus.RETURN_PENDING)
        val (completeOk, completeErr) = awaitTransition { cb -> ExchangeRepository.confirmReturn(ex1.id, cb) }
        assertTrue("confirmReturn failed: $completeErr", completeOk)

        val completedSnap = Tasks.await(
            firestore.collection(ExchangeRepository.COLLECTION_EXCHANGES).document(ex1.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        assertEquals(acceptedAt, completedSnap.getTimestamp("acceptedAt"))
        assertEquals(handoverAt, completedSnap.getTimestamp("handoverAt"))
        assertEquals(returnPendingSnap.getTimestamp("returnInitiatedAt"), completedSnap.getTimestamp("returnInitiatedAt"))
        assertNotNull("completedAt must be server Timestamp", completedSnap.getTimestamp("completedAt"))
        assertNotNull("updatedAt must be server Timestamp", completedSnap.getTimestamp("updatedAt"))

        // Read-side integration: borrowed snapshot derives due date from handoverAt + requestedDurationMillis,
        // while completed exchange retains handoverAtMillis without surfacing active overdue state.
        val borrowedDomain = ExchangeRepository.docToExchangeItem(borrowedSnap, ownerUid)
        assertNotNull(borrowedDomain)
        val borrowedDue = ExchangeRepository.calculateEffectiveDueAtMillis(borrowedDomain!!)
        assertEquals(
            handoverAt!!.toDate().time + TimeManagementHelper.MILLIS_PER_DAY,
            borrowedDue
        )

        val completedDomain = ExchangeRepository.docToExchangeItem(completedSnap, ownerUid)
        assertNotNull(completedDomain)
        assertEquals(handoverAt.toDate().time, completedDomain!!.handoverAtMillis)
        assertEquals(null, ExchangeRepository.resolveHandoverAtMillis(completedDomain))
        assertEquals(
            completedSnap.getTimestamp("completedAt")!!.toDate().time,
            ActivityHelper.getActivityTimestampMillis(completedDomain)
        )
        val completedDisplay = ExchangeTimePresenter.buildDisplayInfo(
            exchange = completedDomain,
            nowMillis = handoverAt.toDate().time + 30L * TimeManagementHelper.MILLIS_PER_DAY
        )
        assertFalse(completedDisplay.isOverdue)
        assertEquals(ExchangeStatus.COMPLETED, completedDisplay.effectiveStatus)
    }

    @Test
    fun scenario10_declineAndLockedCancelBranchesWriteServerTimestamps() {
        val item1 = createItemAsOwner("item_decline_10")
        val exDecline = submitBorrowRequestAs(borrower1Email, borrower1Uid, item1, pin = "1357")

        signInAs(ownerEmail, ownerUid)
        waitForExchangeInSession(exDecline.id, ExchangeStatus.AWAITING_RESPONSE)
        val (declineOk, declineErr) = awaitTransition { cb -> ExchangeRepository.declineRequest(exDecline.id, cb) }
        assertTrue("declineRequest failed: $declineErr", declineOk)

        val declinedSnap = Tasks.await(
            firestore.collection(ExchangeRepository.COLLECTION_EXCHANGES).document(exDecline.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        assertEquals("DECLINED", declinedSnap.getString("status"))
        assertNotNull("declinedAt must be server Timestamp", declinedSnap.getTimestamp("declinedAt"))
        assertNotNull("updatedAt must be server Timestamp", declinedSnap.getTimestamp("updatedAt"))

        // Borrower cancels accepted (locked) exchange -> cancelledAt set, acceptedAt preserved, item unlocked
        val item2 = createItemAsOwner("item_cancel_locked_10")
        val exCancel = submitBorrowRequestAs(borrower1Email, borrower1Uid, item2, pin = "2468")
        signInAs(ownerEmail, ownerUid)
        waitForExchangeInSession(exCancel.id, ExchangeStatus.AWAITING_RESPONSE)
        val (acceptOk, acceptErr) = awaitTransition { cb -> ExchangeRepository.acceptRequest(exCancel.id, cb) }
        assertTrue("acceptRequest failed: $acceptErr", acceptOk)

        signInAs(borrower1Email, borrower1Uid)
        waitForExchangeInSession(exCancel.id, ExchangeStatus.HANDOVER_PENDING)
        val (cancelOk, cancelErr) = awaitTransition { cb -> ExchangeRepository.cancelRequest(exCancel.id, cb) }
        assertTrue("cancelRequest failed: $cancelErr", cancelOk)

        val cancelledSnap = Tasks.await(
            firestore.collection(ExchangeRepository.COLLECTION_EXCHANGES).document(exCancel.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        val unlockedItemSnap = Tasks.await(
            firestore.collection(ItemRepository.COLLECTION_ITEMS).document(item2.id).get(Source.SERVER),
            TIMEOUT_SECONDS,
            TimeUnit.SECONDS
        )
        assertEquals("CANCELLED", cancelledSnap.getString("status"))
        assertNotNull("acceptedAt must remain present", cancelledSnap.getTimestamp("acceptedAt"))
        assertNotNull("cancelledAt must be server Timestamp", cancelledSnap.getTimestamp("cancelledAt"))
        assertNotNull("updatedAt must be server Timestamp", cancelledSnap.getTimestamp("updatedAt"))
        assertEquals(true, unlockedItemSnap.getBoolean("isAvailable"))
        assertEquals("", unlockedItemSnap.getString("activeExchangeId").orEmpty())
    }
}
