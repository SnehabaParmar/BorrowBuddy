package com.borrowbuddy.app.ui

import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.borrowbuddy.app.R
import com.borrowbuddy.app.databinding.FragmentBottomSheetItemDetailBinding
import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.ExchangeRepository
import com.borrowbuddy.app.model.ExchangeStatus
import com.borrowbuddy.app.model.ItemRepository
import com.borrowbuddy.app.model.StudentProfile
import com.borrowbuddy.app.model.StudentProfileRepository
import com.borrowbuddy.app.util.ItemPhotoHelper
import com.borrowbuddy.app.util.ListingAvailabilityStatus
import com.borrowbuddy.app.util.TimeManagementHelper
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.firebase.auth.FirebaseAuth
import java.time.ZoneId

data class DetailAvailabilityUiState(
    val isOwner: Boolean,
    val status: ListingAvailabilityStatus,
    val isBorrowEnabled: Boolean,
    val buttonText: String,
    val explanationText: String?
)

class ItemDetailBottomSheetFragment(
    private val item: CampusItem
) : BottomSheetDialogFragment() {

    private var _binding: FragmentBottomSheetItemDetailBinding? = null
    private val binding get() = _binding!!

    private var currentItem: CampusItem = item
    private var isUpdatingAvailability: Boolean = false

    private val profileChangeListener: (StudentProfile) -> Unit = {
        activity?.runOnUiThread {
            if (_binding != null && isAdded) {
                bindAvailabilityState()
            }
        }
    }

    private val exchangeChangeListener: () -> Unit = {
        activity?.runOnUiThread {
            if (_binding != null && isAdded) {
                bindAvailabilityState()
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentBottomSheetItemDetailBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val context = requireContext()

        with(binding) {
            // Section 1: Media & Title
            tvDetailTitle.text = item.title
            tvDetailCategoryDept.text = "${formatCategoryName(item.category)} • ${item.department} Department"

            if (item.isFree) {
                tvDetailBadge.text = "FREE"
                tvDetailBadge.setBackgroundResource(R.drawable.bg_badge_free)
                tvDetailBadge.setTextColor(ContextCompat.getColor(context, R.color.white))
            } else {
                tvDetailBadge.text = item.priceLabel
                tvDetailBadge.setBackgroundResource(R.drawable.bg_badge_paid)
                tvDetailBadge.setTextColor(ContextCompat.getColor(context, R.color.white))
            }

            // Multi-image display support: show thumbnails if > 1 remote photo available
            val imageUrls = item.validImageUrls
            if (imageUrls.size > 1) {
                layoutDetailThumbnails.visibility = View.VISIBLE
                val thumbViews = listOf(ivThumb0, ivThumb1, ivThumb2)

                fun selectImage(index: Int) {
                    if (index !in imageUrls.indices) return
                    val selectedUrl = imageUrls[index]
                    ItemPhotoHelper.clearGlide(context, ivDetailImage)
                    Glide.with(context)
                        .load(selectedUrl)
                        .diskCacheStrategy(DiskCacheStrategy.ALL)
                        .placeholder(R.drawable.bg_image_fallback)
                        .into(ivDetailImage)

                    for ((i, thumbView) in thumbViews.withIndex()) {
                        if (i == index) {
                            thumbView.strokeColor = ContextCompat.getColorStateList(context, R.color.brand_blue)
                            thumbView.strokeWidth = 2f * context.resources.displayMetrics.density
                        } else {
                            thumbView.strokeColor = ContextCompat.getColorStateList(context, R.color.btn_secondary_border)
                            thumbView.strokeWidth = 1f * context.resources.displayMetrics.density
                        }
                    }
                }

                // Initial image selection
                selectImage(0)

                // Configure thumbnails
                for ((i, thumbView) in thumbViews.withIndex()) {
                    if (i < imageUrls.size) {
                        thumbView.visibility = View.VISIBLE
                        Glide.with(context)
                            .load(imageUrls[i])
                            .diskCacheStrategy(DiskCacheStrategy.ALL)
                            .into(thumbView)
                        thumbView.setOnClickListener { selectImage(i) }
                    } else {
                        thumbView.visibility = View.GONE
                    }
                }
            } else {
                layoutDetailThumbnails.visibility = View.GONE
                ItemPhotoHelper.loadItemPhoto(
                    context = context,
                    imageView = ivDetailImage,
                    item = item,
                    targetSizeDp = 240
                )
            }

            // Section 2: Lender's Description & Specs
            tvDetailDescription.text = if (item.description.isNotBlank()) item.description else "Available for campus peer lending. Please handle with care and return on schedule."
            tvSpecCondition.text = item.condition
            tvSpecDuration.text = item.maxDuration
            tvSpecDeposit.text = item.securityDeposit

            // Section 3: Lender Card (Trust)
            val initial = item.ownerName.firstOrNull()?.toString()?.uppercase() ?: "P"
            tvLenderAvatar.text = initial
            tvLenderName.text = item.ownerName
            tvLenderCourse.text = item.ownerCourse
            tvLenderRating.text = item.rating
            tvLenderLendsCount.text = "${item.completedLends} campus lends"

            // Direct contextual navigation to Public Student Profile
            val openStudentProfile: (View) -> Unit = {
                com.borrowbuddy.app.StudentProfileActivity.start(context, item.ownerUid, item.ownerName)
            }
            tvLenderAvatar.setOnClickListener(openStudentProfile)
            tvLenderName.setOnClickListener(openStudentProfile)
            tvLenderCourse.setOnClickListener(openStudentProfile)

            btnMessageLender.setOnClickListener {
                Toast.makeText(context, "Opening direct chat with ${item.ownerName}...", Toast.LENGTH_SHORT).show()
            }

            // Section 4: Pickup & Settlement Info
            tvDetailSpot.text = com.borrowbuddy.app.util.CampusLocationResolver.sanitizePickupSpotForDisplay(item.pickupSpot)

            if (item.isFree) {
                tvSettlementNote.text = "Free Peer Lending (₹0) — Free for students. No platform fees or deposit required."
            } else {
                tvSettlementNote.text = "${item.priceLabel} — Settle directly with lender at pickup (Cash / UPI). No platform checkout fee."
            }

            // Section 5: Sticky Bottom CTA -> Opens Borrow Request Confirmation or Owner Pause/Resume
            StudentProfileRepository.addProfileChangeListener(profileChangeListener)
            ExchangeRepository.registerListener(exchangeChangeListener)
            bindAvailabilityState()

            btnCloseDetail.setOnClickListener {
                dismiss()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null) {
            bindAvailabilityState()
        }
    }

    private fun bindAvailabilityState() {
        val b = _binding ?: return
        currentItem = StudentProfileRepository.getCurrentUserItems()
            .firstOrNull { it.id == currentItem.id }
            ?: currentItem

        val currentUid = try {
            FirebaseAuth.getInstance().currentUser?.uid
        } catch (_: Exception) {
            null
        } ?: StudentProfileRepository.getCurrentUserProfileFast().id
        val state = resolveAvailabilityUiState(item = currentItem, currentUid = currentUid)

        with(b) {
            if (state.isOwner) {
                val ownerState = ItemRepository.resolveOwnerListingUiState(
                    item = currentItem,
                    currentUid = currentUid
                )
                val ownerNotice = if (ownerState.toggleDisabledReason != null) {
                    "Status: ${ownerState.badgeLabel} — ${ownerState.toggleDisabledReason}"
                } else {
                    "Status: ${ownerState.badgeLabel}"
                }
                tvAvailabilityNotice.text = ownerNotice
                tvAvailabilityNotice.visibility = View.VISIBLE

                btnRequestBorrow.visibility = View.GONE
                btnRequestBorrow.setOnClickListener(null)

                btnOwnerToggleAvailability.visibility = View.VISIBLE
                val canTap = ownerState.canToggleAvailability && !isUpdatingAvailability
                btnOwnerToggleAvailability.isEnabled = canTap
                btnOwnerToggleAvailability.alpha = if (canTap) 1.0f else 0.55f
                btnOwnerToggleAvailability.text = if (isUpdatingAvailability) {
                    "Updating..."
                } else {
                    ownerState.toggleButtonText
                }
                btnOwnerToggleAvailability.setOnClickListener {
                    if (!canTap) return@setOnClickListener
                    val refreshedOwnerState = ItemRepository.resolveOwnerListingUiState(
                        item = currentItem,
                        currentUid = currentUid
                    )
                    if (!refreshedOwnerState.canToggleAvailability) {
                        bindAvailabilityState()
                        Toast.makeText(
                            requireContext(),
                            refreshedOwnerState.toggleDisabledReason ?: "Listing availability is locked",
                            Toast.LENGTH_SHORT
                        ).show()
                        return@setOnClickListener
                    }

                    val targetAvailable = refreshedOwnerState.targetIsAvailableOnToggle
                    isUpdatingAvailability = true
                    bindAvailabilityState()

                    ItemRepository.updateItemAvailability(
                        item = currentItem,
                        isAvailable = targetAvailable,
                        actorUid = currentUid
                    ) { success, error ->
                        val act = activity ?: return@updateItemAvailability
                        act.runOnUiThread {
                            isUpdatingAvailability = false
                            if (success) {
                                currentItem = currentItem.copy(
                                    isAvailable = targetAvailable,
                                    updatedAt = System.currentTimeMillis()
                                )
                                if (isAdded) {
                                    Toast.makeText(
                                        act,
                                        if (targetAvailable) "Listing resumed" else "Listing paused",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            } else if (isAdded) {
                                Toast.makeText(
                                    act,
                                    error ?: "Unable to update listing availability",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            if (_binding != null && isAdded) {
                                bindAvailabilityState()
                            }
                        }
                    }
                }
                return@with
            }

            btnOwnerToggleAvailability.visibility = View.GONE
            btnOwnerToggleAvailability.setOnClickListener(null)
            btnRequestBorrow.visibility = View.VISIBLE

            if (state.explanationText.isNullOrBlank()) {
                tvAvailabilityNotice.visibility = View.GONE
            } else {
                tvAvailabilityNotice.text = state.explanationText
                tvAvailabilityNotice.visibility = View.VISIBLE
            }

            btnRequestBorrow.text = state.buttonText
            btnRequestBorrow.isEnabled = state.isBorrowEnabled
            btnRequestBorrow.alpha = if (state.isBorrowEnabled) 1.0f else 0.6f

            if (state.isBorrowEnabled) {
                btnRequestBorrow.setOnClickListener {
                    val refreshed = resolveAvailabilityUiState(item = currentItem, currentUid = currentUid)
                    if (!refreshed.isBorrowEnabled) {
                        bindAvailabilityState()
                        Toast.makeText(
                            requireContext(),
                            refreshed.explanationText ?: "This listing is currently unavailable",
                            Toast.LENGTH_SHORT
                        ).show()
                        return@setOnClickListener
                    }
                    dismiss()
                    val confirmSheet = BorrowConfirmBottomSheetFragment(currentItem)
                    confirmSheet.show(parentFragmentManager, "BorrowConfirmSheet")
                }
            } else {
                btnRequestBorrow.setOnClickListener(null)
            }
        }
    }

    companion object {
        @JvmOverloads
        internal fun resolveAvailabilityUiState(
            item: CampusItem,
            currentUid: String?,
            hasActiveExchange: Boolean = !ExchangeRepository.isItemAvailable(item.id),
            nowMillis: Long = System.currentTimeMillis(),
            zoneId: ZoneId = ZoneId.systemDefault(),
            activeExchangeStatus: ExchangeStatus? = if (hasActiveExchange) {
                ExchangeRepository.getActiveExchangeStatusForItem(item.id, nowMillis)
            } else {
                null
            }
        ): DetailAvailabilityUiState {
            val status = ItemRepository.evaluateAvailability(
                item = item,
                hasActiveExchange = hasActiveExchange,
                nowMillis = nowMillis
            )
            val baseReason = TimeManagementHelper.formatAvailabilityUnavailableReason(
                status = status,
                availableFromMillis = item.availableFromMillis,
                availabilityMode = item.availabilityMode,
                zoneId = zoneId
            )
            val reason = if (status == ListingAvailabilityStatus.LENT_OUT) {
                when (activeExchangeStatus) {
                    ExchangeStatus.ACCEPTED -> "Already reserved"
                    ExchangeStatus.HANDOVER_PENDING -> "Handover in progress"
                    ExchangeStatus.BORROWED,
                    ExchangeStatus.RETURN_PENDING,
                    ExchangeStatus.OVERDUE,
                    null -> "Currently lent out"
                    else -> baseReason
                }
            } else {
                baseReason
            }
            val isOwner = item.ownerUid.isNotBlank() &&
                !currentUid.isNullOrBlank() &&
                item.ownerUid == currentUid

            if (isOwner) {
                return DetailAvailabilityUiState(
                    isOwner = true,
                    status = status,
                    isBorrowEnabled = false,
                    buttonText = "Your Listing",
                    explanationText = reason?.let { "Listing status: $it" }
                )
            }

            if (status == ListingAvailabilityStatus.AVAILABLE) {
                return DetailAvailabilityUiState(
                    isOwner = false,
                    status = status,
                    isBorrowEnabled = true,
                    buttonText = "Request to Borrow",
                    explanationText = null
                )
            }

            val disabledLabel = when (status) {
                ListingAvailabilityStatus.PAUSED -> "Paused by Owner"
                ListingAvailabilityStatus.LENT_OUT -> when (activeExchangeStatus) {
                    ExchangeStatus.ACCEPTED -> "Already Reserved"
                    ExchangeStatus.HANDOVER_PENDING -> "Handover in Progress"
                    else -> "Currently Lent Out"
                }
                ListingAvailabilityStatus.UPCOMING -> "Not Available Yet"
                ListingAvailabilityStatus.EXPIRED -> "Availability Ended"
                ListingAvailabilityStatus.AVAILABLE -> "Request to Borrow"
            }

            return DetailAvailabilityUiState(
                isOwner = false,
                status = status,
                isBorrowEnabled = false,
                buttonText = disabledLabel,
                explanationText = reason
            )
        }
    }

    private fun formatCategoryName(cat: String): String {
        return when (cat.uppercase()) {
            "TECH" -> "Tech & Gadgets"
            "BOOKS" -> "Books & Notes"
            "LAB" -> "Lab & Study"
            "EVENT" -> "Events & Audio/Video"
            "STATIONERY" -> "Stationery & Tools"
            "SPORTS" -> "Sports & Fitness"
            "BUSINESS" -> "Business & Management"
            "CAMPUS" -> "Campus & Admin"
            else -> "Campus Utilities"
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        StudentProfileRepository.removeProfileChangeListener(profileChangeListener)
        ExchangeRepository.unregisterListener(exchangeChangeListener)
        _binding = null
    }
}
