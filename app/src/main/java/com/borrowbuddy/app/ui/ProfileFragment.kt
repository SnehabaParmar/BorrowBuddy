package com.borrowbuddy.app.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.borrowbuddy.app.ActivityHistoryActivity
import com.borrowbuddy.app.AppPreferencesActivity
import com.borrowbuddy.app.ListItemActivity
import com.borrowbuddy.app.MainActivity
import com.borrowbuddy.app.MyListingsActivity
import com.borrowbuddy.app.NotificationsActivity
import com.borrowbuddy.app.PrivacySecurityActivity
import com.borrowbuddy.app.R
import com.borrowbuddy.app.StudentProfileActivity
import com.borrowbuddy.app.WelcomeActivity
import com.borrowbuddy.app.adapter.MyListingsAdapter
import com.borrowbuddy.app.databinding.FragmentProfileBinding
import com.borrowbuddy.app.databinding.ItemProfileActivityBinding
import com.borrowbuddy.app.databinding.ItemProfileListingBinding
import com.borrowbuddy.app.model.ExchangeItem
import com.borrowbuddy.app.model.ExchangeRepository
import com.borrowbuddy.app.model.ExchangeStatus
import com.borrowbuddy.app.model.ExchangeType
import com.borrowbuddy.app.model.ItemRepository
import com.borrowbuddy.app.model.NotificationRepository
import com.borrowbuddy.app.model.OwnerListingBadgeStatus
import com.borrowbuddy.app.model.StudentProfile
import com.borrowbuddy.app.model.StudentProfileRepository
import com.borrowbuddy.app.util.ActivityHelper
import com.borrowbuddy.app.util.ItemPhotoHelper
import com.bumptech.glide.Glide
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.firebase.auth.FirebaseAuth

class ProfileFragment : Fragment() {

    private var _binding: FragmentProfileBinding? = null
    private val binding get() = _binding!!

    private val auth by lazy { FirebaseAuth.getInstance() }

    private var renderedAvatarKey: String? = null
    private var renderedProfileSignature: ProfileRenderSignature? = null
    private var renderedListingsSignature: List<ListingRenderSignature>? = null
    private var renderedActivitySignature: List<ActivityRenderSignature>? = null

    private data class ProfileRenderSignature(
        val fullName: String,
        val email: String,
        val department: String,
        val yearSemester: String,
        val college: String,
        val bio: String
    )

    private data class ListingRenderSignature(
        val id: String,
        val title: String,
        val category: String,
        val priceLabel: String,
        val badgeStatus: OwnerListingBadgeStatus,
        val isAvailable: Boolean,
        val primaryImageUrl: String,
        val drawableRes: Int
    )

    private data class ActivityRenderSignature(
        val id: String,
        val status: ExchangeStatus,
        val date: String,
        val imageUri: String,
        val drawableRes: Int
    )

    private val profileChangeListener: (StudentProfile) -> Unit = {
        val mainLooper = android.os.Looper.getMainLooper()
        if (android.os.Looper.myLooper() == mainLooper) {
            if (_binding != null && isAdded) {
                loadProfileData()
                populateMyListings()
            }
        } else {
            activity?.runOnUiThread {
                if (_binding != null && isAdded) {
                    loadProfileData()
                    populateMyListings()
                }
            }
        }
    }

