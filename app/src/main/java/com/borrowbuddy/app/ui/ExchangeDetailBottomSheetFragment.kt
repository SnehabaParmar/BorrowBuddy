package com.borrowbuddy.app.ui

import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.borrowbuddy.app.R
import com.borrowbuddy.app.databinding.FragmentBottomSheetExchangeDetailBinding
import com.borrowbuddy.app.databinding.ItemStepperStepBinding
import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.ExchangeItem
import com.borrowbuddy.app.model.ExchangeRepository
import com.borrowbuddy.app.model.ExchangeStatus
import com.borrowbuddy.app.model.ExchangeType
import com.borrowbuddy.app.util.ItemPhotoHelper
import com.borrowbuddy.app.util.TimeManagementHelper
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import java.io.File
import java.time.ZoneId
import java.util.Locale

data class ExchangeAcknowledgementDisplayInfo(
    val isVisible: Boolean,
    val statusText: String,
    val versionText: String,
    val timestampText: String,
    val agreedDurationText: String
)

class ExchangeDetailBottomSheetFragment(
    private val exchangeId: String = ""
) : BottomSheetDialogFragment() {

    companion object {
        private const val ARG_EXCHANGE_ID = "arg_exchange_id"

        fun newInstance(exchangeId: String): ExchangeDetailBottomSheetFragment {
            return ExchangeDetailBottomSheetFragment(exchangeId).apply {
                arguments = Bundle().apply {
                    putString(ARG_EXCHANGE_ID, exchangeId)
                }
            }
        }

        @JvmOverloads
        fun buildAcknowledgementDisplayInfo(
            item: ExchangeItem,
            zoneId: ZoneId = ZoneId.systemDefault(),
            locale: Locale = Locale.US
        ): ExchangeAcknowledgementDisplayInfo {
            if (!item.borrowerAcknowledged) {
                return ExchangeAcknowledgementDisplayInfo(
                    isVisible = false,
                    statusText = "",
                    versionText = "",
                    timestampText = "",
                    agreedDurationText = ""
                )
            }
            val cleanVersion = item.borrowerAcknowledgementVersion.trim()
            val versionText = if (cleanVersion.isNotEmpty()) {
                "Terms & Conditions v$cleanVersion"
            } else {
                "Terms & Conditions"
            }
            val formattedTime = TimeManagementHelper.formatDateTime(
                timestampMillis = item.borrowerAcknowledgedAtMillis,
                zoneId = zoneId,
                locale = locale
            ).ifBlank { "Recorded at request" }
            val agreedDurationText = item.requestedDurationMillis
                ?.takeIf { it > 0L }
                ?.let { millis -> "Within ${TimeManagementHelper.formatCompactDuration(millis)} of pickup" }
                ?: "Not specified"
            return ExchangeAcknowledgementDisplayInfo(
                isVisible = true,
                statusText = "Acknowledged",
                versionText = versionText,
                timestampText = formattedTime,
                agreedDurationText = agreedDurationText
            )
        }
    }

    private var _binding: FragmentBottomSheetExchangeDetailBinding? = null
    private val binding get() = _binding!!

    private val resolvedExchangeId: String
        get() = (arguments?.getString(ARG_EXCHANGE_ID) ?: exchangeId).trim()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentBottomSheetExchangeDetailBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        childFragmentManager.setFragmentResultListener(
            HandoverVerificationBottomSheetFragment.REQUEST_KEY,
            viewLifecycleOwner
        ) { _, bundle ->
            val parsed = HandoverVerificationBottomSheetFragment.parseFragmentResult(bundle)
                ?: return@setFragmentResultListener
            val (targetExchangeId, verificationResult) = parsed
            _binding?.btnDetailPrimary?.isEnabled = false
            ExchangeRepository.confirmHandoverWithVerification(targetExchangeId, verificationResult) { success, err ->
                if (!isAdded || _binding == null) return@confirmHandoverWithVerification
                if (success) {
                    Toast.makeText(requireContext(), "Handover verified! Active lend started.", Toast.LENGTH_SHORT).show()
                    if (isAdded) {
                        dismissAllowingStateLoss()
                    }
                } else {
                    _binding?.btnDetailPrimary?.isEnabled = true
                    Toast.makeText(requireContext(), err ?: "Unable to verify handover", Toast.LENGTH_LONG).show()
                }
            }
        }

        populateData()
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null && isAdded) {
            populateData()
        }
    }

    private fun populateData() {
        val item = ExchangeRepository.findById(resolvedExchangeId) ?: run {
            dismiss()
            return
        }
        val timeInfo = ExchangeTimePresenter.buildDisplayInfo(item)

        with(binding) {
            tvDetailExchangeCode.text = "${item.exchangeCode} • ${item.type.name}"
            tvDetailItemTitle.text = item.title
            tvDetailPriceDuration.text = "${item.priceLabel} • ${item.duration}"

            // Image: remote Cloudinary HTTPS via Glide, local item file, or drawable fallback
            bindExchangeDetailImage(item)

            // Status Badge & Description
            tvDetailStepLabel.text = "Step ${item.currentStepIndex} of 7"
            when (timeInfo.effectiveStatus) {
                ExchangeStatus.AWAITING_RESPONSE -> {
                    tvDetailStatusBadge.text = "Awaiting Response"
                    tvDetailStatusBadge.setBackgroundResource(R.drawable.bg_badge_pending)
                    tvDetailStatusBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_pending_text))
                    tvDetailStatusDesc.text = if (item.type == ExchangeType.BORROW) {
                        "Your request has been sent to ${item.ownerName}. Awaiting their confirmation."
                    } else {
                        "${item.borrowerName} has requested to borrow this item. Please review and respond."
                    }
                }
                ExchangeStatus.ACCEPTED,
                ExchangeStatus.HANDOVER_PENDING -> {
                    tvDetailStatusBadge.text = "Handover Pending"
                    tvDetailStatusBadge.setBackgroundResource(R.drawable.bg_badge_active)
                    tvDetailStatusBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_active_text))
                    val safeSpot = com.borrowbuddy.app.util.CampusLocationResolver.sanitizePickupSpotForDisplay(item.pickupSpot)
                    tvDetailStatusDesc.text = "Exchange accepted! Meet at $safeSpot to verify handover."
                }
                ExchangeStatus.BORROWED -> {
                    tvDetailStatusBadge.text = "Borrowed (Active)"
                    tvDetailStatusBadge.setBackgroundResource(R.drawable.bg_badge_borrowed)
                    tvDetailStatusBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_borrowed_text))
                    tvDetailStatusDesc.text = timeInfo.detailStatusDescription
                        ?: "Item is actively borrowed. Expected return: ${item.expectedReturnDate}."
                }
                ExchangeStatus.RETURN_PENDING -> {
                    tvDetailStatusBadge.text = "Return Pending"
                    tvDetailStatusBadge.setBackgroundResource(R.drawable.bg_badge_return)
                    tvDetailStatusBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_return_text))
                    tvDetailStatusDesc.text = "Return initiated. Owner must verify receipt to finalize exchange."
                }
                ExchangeStatus.COMPLETED -> {
                    tvDetailStatusBadge.text = "Completed"
                    tvDetailStatusBadge.setBackgroundResource(R.drawable.bg_badge_completed)
                    tvDetailStatusBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_completed_text))
                    tvDetailStatusDesc.text = "Exchange successfully completed and returned. Thank you for sharing!"
                }
                ExchangeStatus.DECLINED -> {
                    tvDetailStatusBadge.text = "Declined"
                    tvDetailStatusBadge.setBackgroundResource(R.drawable.bg_badge_declined)
                    tvDetailStatusBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_declined_text))
                    tvDetailStatusDesc.text = "This exchange request was declined."
                }
                ExchangeStatus.CANCELLED -> {
                    tvDetailStatusBadge.text = "Cancelled"
                    tvDetailStatusBadge.setBackgroundResource(R.drawable.bg_badge_completed)
                    tvDetailStatusBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_completed_text))
                    tvDetailStatusDesc.text = "This exchange request was cancelled."
                }
                ExchangeStatus.OVERDUE -> {
                    tvDetailStatusBadge.text = "Overdue"
                    tvDetailStatusBadge.setBackgroundResource(R.drawable.bg_badge_declined)
                    tvDetailStatusBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_declined_text))
                    tvDetailStatusDesc.text = timeInfo.detailStatusDescription
                        ?: "This item has passed the agreed return time."
                }
                else -> {
                    tvDetailStatusBadge.text = timeInfo.effectiveStatus.displayName
                }
            }

            // Stepper Render (7 steps)
            renderStepper(item)

            // People details
            tvOwnerName.text = item.ownerName
            tvOwnerDept.text = item.ownerDept
            tvOwnerAvatar.text = item.ownerName.take(1).uppercase()

            tvBorrowerName.text = item.borrowerName
            tvBorrowerDept.text = item.borrowerDept
            tvBorrowerAvatar.text = item.borrowerName.take(1).uppercase()

            // Contextual navigation to Public Student Profiles
            val openOwnerProfile: (View) -> Unit = {
                val uid = if (item.ownerUid.isNotBlank()) item.ownerUid else null
                com.borrowbuddy.app.StudentProfileActivity.start(requireContext(), uid, item.ownerName)
            }
            tvOwnerName.setOnClickListener(openOwnerProfile)
            tvOwnerAvatar.setOnClickListener(openOwnerProfile)

            val openBorrowerProfile: (View) -> Unit = {
                val uid = if (item.borrowerUid.isNotBlank()) item.borrowerUid else null
                com.borrowbuddy.app.StudentProfileActivity.start(requireContext(), uid, item.borrowerName)
            }
            tvBorrowerName.setOnClickListener(openBorrowerProfile)
            tvBorrowerAvatar.setOnClickListener(openBorrowerProfile)

            // Terms
            tvDetailSpot.text = com.borrowbuddy.app.util.CampusLocationResolver.sanitizePickupSpotForDisplay(item.pickupSpot)
            tvDetailReturnDate.text = timeInfo.detailReturnValue

            if (timeInfo.countdownLabel != null) {
                layoutDetailTimeRemaining.visibility = View.VISIBLE
                tvDetailTimeRemaining.text = timeInfo.countdownLabel
                if (timeInfo.isOverdue) {
                    tvDetailTimeRemaining.setBackgroundResource(R.drawable.bg_badge_declined)
                    tvDetailTimeRemaining.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_declined_text))
                } else {
                    tvDetailTimeRemaining.setBackgroundResource(R.drawable.bg_badge_borrowed)
                    tvDetailTimeRemaining.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_borrowed_text))
                }
            } else {
                layoutDetailTimeRemaining.visibility = View.GONE
            }

            tvDetailDeposit.text = item.securityDeposit

            if (item.borrowerNote.isNotEmpty()) {
                layoutDetailNoteRow.visibility = View.VISIBLE
                tvDetailNote.text = "\"${item.borrowerNote}\""
            } else {
                layoutDetailNoteRow.visibility = View.GONE
            }

            val ackInfo = buildAcknowledgementDisplayInfo(item)
            if (ackInfo.isVisible) {
                layoutDetailAcknowledgement.visibility = View.VISIBLE
                tvDetailAckStatus.text = ackInfo.statusText
                tvDetailAckVersion.text = ackInfo.versionText
                tvDetailAckTime.text = ackInfo.timestampText
                tvDetailAckDuration.text = ackInfo.agreedDurationText
            } else {
                layoutDetailAcknowledgement.visibility = View.GONE
            }

            // Action Buttons
            setupActionButtons(item, timeInfo.effectiveStatus)

            btnCloseDetail.setOnClickListener {
                dismiss()
            }
        }
    }

    private fun renderStepper(item: ExchangeItem) {
        val container = binding.layoutStepperContainer
        container.removeAllViews()

        val steps = listOf(
            Pair("Request Sent", "Borrow request submitted"),
            Pair("Owner Accepted", "Owner reviewed and approved request"),
            Pair("Item Handover", "Meet in person & verify exchange pass"),
            Pair("Borrowing Active", "Item in borrower's possession"),
            Pair("Return Initiated", "Borrower requested return meetup"),
            Pair("Return Confirmed", "Owner verified item returned safely"),
            Pair("Exchange Completed", "Exchange finished & feedback recorded")
        )

        val currentIdx = item.currentStepIndex // 1 to 7

        steps.forEachIndexed { index, (title, desc) ->
            val stepNum = index + 1
            val stepBinding = ItemStepperStepBinding.inflate(layoutInflater, container, false)

            stepBinding.tvStepTitle.text = title
            stepBinding.tvStepDesc.text = desc

            if (stepNum == steps.size) {
                stepBinding.viewStepLine.visibility = View.GONE
            } else {
                stepBinding.viewStepLine.visibility = View.VISIBLE
            }

            when {
                stepNum < currentIdx -> {
                    // Completed step
                    stepBinding.tvStepNumber.visibility = View.GONE
                    stepBinding.ivStepCheck.visibility = View.VISIBLE
                    stepBinding.ivStepCheck.setBackgroundResource(R.drawable.bg_stepper_circle_completed)
                    stepBinding.tvStepTitle.setTextColor(ContextCompat.getColor(requireContext(), R.color.brand_navy))
                    stepBinding.viewStepLine.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.brand_turquoise))
                }
                stepNum == currentIdx -> {
                    // Current active step
                    stepBinding.tvStepNumber.visibility = View.VISIBLE
                    stepBinding.ivStepCheck.visibility = View.GONE
                    stepBinding.tvStepNumber.text = stepNum.toString()
                    stepBinding.tvStepNumber.setBackgroundResource(R.drawable.bg_stepper_circle_active)
                    stepBinding.tvStepNumber.setTextColor(ContextCompat.getColor(requireContext(), R.color.white))
                    stepBinding.tvStepTitle.setTextColor(ContextCompat.getColor(requireContext(), R.color.brand_blue))
                    stepBinding.tvStepDesc.setTextColor(ContextCompat.getColor(requireContext(), R.color.brand_navy))
                    stepBinding.viewStepLine.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.border_light))
                }
                else -> {
                    // Future step
                    stepBinding.tvStepNumber.visibility = View.VISIBLE
                    stepBinding.ivStepCheck.visibility = View.GONE
                    stepBinding.tvStepNumber.text = stepNum.toString()
                    stepBinding.tvStepNumber.setBackgroundResource(R.drawable.bg_stepper_circle_pending)
                    stepBinding.tvStepNumber.setTextColor(ContextCompat.getColor(requireContext(), R.color.brand_slate))
                    stepBinding.tvStepTitle.setTextColor(ContextCompat.getColor(requireContext(), R.color.brand_slate))
                    stepBinding.tvStepDesc.setTextColor(ContextCompat.getColor(requireContext(), R.color.input_hint))
                    stepBinding.viewStepLine.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.border_light))
                }
            }

            container.addView(stepBinding.root)
        }
    }

    private fun setupActionButtons(
        item: ExchangeItem,
        effectiveStatus: ExchangeStatus = item.status
    ) {
        with(binding) {
            btnDetailPrimary.isEnabled = true
            btnDetailSecondary.isEnabled = true
            btnDetailPrimary.alpha = 1.0f
            btnDetailSecondary.alpha = 1.0f

            if (item.type == ExchangeType.BORROW) {
                when (effectiveStatus) {
                    ExchangeStatus.AWAITING_RESPONSE -> {
                        btnDetailSecondary.visibility = View.GONE
                        btnDetailPrimary.visibility = View.VISIBLE
                        btnDetailPrimary.text = "Cancel Request"
                        btnDetailPrimary.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.status_declined_text))
                        btnDetailPrimary.setOnClickListener {
                            btnDetailPrimary.isEnabled = false
                            ExchangeRepository.cancelRequest(item.id) { success, err ->
                                if (!isAdded || _binding == null) return@cancelRequest
                                if (success) {
                                    Toast.makeText(requireContext(), "Borrow request cancelled", Toast.LENGTH_SHORT).show()
                                    dismiss()
                                } else {
                                    btnDetailPrimary.isEnabled = true
                                    Toast.makeText(requireContext(), err ?: "Unable to cancel request", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                    ExchangeStatus.ACCEPTED,
                    ExchangeStatus.HANDOVER_PENDING -> {
                        btnDetailSecondary.visibility = View.GONE

                        btnDetailPrimary.visibility = View.VISIBLE
                        btnDetailPrimary.text = "Show Handover QR Pass"
                        btnDetailPrimary.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.brand_blue))
                        btnDetailPrimary.setOnClickListener {
                            dismiss()
                            val passSheet = ExchangePassBottomSheetFragment.forExchange(item)
                            passSheet.show(parentFragmentManager, "ExchangePassSheet")
                        }
                    }
                    ExchangeStatus.BORROWED,
                    ExchangeStatus.OVERDUE -> {
                        btnDetailSecondary.visibility = View.GONE
                        btnDetailPrimary.visibility = View.VISIBLE
                        btnDetailPrimary.text = "Initiate Return"
                        btnDetailPrimary.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.brand_turquoise))
                        btnDetailPrimary.setOnClickListener {
                            btnDetailPrimary.isEnabled = false
                            ExchangeRepository.initiateReturn(item.id) { success, err ->
                                if (!isAdded || _binding == null) return@initiateReturn
                                if (success) {
                                    Toast.makeText(requireContext(), "Return initiated! Meet owner to return item.", Toast.LENGTH_SHORT).show()
                                    dismiss()
                                } else {
                                    btnDetailPrimary.isEnabled = true
                                    Toast.makeText(requireContext(), err ?: "Unable to initiate return", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                    ExchangeStatus.RETURN_PENDING -> {
                        btnDetailSecondary.visibility = View.GONE
                        btnDetailPrimary.visibility = View.VISIBLE
                        btnDetailPrimary.text = "Return Awaiting Confirmation"
                        btnDetailPrimary.isEnabled = false
                    }
                    else -> {
                        btnDetailSecondary.visibility = View.GONE
                        btnDetailPrimary.visibility = View.VISIBLE
                        btnDetailPrimary.text = "Close"
                        btnDetailPrimary.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.brand_navy))
                        btnDetailPrimary.setOnClickListener { dismiss() }
                    }
                }
            } else {
                // LEND Tab
                when (effectiveStatus) {
                    ExchangeStatus.AWAITING_RESPONSE -> {
                        btnDetailSecondary.visibility = View.VISIBLE
                        btnDetailSecondary.text = "Decline"
                        btnDetailSecondary.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_declined_text))
                        btnDetailSecondary.strokeColor = ContextCompat.getColorStateList(requireContext(), R.color.status_declined_text)
                        btnDetailSecondary.setOnClickListener {
                            btnDetailSecondary.isEnabled = false
                            btnDetailPrimary.isEnabled = false
                            ExchangeRepository.declineRequest(item.id) { success, err ->
                                if (!isAdded || _binding == null) return@declineRequest
                                if (success) {
                                    Toast.makeText(requireContext(), "Request declined", Toast.LENGTH_SHORT).show()
                                    dismiss()
                                } else {
                                    btnDetailSecondary.isEnabled = true
                                    btnDetailPrimary.isEnabled = true
                                    Toast.makeText(requireContext(), err ?: "Unable to decline request", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }

                        btnDetailPrimary.visibility = View.VISIBLE
                        btnDetailPrimary.text = "Accept Request"
                        btnDetailPrimary.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.brand_blue))
                        btnDetailPrimary.setOnClickListener {
                            btnDetailPrimary.isEnabled = false
                            btnDetailSecondary.isEnabled = false
                            ExchangeRepository.acceptRequest(item.id) { success, err ->
                                if (!isAdded || _binding == null) return@acceptRequest
                                if (success) {
                                    Toast.makeText(requireContext(), "Request accepted! Scheduled for handover.", Toast.LENGTH_SHORT).show()
                                    dismiss()
                                } else {
                                    btnDetailPrimary.isEnabled = true
                                    btnDetailSecondary.isEnabled = true
                                    Toast.makeText(requireContext(), err ?: "Unable to accept request", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                    ExchangeStatus.ACCEPTED,
                    ExchangeStatus.HANDOVER_PENDING -> {
                        btnDetailSecondary.visibility = View.GONE
                        btnDetailPrimary.visibility = View.VISIBLE
                        btnDetailPrimary.text = "Confirm Handover to Borrower"
                        btnDetailPrimary.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.brand_blue))
                        btnDetailPrimary.setOnClickListener {
                            if (childFragmentManager.findFragmentByTag("HandoverVerificationSheet") != null) {
                                return@setOnClickListener
                            }
                            val sheet = HandoverVerificationBottomSheetFragment.newInstance(
                                expectedExchangeId = item.id,
                                itemTitle = item.title,
                                borrowerName = item.borrowerName
                            )
                            sheet.show(childFragmentManager, "HandoverVerificationSheet")
                        }
                    }
                    ExchangeStatus.BORROWED -> {
                        btnDetailSecondary.visibility = View.GONE
                        btnDetailPrimary.visibility = View.VISIBLE
                        btnDetailPrimary.text = "Item With Borrower"
                        btnDetailPrimary.isEnabled = false
                    }
                    ExchangeStatus.OVERDUE -> {
                        btnDetailSecondary.visibility = View.GONE
                        btnDetailPrimary.visibility = View.VISIBLE
                        btnDetailPrimary.text = "Overdue • With Borrower"
                        btnDetailPrimary.isEnabled = false
                    }
                    ExchangeStatus.RETURN_PENDING -> {
                        btnDetailSecondary.visibility = View.GONE
                        btnDetailPrimary.visibility = View.VISIBLE
                        btnDetailPrimary.text = "Confirm Return & Complete"
                        btnDetailPrimary.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.brand_turquoise))
                        btnDetailPrimary.setOnClickListener {
                            btnDetailPrimary.isEnabled = false
                            ExchangeRepository.confirmReturn(item.id) { success, err ->
                                if (!isAdded || _binding == null) return@confirmReturn
                                if (success) {
                                    Toast.makeText(requireContext(), "Item return verified! Exchange completed.", Toast.LENGTH_SHORT).show()
                                    dismiss()
                                } else {
                                    btnDetailPrimary.isEnabled = true
                                    Toast.makeText(requireContext(), err ?: "Unable to confirm return", Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }
                    else -> {
                        btnDetailSecondary.visibility = View.GONE
                        btnDetailPrimary.visibility = View.VISIBLE
                        btnDetailPrimary.text = "Close"
                        btnDetailPrimary.setBackgroundColor(ContextCompat.getColor(requireContext(), R.color.brand_navy))
                        btnDetailPrimary.setOnClickListener { dismiss() }
                    }
                }
            }
        }
    }

    private fun bindExchangeDetailImage(item: ExchangeItem) {
        val ctx = context ?: return
        val b = _binding ?: return
        val imageView = b.ivDetailItemImage
        ItemPhotoHelper.clearGlide(ctx, imageView)

        val remoteUrl = item.imageUri.trim()
        val density = try { ctx.resources.displayMetrics.density } catch (_: Exception) { 1f }
        val thumbPx = (54 * density).toInt().coerceAtLeast(64)

        if (remoteUrl.startsWith("https://", ignoreCase = true)) {
            try {
                Glide.with(ctx)
                    .load(remoteUrl)
                    .override(thumbPx, thumbPx)
                    .diskCacheStrategy(DiskCacheStrategy.ALL)
                    .placeholder(R.drawable.bg_image_fallback)
                    .listener(object : RequestListener<Drawable> {
                        override fun onLoadFailed(
                            e: GlideException?,
                            model: Any?,
                            target: Target<Drawable>,
                            isFirstResource: Boolean
                        ): Boolean {
                            applyDetailLocalOrFallback(ctx, imageView, item, thumbPx)
                            return true
                        }

                        override fun onResourceReady(
                            resource: Drawable,
                            model: Any,
                            target: Target<Drawable>?,
                            dataSource: DataSource,
                            isFirstResource: Boolean
                        ): Boolean {
                            return false
                        }
                    })
                    .into(imageView)
                return
            } catch (_: Exception) {
                // Fall through to local/drawable fallback
            }
        }

        applyDetailLocalOrFallback(ctx, imageView, item, thumbPx)
    }

    private fun applyDetailLocalOrFallback(
        ctx: android.content.Context,
        imageView: android.widget.ImageView,
        item: ExchangeItem,
        thumbPx: Int
    ) {
        val localPath = ItemPhotoHelper.getLocalItemPhotoPath(ctx, item.itemId)
        if (!localPath.isNullOrBlank()) {
            val bitmap = ItemPhotoHelper.decodeSampledBitmap(File(localPath), thumbPx, thumbPx)
            if (bitmap != null) {
                imageView.setImageBitmap(bitmap)
                return
            }
        }
        imageView.setImageResource(if (item.drawableRes != 0) item.drawableRes else R.drawable.bg_image_fallback)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding?.let { b ->
            context?.let { ctx -> ItemPhotoHelper.clearGlide(ctx, b.ivDetailItemImage) }
        }
        _binding = null
    }
}
