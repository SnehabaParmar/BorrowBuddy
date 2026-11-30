package com.borrowbuddy.app

import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.StudentProfile
import com.borrowbuddy.app.model.StudentProfileRepository
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class StudentProfileRepositoryTest {

    @Before
    fun setUp() {
        StudentProfileRepository.resetToMockDefaults()
    }

    @Test
    fun testGetCurrentUserProfile_containsValidDefaults() {
        val profile = StudentProfileRepository.getCurrentUserProfile()
        assertNotNull(profile)
        assertTrue("Name should not be blank", profile.fullName.isNotBlank())
        assertTrue("College should contain Gujarat University", profile.college.contains("Gujarat University"))
        assertEquals("IMSc.IT", profile.department)
        assertFalse("Campus verification should default to false", profile.isVerifiedCampusStudent)
        assertTrue(profile.email.contains("@"))
    }

    @Test
    fun testGetPublicStudentProfile_masksPrivateEmail() {
        // Public profile of current user should NEVER expose private email
        val publicSelf = StudentProfileRepository.getPublicStudentProfile("user_current", null)
        assertNotNull("Should resolve public profile for self", publicSelf)
        assertEquals("", publicSelf?.email)
        assertEquals("Harsh Mistry", publicSelf?.fullName)

        // Resolve peer profile
        val peer = StudentProfileRepository.getPublicStudentProfile("u1", "Priya Patel")
        assertNotNull(peer)
        assertEquals("Priya Patel", peer?.fullName)
        assertEquals("", peer?.email)
    }

    @Test
    fun testGetPublicStudentProfile_unknownStudentReturnsNull() {
        val unknown = StudentProfileRepository.getPublicStudentProfile("non_existent_uid_123", "Unknown Student Name XYZ")
        assertNull("Non-existent student ID should return null instead of a fabricated profile", unknown)
    }

    @Test
    fun testGetCurrentUserItems_andAddNewItem() {
        val initialItems = StudentProfileRepository.getCurrentUserItems()
        val initialCount = initialItems.size

        val newItem = CampusItem(
            id = "c_user_test_" + System.currentTimeMillis(),
            title = "Test Digital Multimeter",
            description = "Digital multimeter for electrical physics practicals",
            category = "LAB",
            priceLabel = "FREE",
            isFree = true,
            pickupSpot = "Science Block",
            ownerName = "Harsh Mistry",
            ownerUid = "user_current"
        )

        StudentProfileRepository.addCurrentUserItem(newItem)
        val updatedItems = StudentProfileRepository.getCurrentUserItems()
        assertEquals(initialCount + 1, updatedItems.size)
        assertTrue(updatedItems.any { it.id == newItem.id })
    }

    @Test
    fun testGetAvailableItemsForStudent() {
        val currentItems = StudentProfileRepository.getAvailableItemsForStudent("user_current", "Harsh Mistry")
        assertNotNull(currentItems)
        assertTrue(currentItems.isNotEmpty())

        val peerItems = StudentProfileRepository.getAvailableItemsForStudent("u1", "Priya Patel")
        assertNotNull(peerItems)
    }

    @Test
    fun testProfileChangeListener() {
        var receivedProfile: StudentProfile? = null
        val listener: (StudentProfile) -> Unit = { receivedProfile = it }
        
        StudentProfileRepository.addProfileChangeListener(listener)
        // Verify registration
        StudentProfileRepository.removeProfileChangeListener(listener)
    }

    @Test
    fun testClearSession_clearsUserDataAndItems() {
        // Reset to clean test state
        StudentProfileRepository.resetToMockDefaults()
        val beforeClear = StudentProfileRepository.getCurrentUserProfile()
        assertTrue(beforeClear.fullName.isNotBlank())
        assertTrue(StudentProfileRepository.getCurrentUserItems().isNotEmpty())

        // Clear session
        StudentProfileRepository.clearSession(null)
        val afterClear = StudentProfileRepository.getCurrentUserProfile()
        assertEquals("", afterClear.email)
        assertTrue(StudentProfileRepository.getCurrentUserItems().isEmpty())

        // Restore mock defaults so subsequent tests pass cleanly
        StudentProfileRepository.resetToMockDefaults()
    }

    @Test
    fun testAvatarFilenameScoping_nullOrEmptyReturnsNull() {
        assertNull(com.borrowbuddy.app.util.AvatarHelper.resolveAvatarFileName(null))
        assertNull(com.borrowbuddy.app.util.AvatarHelper.resolveAvatarFileName(""))
        assertNull(com.borrowbuddy.app.util.AvatarHelper.resolveAvatarFileName("   "))
        
        assertEquals("profile_avatar_uid_student_a.jpg", com.borrowbuddy.app.util.AvatarHelper.resolveAvatarFileName("uid_student_a"))
        assertEquals("profile_avatar_uid_student_b.jpg", com.borrowbuddy.app.util.AvatarHelper.resolveAvatarFileName("uid_student_b"))
    }

    @Test
    fun testAvatarAccountIsolation_accountBCannotAccessAccountA() {
        val fileA = com.borrowbuddy.app.util.AvatarHelper.resolveAvatarFileName("account_a_123")
        val fileB = com.borrowbuddy.app.util.AvatarHelper.resolveAvatarFileName("account_b_456")
        assertNotNull(fileA)
        assertNotNull(fileB)
        assertNotEquals("Account B must not resolve to Account A's avatar filename", fileA, fileB)
    }

    @Test
    fun testClearSession_preservesPhotoOnDiskAndClearsInMemoryRef() {
        StudentProfileRepository.resetToMockDefaults()
        StudentProfileRepository.initLocalPhoto(null, "uid_dummy_test")
        
        // Calling clearSession must reset in-memory photoUri to empty
        StudentProfileRepository.clearSession(null)
        val profileAfter = StudentProfileRepository.getCurrentUserProfile()
        assertEquals("", profileAfter.photoUri)

        // Restore defaults
        StudentProfileRepository.resetToMockDefaults()
    }

    @Test
    fun testUpdateCurrentUserProfile_localDevicePathPreservedInMemory() {
        StudentProfileRepository.resetToMockDefaults()
        
        var changeNotified = false
        val listener: (StudentProfile) -> Unit = { changeNotified = true }
        StudentProfileRepository.addProfileChangeListener(listener)

        val localDevicePath = "/data/user/0/com.borrowbuddy.app/files/profile_photos/profile_avatar_user_test.jpg"
        
        StudentProfileRepository.updateCurrentUserProfile(
            name = "Test Student",
            college = "Gujarat University • Campus South",
            department = "Computer Science",
            yearSemester = "2nd Semester",
            bio = "Loving Kotlin and Firebase!",
            photoUri = localDevicePath
        )

        val updated = StudentProfileRepository.getCurrentUserProfile()
        assertEquals("Test Student", updated.fullName)
        assertEquals("Gujarat University • Campus South", updated.college)
        assertEquals("Computer Science", updated.department)
        assertEquals("2nd Semester", updated.yearSemester)
        assertEquals("Loving Kotlin and Firebase!", updated.bio)
        assertEquals(localDevicePath, updated.photoUri)
        assertTrue("Listener should have been notified of profile changes", changeNotified)

        StudentProfileRepository.removeProfileChangeListener(listener)
        StudentProfileRepository.resetToMockDefaults()
    }

    @Test
    fun testAvatarRemoval_setsEmptyPhotoUriAndNotifies() {
        StudentProfileRepository.resetToMockDefaults()
        
        StudentProfileRepository.updateCurrentUserProfile(
            name = "Test Student",
            college = "Gujarat University • Campus North",
            department = "IMSc.IT",
            yearSemester = "4th Semester",
            bio = "Bio",
            photoUri = ""
        )

        val updated = StudentProfileRepository.getCurrentUserProfile()
        assertEquals("", updated.photoUri)

        StudentProfileRepository.resetToMockDefaults()
    }

    @Test
    fun testAvatarHelper_initialsExtraction() {
        assertEquals("HM", com.borrowbuddy.app.util.AvatarHelper.getInitials("Harsh Mistry"))
        assertEquals("PP", com.borrowbuddy.app.util.AvatarHelper.getInitials("Priya Patel"))
        assertEquals("A", com.borrowbuddy.app.util.AvatarHelper.getInitials("Aarav"))
        assertEquals("HM", com.borrowbuddy.app.util.AvatarHelper.getInitials(""))
        assertEquals("HM", com.borrowbuddy.app.util.AvatarHelper.getInitials("   "))
    }

    @Test
    fun testUpdateCurrentUserProfile_cloudinaryHttpsUrlPreserved() {
        StudentProfileRepository.resetToMockDefaults()
        val cloudUrl = "https://res.cloudinary.com/t2nvzeyq/image/upload/v12345/borrowbuddy/profiles/profile_test.jpg"

        var changeNotified = false
        val listener: (StudentProfile) -> Unit = { changeNotified = true }
        StudentProfileRepository.addProfileChangeListener(listener)

        StudentProfileRepository.updateCurrentUserProfile(
            name = "Harsh Mistry",
            college = "Gujarat University • Campus North",
            department = "IMSc.IT",
            yearSemester = "4th Semester",
            bio = "Cloudinary integrated bio",
            photoUri = cloudUrl
        )

        val updated = StudentProfileRepository.getCurrentUserProfile()
        assertEquals(cloudUrl, updated.photoUri)
        assertTrue("Profile listener should be notified of Cloudinary URL update", changeNotified)

        StudentProfileRepository.removeProfileChangeListener(listener)
        StudentProfileRepository.resetToMockDefaults()
    }

    @Test
    fun testInitLocalPhoto_doesNotOverwriteExistingCloudinaryUrl() {
        StudentProfileRepository.resetToMockDefaults()
        val cloudUrl = "https://res.cloudinary.com/t2nvzeyq/image/upload/v9999/borrowbuddy/profiles/avatar.jpg"
        StudentProfileRepository.updateCurrentUserProfile(
            name = "Harsh Mistry",
            college = "Gujarat University • Campus North",
            department = "IMSc.IT",
            yearSemester = "4th Semester",
            bio = "Bio",
            photoUri = cloudUrl
        )

        // When initLocalPhoto is invoked, it must not overwrite the active Cloudinary HTTPS photoUri
        StudentProfileRepository.initLocalPhoto(null, "uid_dummy_test")
        val afterInit = StudentProfileRepository.getCurrentUserProfile()
        assertEquals("Cloudinary HTTPS photoUri must be preserved by initLocalPhoto", cloudUrl, afterInit.photoUri)

        StudentProfileRepository.resetToMockDefaults()
    }

    @Test
    fun testClearSession_clearsCloudinaryPhotoUriAndAccountIsolation() {
        StudentProfileRepository.resetToMockDefaults()
        val cloudUrlA = "https://res.cloudinary.com/t2nvzeyq/image/upload/v111/borrowbuddy/profiles/account_a.jpg"
        StudentProfileRepository.updateCurrentUserProfile(
            name = "Student A",
            college = "Gujarat University • Campus North",
            department = "IMSc.IT",
            yearSemester = "4th Semester",
            bio = "Account A",
            photoUri = cloudUrlA
        )
        assertEquals(cloudUrlA, StudentProfileRepository.getCurrentUserProfile().photoUri)

        // Clear session on logout
        StudentProfileRepository.clearSession(null)
        val afterLogout = StudentProfileRepository.getCurrentUserProfile()
        assertEquals("photoUri must be cleared on logout", "", afterLogout.photoUri)

        // New session for Account B
        val cloudUrlB = "https://res.cloudinary.com/t2nvzeyq/image/upload/v222/borrowbuddy/profiles/account_b.jpg"
        StudentProfileRepository.updateCurrentUserProfile(
            name = "Student B",
            college = "Gujarat University • Campus North",
            department = "IMSc.IT",
            yearSemester = "2nd Semester",
            bio = "Account B",
            photoUri = cloudUrlB
        )
        val profileB = StudentProfileRepository.getCurrentUserProfile()
        assertEquals("Account B must have its own Cloudinary photoUri", cloudUrlB, profileB.photoUri)
        assertNotEquals("Account B must not share Account A's photo URL", cloudUrlA, profileB.photoUri)

        StudentProfileRepository.resetToMockDefaults()
    }

    @Test
    fun testPhotoRemoval_emptyPhotoUriPreservesOtherFields() {
        StudentProfileRepository.resetToMockDefaults()
        val originalUrl = "https://res.cloudinary.com/t2nvzeyq/image/upload/v1234/borrowbuddy/profiles/avatar.jpg"
        
        // Initial state with photo
        StudentProfileRepository.updateCurrentUserProfile(
            name = "Harsh Mistry",
            college = "Gujarat University • Campus North",
            department = "IMSc.IT",
            yearSemester = "4th Semester",
            bio = "Active student",
            photoUri = originalUrl
        )
        assertEquals(originalUrl, StudentProfileRepository.getCurrentUserProfile().photoUri)

        // Photo removal
        var changeNotified = false
        val listener: (StudentProfile) -> Unit = { changeNotified = true }
        StudentProfileRepository.addProfileChangeListener(listener)

        StudentProfileRepository.updateCurrentUserProfile(
            name = "Harsh Mistry",
            college = "Gujarat University • Campus North",
            department = "IMSc.IT",
            yearSemester = "4th Semester",
            bio = "Active student",
            photoUri = ""
        )

        val updated = StudentProfileRepository.getCurrentUserProfile()
        assertEquals("photoUri must be cleared upon removal", "", updated.photoUri)
        assertEquals("Full name must be preserved", "Harsh Mistry", updated.fullName)
        assertEquals("College must be preserved", "Gujarat University • Campus North", updated.college)
        assertEquals("Department must be preserved", "IMSc.IT", updated.department)
        assertEquals("Year/Semester must be preserved", "4th Semester", updated.yearSemester)
        assertEquals("Bio must be preserved", "Active student", updated.bio)
        assertTrue("Listener must be notified of photo removal", changeNotified)

        StudentProfileRepository.removeProfileChangeListener(listener)
        StudentProfileRepository.resetToMockDefaults()
    }

    @Test
    fun testAvatarFilenameResolution_emptyOrWhitespaceOnlyReturnsNull() {
        assertNull(com.borrowbuddy.app.util.AvatarHelper.resolveAvatarFileName(null))
        assertNull(com.borrowbuddy.app.util.AvatarHelper.resolveAvatarFileName(""))
        assertNull(com.borrowbuddy.app.util.AvatarHelper.resolveAvatarFileName(" "))
        assertNull(com.borrowbuddy.app.util.AvatarHelper.resolveAvatarFileName("\t\n "))
        assertEquals("profile_avatar_uid_123.jpg", com.borrowbuddy.app.util.AvatarHelper.resolveAvatarFileName("  uid_123  "))
    }

    // =========================================================================
    // Profile Sync Coalescing, Loop Prevention & Session Isolation Tests
    // =========================================================================

    private class FakeProfileSyncBackend(
        var currentUid: String? = null,
        var deferCallbacks: Boolean = false
    ) : StudentProfileRepository.ProfileSyncBackend {

        var userDocFetchCount = 0
        var publicDocFetchCount = 0
        var itemsFetchCount = 0

        var userDocToReturn: StudentProfileRepository.SyncUserDocument? =
            StudentProfileRepository.SyncUserDocument(email = "student@campus.edu", name = "Campus Student")
        var publicDocToReturn: StudentProfileRepository.SyncPublicProfileDocument =
            StudentProfileRepository.SyncPublicProfileDocument(
                exists = true,
                fullName = "Campus Student",
                college = "Gujarat University",
                department = "IMSc.IT",
                yearSemester = "4th Semester",
                bio = "Synced bio",
                photoUri = ""
            )
        var itemsToReturn: List<CampusItem> = emptyList()
        var failItemsFetch: Boolean = false

        private val pendingCallbacks = mutableListOf<() -> Unit>()

        override fun getActiveUid(): String? = currentUid

        override fun fetchUserDoc(
            uid: String,
            onSuccess: (StudentProfileRepository.SyncUserDocument?) -> Unit,
            onFailure: () -> Unit
        ) {
            userDocFetchCount++
            val action = { onSuccess(userDocToReturn) }
            if (deferCallbacks) pendingCallbacks.add(action) else action()
        }

        override fun fetchPublicProfileDoc(
            uid: String,
            onSuccess: (StudentProfileRepository.SyncPublicProfileDocument) -> Unit,
            onFailure: () -> Unit
        ) {
            publicDocFetchCount++
            val action = { onSuccess(publicDocToReturn) }
            if (deferCallbacks) pendingCallbacks.add(action) else action()
        }

        override fun saveMigratedPublicProfile(uid: String, data: Map<String, Any>) = Unit

        override fun fetchOwnedItems(
            uid: String,
            onSuccess: (List<CampusItem>) -> Unit,
            onFailure: () -> Unit
        ) {
            itemsFetchCount++
            val action = {
                if (failItemsFetch) onFailure() else onSuccess(itemsToReturn)
            }
            if (deferCallbacks) pendingCallbacks.add(action) else action()
        }

        fun flushAll() {
            while (pendingCallbacks.isNotEmpty()) {
                val next = pendingCallbacks.removeAt(0)
                next()
            }
        }
    }

    @Test
    fun testSyncCoalescing_simultaneousRequestsForSameUidRunOnce() {
        StudentProfileRepository.clearSession(null)
        val backend = FakeProfileSyncBackend(currentUid = "uid_sync_1", deferCallbacks = true)
        var listenerCalls = 0
        val listener: (StudentProfile) -> Unit = { listenerCalls++ }
        StudentProfileRepository.addProfileChangeListener(listener)

        try {
            // Two simultaneous sync requests for the same UID (e.g., MainActivity + ProfileFragment.onStart)
            StudentProfileRepository.syncAccountForTesting("uid_sync_1", "a@campus.edu", "Student A", false, backend)
            assertTrue(StudentProfileRepository.isSyncInFlightForTesting("uid_sync_1"))

            StudentProfileRepository.syncAccountForTesting("uid_sync_1", "a@campus.edu", "Student A", false, backend)
            StudentProfileRepository.syncAccountForTesting("uid_sync_1", "a@campus.edu", "Student A", true, backend)

            assertEquals("Simultaneous syncs for same UID must coalesce into 1 user fetch", 1, backend.userDocFetchCount)
            assertEquals("Simultaneous syncs for same UID must coalesce into 1 items fetch", 1, backend.itemsFetchCount)

            backend.flushAll()

            assertFalse(StudentProfileRepository.isSyncInFlightForTesting("uid_sync_1"))
            assertTrue(StudentProfileRepository.hasCompletedSyncForTesting("uid_sync_1"))
            assertEquals(1, backend.publicDocFetchCount)
            assertEquals("Changed profile with empty items should notify once", 1, listenerCalls)
        } finally {
            StudentProfileRepository.removeProfileChangeListener(listener)
            StudentProfileRepository.resetToMockDefaults()
        }
    }

    @Test
    fun testProfileChangeListener_doesNotTriggerSyncLoopAndCoalescesReentrantSync() {
        StudentProfileRepository.clearSession(null)
        val backend = FakeProfileSyncBackend(currentUid = "uid_loop_1", deferCallbacks = false)
        backend.itemsToReturn = listOf(
            CampusItem(id = "item_1", title = "Calculator", ownerUid = "uid_loop_1")
        )

        var notificationsReceived = 0
        val reentrantListener: (StudentProfile) -> Unit = {
            notificationsReceived++
            // Even if a listener mistakenly triggers a non-forced sync, it must not loop
            StudentProfileRepository.syncAccountForTesting("uid_loop_1", "", "", false, backend)
        }
        StudentProfileRepository.addProfileChangeListener(reentrantListener)

        try {
            StudentProfileRepository.syncAccountForTesting("uid_loop_1", "u@campus.edu", "Student Loop", false, backend)

            assertEquals("Backend must only be queried once despite re-entrant listener", 1, backend.userDocFetchCount)
            assertEquals("Backend must only be queried once despite re-entrant listener", 1, backend.publicDocFetchCount)
            assertEquals("Backend must only be queried once despite re-entrant listener", 1, backend.itemsFetchCount)
            assertEquals("Expected 2 notifications (profile + items), with no feedback loop", 2, notificationsReceived)
        } finally {
            StudentProfileRepository.removeProfileChangeListener(reentrantListener)
            StudentProfileRepository.resetToMockDefaults()
        }
    }

    @Test
    fun testSyncCoalescing_failedSyncCanRetryAndForceRefreshUpdates() {
        StudentProfileRepository.clearSession(null)
        val backend = FakeProfileSyncBackend(currentUid = "uid_retry_1", deferCallbacks = false)
        backend.failItemsFetch = true

        try {
            // First sync fails on items -> must NOT mark sync completed so retry is allowed
            StudentProfileRepository.syncAccountForTesting("uid_retry_1", "r@campus.edu", "Retry User", false, backend)
            assertFalse(StudentProfileRepository.isSyncInFlightForTesting("uid_retry_1"))
            assertFalse(StudentProfileRepository.hasCompletedSyncForTesting("uid_retry_1"))
            assertEquals(1, backend.itemsFetchCount)

            // Second attempt succeeds
            backend.failItemsFetch = false
            backend.itemsToReturn = listOf(CampusItem(id = "retry_item", title = "Notes", ownerUid = "uid_retry_1"))
            StudentProfileRepository.syncAccountForTesting("uid_retry_1", "r@campus.edu", "Retry User", false, backend)
            assertTrue(StudentProfileRepository.hasCompletedSyncForTesting("uid_retry_1"))
            assertEquals(2, backend.itemsFetchCount)
            assertEquals(1, StudentProfileRepository.getCurrentUserItems().size)

            // Non-forced repeat in same session is skipped
            StudentProfileRepository.syncAccountForTesting("uid_retry_1", "r@campus.edu", "Retry User", false, backend)
            assertEquals(2, backend.itemsFetchCount)

            // Explicit forceRefresh performs a fresh sync
            backend.itemsToReturn = listOf(
                CampusItem(id = "retry_item", title = "Notes", ownerUid = "uid_retry_1"),
                CampusItem(id = "retry_item_2", title = "Tripod", ownerUid = "uid_retry_1")
            )
            StudentProfileRepository.syncAccountForTesting("uid_retry_1", "r@campus.edu", "Retry User", true, backend)
            assertEquals(3, backend.itemsFetchCount)
            assertEquals(2, StudentProfileRepository.getCurrentUserItems().size)
        } finally {
            StudentProfileRepository.resetToMockDefaults()
        }
    }

    @Test
    fun testProfileEditsAndListingUpdates_stillNotifyListenersAfterLoopFix() {
        StudentProfileRepository.clearSession(null)
        val backend = FakeProfileSyncBackend(currentUid = "uid_edit_1", deferCallbacks = false)
        StudentProfileRepository.syncAccountForTesting("uid_edit_1", "e@campus.edu", "Original Name", false, backend)

        var latestProfile: StudentProfile? = null
        var notifyCount = 0
        val listener: (StudentProfile) -> Unit = { profile ->
            notifyCount++
            latestProfile = profile
        }
        StudentProfileRepository.addProfileChangeListener(listener)

        try {
            // Legitimate profile edit (offline/guest fallback path notifies immediately)
            StudentProfileRepository.updateCurrentUserProfile(
                name = "Updated Name",
                college = "Gujarat University • Campus North",
                department = "IMSc.IT",
                yearSemester = "6th Semester",
                bio = "Updated bio",
                photoUri = ""
            )
            assertEquals(1, notifyCount)
            assertEquals("Updated Name", latestProfile?.fullName)
            assertEquals("Updated Name", StudentProfileRepository.getCurrentUserProfile().fullName)

            // Legitimate listing addition notifies listeners
            StudentProfileRepository.addCurrentUserItem(
                CampusItem(id = "new_listing_1", title = "Lab Coat", ownerUid = "uid_edit_1")
            )
            assertEquals(2, notifyCount)
            assertEquals(1, StudentProfileRepository.getCurrentUserItems().size)
            assertEquals("new_listing_1", StudentProfileRepository.getCurrentUserItems()[0].id)
        } finally {
            StudentProfileRepository.removeProfileChangeListener(listener)
            StudentProfileRepository.resetToMockDefaults()
        }
    }

    @Test
    fun testAccountSwitchAndLogout_discardStaleInFlightCallbacks() {
        StudentProfileRepository.clearSession(null)
        val backendA = FakeProfileSyncBackend(currentUid = "uid_account_a", deferCallbacks = true).apply {
            publicDocToReturn = StudentProfileRepository.SyncPublicProfileDocument(
                exists = true,
                fullName = "Student A",
                bio = "Account A Bio"
            )
            itemsToReturn = listOf(CampusItem(id = "item_a", title = "Item A", ownerUid = "uid_account_a"))
        }

        try {
            // Start sync for Account A, leave callbacks pending
            StudentProfileRepository.syncAccountForTesting("uid_account_a", "a@campus.edu", "Student A", false, backendA)
            assertTrue(StudentProfileRepository.isSyncInFlightForTesting("uid_account_a"))

            // Logout clears session & advances syncGeneration
            backendA.currentUid = null
            StudentProfileRepository.clearSession(null)
            assertFalse(StudentProfileRepository.isSyncInFlightForTesting("uid_account_a"))
            assertTrue(StudentProfileRepository.getCurrentUserItems().isEmpty())

            // Stale Account A callbacks arrive late after logout -> must be discarded
            backendA.flushAll()
            assertEquals("", StudentProfileRepository.getCurrentUserProfile().email)
            assertTrue("Stale items from Account A must not repopulate after logout", StudentProfileRepository.getCurrentUserItems().isEmpty())
            assertFalse(StudentProfileRepository.hasCompletedSyncForTesting("uid_account_a"))

            // Now switch to Account B while another Account A request is mid-flight
            val backendA2 = FakeProfileSyncBackend(currentUid = "uid_account_a", deferCallbacks = true).apply {
                publicDocToReturn = StudentProfileRepository.SyncPublicProfileDocument(exists = true, fullName = "Stale A")
                itemsToReturn = listOf(CampusItem(id = "stale_item_a", title = "Stale A Item", ownerUid = "uid_account_a"))
            }
            StudentProfileRepository.syncAccountForTesting("uid_account_a", "a@campus.edu", "Student A", false, backendA2)

            val backendB = FakeProfileSyncBackend(currentUid = "uid_account_b", deferCallbacks = false).apply {
                userDocToReturn = StudentProfileRepository.SyncUserDocument(email = "b@campus.edu", name = "Student B")
                publicDocToReturn = StudentProfileRepository.SyncPublicProfileDocument(exists = true, fullName = "Student B", bio = "Account B Bio")
                itemsToReturn = listOf(CampusItem(id = "item_b", title = "Item B", ownerUid = "uid_account_b"))
            }
            StudentProfileRepository.syncAccountForTesting("uid_account_b", "b@campus.edu", "Student B", false, backendB)

            // Flush stale Account A callbacks after Account B already synced
            backendA2.flushAll()

            val current = StudentProfileRepository.getCurrentUserProfile()
            assertEquals("uid_account_b", current.id)
            assertEquals("Student B", current.fullName)
            assertEquals("b@campus.edu", current.email)
            val items = StudentProfileRepository.getCurrentUserItems()
            assertEquals(1, items.size)
            assertEquals("item_b", items[0].id)
        } finally {
            StudentProfileRepository.resetToMockDefaults()
        }
    }

    @Test
    fun testParallelSync_migrationWaitsForUserDocWhenPublicProfileMissing() {
        StudentProfileRepository.clearSession(null)
        var migratedData: Map<String, Any>? = null
        val reverseOrderBackend = object : StudentProfileRepository.ProfileSyncBackend {
            var userCb: ((StudentProfileRepository.SyncUserDocument?) -> Unit)? = null
            var pubCb: ((StudentProfileRepository.SyncPublicProfileDocument) -> Unit)? = null

            override fun getActiveUid(): String = "uid_mig_1"

            override fun fetchUserDoc(
                uid: String,
                onSuccess: (StudentProfileRepository.SyncUserDocument?) -> Unit,
                onFailure: () -> Unit
            ) {
                userCb = onSuccess
            }

            override fun fetchPublicProfileDoc(
                uid: String,
                onSuccess: (StudentProfileRepository.SyncPublicProfileDocument) -> Unit,
                onFailure: () -> Unit
            ) {
                pubCb = onSuccess
            }

            override fun saveMigratedPublicProfile(uid: String, data: Map<String, Any>) {
                migratedData = data
            }

            override fun fetchOwnedItems(
                uid: String,
                onSuccess: (List<CampusItem>) -> Unit,
                onFailure: () -> Unit
            ) {
                onSuccess(emptyList())
            }
        }

        try {
            StudentProfileRepository.syncAccountForTesting("uid_mig_1", "m@campus.edu", "Fallback Name", false, reverseOrderBackend)

            // public_profiles returns first (missing) -> should wait for users/{uid} before migrating
            reverseOrderBackend.pubCb?.invoke(StudentProfileRepository.SyncPublicProfileDocument(exists = false))
            assertNull("Migration should wait until users/{uid} completes", migratedData)

            // users/{uid} returns -> migration executes with userDoc fields
            reverseOrderBackend.userCb?.invoke(
                StudentProfileRepository.SyncUserDocument(
                    email = "m@campus.edu",
                    name = "Migrated Student",
                    college = "Gujarat University • Campus North",
                    department = "IMSc.IT",
                    yearSemester = "6th Semester",
                    bio = "Migrated bio"
                )
            )
            assertNotNull("Migration should run once both docs settle", migratedData)
            assertEquals("Migrated Student", migratedData?.get("fullName"))
            assertEquals("Migrated Student", StudentProfileRepository.getCurrentUserProfileFast().fullName)
            assertEquals("6th Semester", StudentProfileRepository.getCurrentUserProfileFast().yearSemester)
            assertTrue(StudentProfileRepository.hasCompletedSyncForTesting("uid_mig_1"))
        } finally {
            StudentProfileRepository.resetToMockDefaults()
        }
    }

    @Test
    fun testAvatarHelper_computeScaledDimensionsPreservesAspectRatio() {
        // Landscape photo larger than 800px
        val (w1, h1) = com.borrowbuddy.app.util.AvatarHelper.computeScaledDimensions(4000, 3000, 800)
        assertEquals(800, w1)
        assertEquals(600, h1)

        // Portrait photo larger than 800px
        val (w2, h2) = com.borrowbuddy.app.util.AvatarHelper.computeScaledDimensions(2000, 4000, 800)
        assertEquals(400, w2)
        assertEquals(800, h2)

        // Already within bounds
        val (w3, h3) = com.borrowbuddy.app.util.AvatarHelper.computeScaledDimensions(500, 400, 800)
        assertEquals(500, w3)
        assertEquals(400, h3)

        // Invalid dimensions clamped safely
        val (w4, h4) = com.borrowbuddy.app.util.AvatarHelper.computeScaledDimensions(0, -10, 800)
        assertEquals(1, w4)
        assertEquals(1, h4)
    }

    @Test
    fun testBuildPublicProfileUpdateMap_omitsVerificationAndPrivateFields() {
        val updates = StudentProfileRepository.buildPublicProfileUpdateMap(
            uid = "uid_verified_1",
            fullName = "Priya Patel",
            college = "Gujarat University • Campus North",
            department = "IMSc.IT",
            yearSemester = "4th Semester",
            bio = "Updated bio",
            firestorePhotoUrl = "https://res.cloudinary.com/t2nvzeyq/image/upload/v1/avatar.jpg"
        )

        assertFalse("Update payload must NOT include isVerifiedCampusStudent", updates.containsKey("isVerifiedCampusStudent"))
        assertFalse(updates.containsKey("email"))
        assertFalse(updates.containsKey("accountStatus"))
        assertFalse(updates.containsKey("password"))
        assertEquals("uid_verified_1", updates["uid"])
        assertEquals("Priya Patel", updates["fullName"])
        assertEquals("Updated bio", updates["bio"])
    }

    @Test
    fun testUpdateCurrentUserProfile_preservesExistingVerificationStatus() {
        StudentProfileRepository.clearSession(null)
        val syncBackend = FakeProfileSyncBackend(currentUid = "uid_verified_2").apply {
            publicDocToReturn = StudentProfileRepository.SyncPublicProfileDocument(
                exists = true,
                fullName = "Verified Student",
                college = "Gujarat University",
                department = "IMSc.IT",
                yearSemester = "4th Semester",
                bio = "Original bio",
                photoUri = "",
                isVerifiedCampusStudent = true
            )
        }
        StudentProfileRepository.syncAccountForTesting(
            uid = "uid_verified_2",
            authEmail = "verified@campus.edu",
            backend = syncBackend
        )
        assertTrue(StudentProfileRepository.getCurrentUserProfile().isVerifiedCampusStudent)

        var capturedPublicUpdates: Map<String, Any>? = null
        val updateBackend = object : StudentProfileRepository.ProfileUpdateBackend {
            override fun getActiveUid(): String = "uid_verified_2"
            override fun commitProfileUpdate(
                uid: String,
                publicUpdates: Map<String, Any>,
                userUpdates: Map<String, Any>,
                onSuccess: () -> Unit,
                onFailure: () -> Unit
            ) {
                capturedPublicUpdates = publicUpdates
                onSuccess()
            }
        }

        var saveSuccess = false
        StudentProfileRepository.updateCurrentUserProfileForTesting(
            name = "Verified Student Edited",
            college = "Gujarat University • Campus North",
            department = "IMSc.IT",
            yearSemester = "5th Semester",
            bio = "Edited bio",
            photoUri = "",
            backend = updateBackend
        ) { saveSuccess = it }

        assertTrue(saveSuccess)
        assertNotNull(capturedPublicUpdates)
        assertFalse(
            "Firestore update must not write isVerifiedCampusStudent",
            capturedPublicUpdates!!.containsKey("isVerifiedCampusStudent")
        )
        assertTrue(
            "In-memory verification status must be preserved after profile edit",
            StudentProfileRepository.getCurrentUserProfile().isVerifiedCampusStudent
        )
        assertTrue(
            "Public profile preview for self must preserve verification status",
            StudentProfileRepository.getPublicStudentProfile("user_current", null)?.isVerifiedCampusStudent == true
        )

        StudentProfileRepository.resetToMockDefaults()
    }

    @Test
    fun testMigratedProfile_initializesVerificationToFalse() {
        StudentProfileRepository.clearSession(null)
        var savedMigratedData: Map<String, Any>? = null
        val syncBackend = object : StudentProfileRepository.ProfileSyncBackend {
            override fun getActiveUid(): String = "uid_new_1"
            override fun fetchUserDoc(
                uid: String,
                onSuccess: (StudentProfileRepository.SyncUserDocument?) -> Unit,
                onFailure: () -> Unit
            ) = onSuccess(StudentProfileRepository.SyncUserDocument(email = "new@campus.edu", name = "New Student"))

            override fun fetchPublicProfileDoc(
                uid: String,
                onSuccess: (StudentProfileRepository.SyncPublicProfileDocument) -> Unit,
                onFailure: () -> Unit
            ) = onSuccess(StudentProfileRepository.SyncPublicProfileDocument(exists = false))

            override fun saveMigratedPublicProfile(uid: String, data: Map<String, Any>) {
                savedMigratedData = data
            }

            override fun fetchOwnedItems(
                uid: String,
                onSuccess: (List<CampusItem>) -> Unit,
                onFailure: () -> Unit
            ) = onSuccess(emptyList())
        }

        StudentProfileRepository.syncAccountForTesting("uid_new_1", authEmail = "new@campus.edu", backend = syncBackend)

        assertNotNull(savedMigratedData)
        assertEquals(false, savedMigratedData?.get("isVerifiedCampusStudent"))
        assertFalse(StudentProfileRepository.getCurrentUserProfile().isVerifiedCampusStudent)

        StudentProfileRepository.resetToMockDefaults()
    }
}