    private val exchangeChangeListener: () -> Unit = {
        activity?.runOnUiThread {
            if (_binding != null && isAdded) {
                populateMyListings()
                populateMyActivity()
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentProfileBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        StudentProfileRepository.addProfileChangeListener(profileChangeListener)
        ExchangeRepository.registerListener(exchangeChangeListener)
        loadProfileData()
        populateMyListings()
        populateMyActivity()
        setupPreferencesAndHelp()
        setupListeners()
    }

    override fun onResume() {
        super.onResume()
        loadProfileData()
        populateMyListings()
        populateMyActivity()
    }

    // =========================================================================
    // SECTION A: Profile Identity Header (Pure UI rendering only)
    // =========================================================================
    private fun loadProfileData() {
        if (_binding == null) return
        val profile = StudentProfileRepository.getCurrentUserProfileFast()
        val user = auth.currentUser
        val email = user?.email?.ifBlank { profile.email } ?: profile.email

        val profileSignature = ProfileRenderSignature(
            fullName = profile.fullName,
            email = email,
            department = profile.department,
            yearSemester = profile.yearSemester,
            college = profile.college,
            bio = profile.bio
        )
        if (profileSignature != renderedProfileSignature) {
            renderedProfileSignature = profileSignature
            binding.tvProfileName.text = profile.fullName
            binding.tvProfileEmail.text = email
            binding.tvProfileDept.text = "${profile.department} • ${profile.yearSemester}"
            binding.tvProfileUniversity.text = profile.college

            if (profile.bio.isNotBlank()) {
                binding.tvProfileBio.visibility = View.VISIBLE
                binding.tvProfileBio.text = "\"${profile.bio}\""
            } else {
                binding.tvProfileBio.visibility = View.GONE
            }
        }

        // Only reload avatar if identity, photo URI, or local avatar presence changed
        val resolvedUid = user?.uid ?: profile.id
        val localAvatarPath = com.borrowbuddy.app.util.AvatarHelper.getLocalProfilePhotoPath(requireContext(), resolvedUid).orEmpty()
        val avatarKey = "$resolvedUid|${profile.photoUri}|$localAvatarPath|${profile.fullName}"
        if (avatarKey != renderedAvatarKey) {
            renderedAvatarKey = avatarKey
            com.borrowbuddy.app.util.AvatarHelper.loadAvatar(
                requireContext(),
                profile.photoUri,
                binding.ivProfileAvatar,
                binding.tvProfileInitials,
                profile.fullName,
                targetSizeDp = 54,
                uid = resolvedUid
            )
        }
    }

    private fun updateInitials(name: String) {
        binding.tvProfileInitials.text = com.borrowbuddy.app.util.AvatarHelper.getInitials(name)
    }

    private fun showEditProfileDialog() {
        val editSheet = EditProfileBottomSheetFragment()
        editSheet.show(childFragmentManager, "EditProfileBottomSheet")
    }

    // =========================================================================
    // SECTION C: My Listings
    // =========================================================================
    private fun populateMyListings() {
        if (_binding == null) return
        val items = StudentProfileRepository.getCurrentUserItems()
        val currentUid = try {
            auth.currentUser?.uid
        } catch (_: Exception) {
            null
        } ?: StudentProfileRepository.getCurrentUserProfileFast().id
        val nowMillis = System.currentTimeMillis()
        val ownerStates = items.map { item ->
            ItemRepository.resolveOwnerListingUiState(
                item = item,
                currentUid = currentUid,
                nowMillis = nowMillis
            )
        }
        val signature = items.mapIndexed { index, item ->
            ListingRenderSignature(
                id = item.id,
                title = item.title,
                category = item.category,
                priceLabel = item.priceLabel,
                badgeStatus = ownerStates[index].badgeStatus,
                isAvailable = item.isAvailable,
                primaryImageUrl = item.primaryImageUrl,
                drawableRes = item.drawableRes
            )
        }
        if (signature == renderedListingsSignature) {
            return
        }
        renderedListingsSignature = signature

        val container = binding.layoutMyListingsContainer
        clearContainerGlideTargets(container, R.id.ivItemThumb)
        container.removeAllViews()

        if (items.isEmpty()) {
            binding.layoutListingsEmptyState.visibility = View.VISIBLE
            binding.layoutAddListingRow.visibility = View.GONE
            return
        }

        binding.layoutListingsEmptyState.visibility = View.GONE
        binding.layoutAddListingRow.visibility = View.VISIBLE

        val ctx = requireContext()
        val inflater = LayoutInflater.from(ctx)
        val dividerColor = ContextCompat.getColor(ctx, R.color.border_light)

        items.forEachIndexed { index, item ->
            val rowBinding = ItemProfileListingBinding.inflate(inflater, container, false)
            rowBinding.tvItemTitle.text = item.title
            rowBinding.tvItemCategoryAndPrice.text = "${item.category} • ${item.priceLabel}"
            val ownerState = ownerStates[index]
            MyListingsAdapter.applyAvailabilityBadge(
                badgeView = rowBinding.tvItemStatus,
                badgeStatus = ownerState.badgeStatus,
                label = ownerState.badgeLabel
            )

            ItemPhotoHelper.loadItemPhoto(
                context = ctx,
                imageView = rowBinding.ivItemThumb,
                item = item,
                targetSizeDp = 48
            )

            rowBinding.root.setOnClickListener {
                val detailSheet = ItemDetailBottomSheetFragment(item)
                detailSheet.show(childFragmentManager, "ItemDetailFromProfile")
            }

            container.addView(rowBinding.root)

            // Add divider between items
            if (index < items.size - 1) {
                val divider = View(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        1
                    ).apply {
                        setMargins(0, 4, 0, 4)
                    }
                    setBackgroundColor(dividerColor)
                }
                container.addView(divider)
            }
        }
    }

    // =========================================================================
    // SECTION D: My Activity (Recent Activity - Latest 4 Items)
    // =========================================================================
    private fun populateMyActivity() {
        if (_binding == null) return
        val allExchanges = ExchangeRepository.getAll()
        val displayActivities = if (allExchanges.isEmpty()) {
            emptyList()
        } else {
            allExchanges.sortedByDescending {
                ActivityHelper.getActivityTimestampMillis(it)
            }.take(4)
        }

        val activitySignature = displayActivities.map { exchange ->
            ActivityRenderSignature(
                id = exchange.id,
                status = exchange.status,
                date = ActivityHelper.getActivityDate(exchange),
                imageUri = exchange.imageUri,
                drawableRes = exchange.drawableRes
            )
        }
        if (activitySignature == renderedActivitySignature) {
            return
        }
        renderedActivitySignature = activitySignature

        val container = binding.layoutMyActivityContainer
        clearContainerGlideTargets(container, R.id.ivActivityThumb)
        container.removeAllViews()

        if (displayActivities.isEmpty()) {
            binding.btnViewAllActivity.visibility = View.GONE
            binding.layoutActivityEmptyState.visibility = View.VISIBLE
            container.visibility = View.GONE
            return
        }

        binding.btnViewAllActivity.visibility = View.VISIBLE
        binding.layoutActivityEmptyState.visibility = View.GONE
        container.visibility = View.VISIBLE

        val ctx = requireContext()
        val inflater = LayoutInflater.from(ctx)
        val thumbPx = (44 * ctx.resources.displayMetrics.density).toInt().coerceAtLeast(48)

        displayActivities.forEachIndexed { index, exchange ->
            val rowBinding = ItemProfileActivityBinding.inflate(inflater, container, false)

            rowBinding.tvActivityItemTitle.text = exchange.title
            rowBinding.tvActivityDescription.text = ActivityHelper.getActivityDescription(exchange)
            rowBinding.tvActivityDate.text = activitySignature[index].date

            // Thumbnail / Category Icon loaded asynchronously (never sync setImageURI on main thread)
            if (exchange.imageUri.isNotBlank()) {
                rowBinding.ivActivityThumb.visibility = View.VISIBLE
                rowBinding.layoutFallback.visibility = View.GONE
                try {
                    Glide.with(ctx)
                        .load(exchange.imageUri)
                        .override(thumbPx, thumbPx)
                        .placeholder(R.drawable.bg_image_fallback)
                        .error(if (exchange.drawableRes != 0) exchange.drawableRes else R.drawable.bg_image_fallback)
                        .into(rowBinding.ivActivityThumb)
                } catch (_: Exception) {
                    bindActivityFallback(rowBinding, exchange)
                }
            } else {
                bindActivityFallback(rowBinding, exchange)
            }

            // Divider: hide for last displayed activity
            rowBinding.dividerActivity.visibility = if (index == displayActivities.size - 1) View.GONE else View.VISIBLE

            // Click interaction: navigate to Exchanges tab & relevant category
            rowBinding.root.setOnClickListener {
                val isHistory = exchange.status in listOf(
                    ExchangeStatus.COMPLETED,
                    ExchangeStatus.DECLINED,
                    ExchangeStatus.CANCELLED
                )
                val category = if (isHistory) "HISTORY" else "ACTIVE"
                ExchangesFragment.navigateTo(exchange.type, category)
                (activity as? MainActivity)?.navigateToTab(3)
            }

            container.addView(rowBinding.root)
        }
    }

    private fun bindActivityFallback(rowBinding: ItemProfileActivityBinding, exchange: ExchangeItem) {
        if (exchange.drawableRes != 0) {
            rowBinding.ivActivityThumb.setImageResource(exchange.drawableRes)
            rowBinding.ivActivityThumb.visibility = View.VISIBLE
            rowBinding.layoutFallback.visibility = View.GONE
        } else {
            rowBinding.ivActivityThumb.visibility = View.GONE
            rowBinding.layoutFallback.visibility = View.VISIBLE
            rowBinding.ivFallbackIcon.setImageResource(ActivityHelper.getCategoryIcon(exchange.category))
        }
    }

    private fun clearContainerGlideTargets(container: LinearLayout, imageViewId: Int) {
        val ctx = context ?: return
        for (i in 0 until container.childCount) {
            val img = container.getChildAt(i).findViewById<android.widget.ImageView>(imageViewId)
            if (img != null) {
                ItemPhotoHelper.clearGlide(ctx, img)
            }
        }
    }

    // =========================================================================
    // SECTION E & F: Preferences, Support & Help
    // =========================================================================
    private fun setupPreferencesAndHelp() {
        binding.rowPrefNotifications.setOnClickListener {
            val intent = Intent(requireContext(), NotificationsActivity::class.java)
            startActivity(intent)
        }

        binding.rowPrefPrivacy.setOnClickListener {
            val intent = Intent(requireContext(), PrivacySecurityActivity::class.java)
            startActivity(intent)
        }

        binding.rowPrefAppSettings.setOnClickListener {
            val intent = Intent(requireContext(), AppPreferencesActivity::class.java)
            startActivity(intent)
        }

        binding.rowHelpSupport.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("Help & Campus Guidelines")
                .setMessage("BorrowBuddy Campus Rules:\n\n1. Treat peer items with care.\n2. Return items by the agreed return time.\n3. Verify items in person at designated safe campus pickup zones.\n\nNeed support? Contact campus-support@borrowbuddy.app")
                .setPositiveButton("Close", null)
                .show()
        }

        binding.rowAbout.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("About BorrowBuddy")
                .setMessage("BorrowBuddy v1.2.0 (Build 42)\n\nA student-first peer borrowing and lending utility for campus communities.\n\nBuilt with Kotlin, Material 3, and Firebase.")
                .setPositiveButton("OK", null)
                .show()
        }

        binding.rowTerms.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("Terms & Privacy Policy")
                .setMessage("By using BorrowBuddy on campus, you agree to student honor guidelines and peer responsibility for borrowed property.")
                .setPositiveButton("Agree", null)
                .show()
        }
    }

    // =========================================================================
    // User Action Listeners
    // =========================================================================
    private fun setupListeners() {
        // Edit Profile
        binding.btnEditProfile.setOnClickListener {
            showEditProfileDialog()
        }

        // View Public Profile preview
        binding.btnViewPublicProfile.setOnClickListener {
            val profile = StudentProfileRepository.getCurrentUserProfile()
            val targetUid = profile.id.ifBlank { "user_current" }
            StudentProfileActivity.start(requireContext(), targetUid, profile.fullName)
        }

        // View All Listings
        binding.btnViewAllListings.setOnClickListener {
            val intent = Intent(requireContext(), MyListingsActivity::class.java)
            startActivity(intent)
        }

        // View All Activity History
        binding.btnViewAllActivity.setOnClickListener {
            val intent = Intent(requireContext(), ActivityHistoryActivity::class.java)
            startActivity(intent)
        }

        // Quick add new item listing
        binding.layoutAddListingRow.setOnClickListener {
            val intent = Intent(requireContext(), ListItemActivity::class.java)
            startActivity(intent)
        }

        binding.btnEmptyListFirstItem.setOnClickListener {
            val intent = Intent(requireContext(), ListItemActivity::class.java)
            startActivity(intent)
        }

        // Log Out
        binding.btnLogout.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("Sign Out")
                .setMessage("Are you sure you want to sign out of BorrowBuddy?")
                .setPositiveButton("Sign Out") { _, _ ->
                    // 1. Clear user-specific in-memory session caches and state
                    val appContext = requireContext().applicationContext
                    StudentProfileRepository.clearSession(appContext)
                    ItemRepository.clearSession()
                    ExchangeRepository.clearSession()
                    NotificationRepository.clearSession(appContext)

                    // 2. Sign out of Firebase Authentication
                    auth.signOut()
                    Toast.makeText(requireContext(), "Signed out of BorrowBuddy", Toast.LENGTH_SHORT).show()

                    val intent = Intent(requireContext(), WelcomeActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    }
                    startActivity(intent)
                    requireActivity().finish()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    override fun onStart() {
        super.onStart()
        StudentProfileRepository.syncWithFirebase(auth.currentUser)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        StudentProfileRepository.removeProfileChangeListener(profileChangeListener)
        ExchangeRepository.unregisterListener(exchangeChangeListener)
        _binding?.let { b ->
            clearContainerGlideTargets(b.layoutMyListingsContainer, R.id.ivItemThumb)
            clearContainerGlideTargets(b.layoutMyActivityContainer, R.id.ivActivityThumb)
            context?.let { ctx -> ItemPhotoHelper.clearGlide(ctx, b.ivProfileAvatar) }
        }
        renderedAvatarKey = null
        renderedProfileSignature = null
        renderedListingsSignature = null
        renderedActivitySignature = null
        _binding = null
    }
}
