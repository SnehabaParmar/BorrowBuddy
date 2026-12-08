package com.borrowbuddy.app.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.borrowbuddy.app.LegalDocumentActivity
import com.borrowbuddy.app.R
import com.borrowbuddy.app.databinding.FragmentBottomSheetBorrowConfirmBinding
import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.ExchangeItem
import com.borrowbuddy.app.model.ExchangeRepository
import com.borrowbuddy.app.util.CampusLocationResolver
import com.borrowbuddy.app.util.ItemPhotoHelper
import com.borrowbuddy.app.util.TimeManagementHelper
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipDrawable
import com.google.android.material.shape.ShapeAppearanceModel
import java.security.SecureRandom

/**
 * Selectable borrowing-duration option displayed inside [BorrowConfirmBottomSheetFragment].
 */
data class BorrowDurationOption(
    val label: String,
    val durationMillis: Long,
    val agreedSummary: String
)

/**
 * Functional submission adapter so JVM unit tests can verify request submission payloads without
 * requiring Android instrumentation or Firebase initialization.
 */
fun interface BorrowRequestDispatcher {
    fun submit(
        item: CampusItem,
        returnTime: String,
        borrowerNote: String,
        pin: String,
        requestedDurationMillis: Long?,
        borrowerAcknowledged: Boolean,
        onComplete: ((Boolean, String?) -> Unit)?
    ): ExchangeItem
}

class BorrowConfirmBottomSheetFragment(
    private val item: CampusItem
) : BottomSheetDialogFragment() {

    companion object {
        private const val STATE_SELECTED_DURATION_MILLIS = "state_selected_duration_millis"
        private const val STATE_BORROWER_ACKNOWLEDGED = "state_borrower_acknowledged"
        internal const val ACKNOWLEDGEMENT_REQUIRED_ERROR =
            "Please confirm the borrowing acknowledgement before sending your request."

        private val secureRandom = SecureRandom()

        internal fun generateHandoverPin(): String {
            return (1000 + secureRandom.nextInt(9000)).toString()
        }

        private val OPT_2_HOURS = BorrowDurationOption(
            label = "2 hours",
            durationMillis = 2L * TimeManagementHelper.MILLIS_PER_HOUR,
            agreedSummary = "Within 2 hours of pickup"
        )
        private val OPT_4_HOURS = BorrowDurationOption(
            label = "4 hours",
            durationMillis = 4L * TimeManagementHelper.MILLIS_PER_HOUR,
            agreedSummary = "Within 4 hours of pickup"
        )
        private val OPT_6_HOURS = BorrowDurationOption(
            label = "6 hours",
            durationMillis = 6L * TimeManagementHelper.MILLIS_PER_HOUR,
            agreedSummary = "Within 6 hours of pickup"
        )
        private val OPT_12_HOURS = BorrowDurationOption(
            label = "12 hours",
            durationMillis = 12L * TimeManagementHelper.MILLIS_PER_HOUR,
            agreedSummary = "Within 12 hours of pickup"
        )
        private val OPT_1_DAY = BorrowDurationOption(
            label = "1 day",
            durationMillis = 1L * TimeManagementHelper.MILLIS_PER_DAY,
            agreedSummary = "Within 1 day of pickup"
        )
        private val OPT_36_HOURS = BorrowDurationOption(
            label = "36 hours",
            durationMillis = 36L * TimeManagementHelper.MILLIS_PER_HOUR,
            agreedSummary = "Within 36 hours of pickup"
        )
        private val OPT_2_DAYS = BorrowDurationOption(
            label = "2 days",
            durationMillis = 2L * TimeManagementHelper.MILLIS_PER_DAY,
            agreedSummary = "Within 2 days of pickup"
        )
        private val OPT_3_DAYS = BorrowDurationOption(
            label = "3 days",
            durationMillis = 3L * TimeManagementHelper.MILLIS_PER_DAY,
            agreedSummary = "Within 3 days of pickup"
        )
        private val OPT_5_DAYS = BorrowDurationOption(
            label = "5 days",
            durationMillis = 5L * TimeManagementHelper.MILLIS_PER_DAY,
            agreedSummary = "Within 5 days of pickup"
        )
        private val OPT_7_DAYS = BorrowDurationOption(
            label = "7 days",
            durationMillis = 7L * TimeManagementHelper.MILLIS_PER_DAY,
            agreedSummary = "Within 7 days of pickup"
        )

        private val CHOICES_BY_CANONICAL_LABEL: Map<String, List<BorrowDurationOption>> = mapOf(
            TimeManagementHelper.LABEL_A_FEW_HOURS to listOf(
                OPT_2_HOURS, OPT_4_HOURS, OPT_6_HOURS
            ),
            TimeManagementHelper.LABEL_ONE_DAY to listOf(
                OPT_2_HOURS, OPT_4_HOURS, OPT_6_HOURS, OPT_12_HOURS, OPT_1_DAY
            ),
            TimeManagementHelper.LABEL_UP_TO_TWO_DAYS to listOf(
                OPT_2_HOURS, OPT_6_HOURS, OPT_12_HOURS, OPT_1_DAY, OPT_36_HOURS, OPT_2_DAYS
            ),
            TimeManagementHelper.LABEL_UP_TO_THREE_DAYS to listOf(
                OPT_2_HOURS, OPT_6_HOURS, OPT_12_HOURS, OPT_1_DAY, OPT_2_DAYS, OPT_3_DAYS
            ),
            TimeManagementHelper.LABEL_ONE_WEEK to listOf(
                OPT_2_HOURS, OPT_6_HOURS, OPT_12_HOURS, OPT_1_DAY,
                OPT_2_DAYS, OPT_3_DAYS, OPT_5_DAYS, OPT_7_DAYS
            ),
            TimeManagementHelper.LABEL_FLEXIBLE to listOf(
                OPT_2_HOURS, OPT_6_HOURS, OPT_12_HOURS, OPT_1_DAY,
                OPT_2_DAYS, OPT_3_DAYS, OPT_5_DAYS, OPT_7_DAYS
            )
        )

        private val DEFAULT_DISPATCHER = BorrowRequestDispatcher { item, returnTime, borrowerNote, pin, requestedDurationMillis, borrowerAcknowledged, onComplete ->
            ExchangeRepository.addBorrowRequest(
                item = item,
                returnTime = returnTime,
                borrowerNote = borrowerNote,
                pin = pin,
                requestedDurationMillis = requestedDurationMillis,
                borrowerAcknowledged = borrowerAcknowledged,
                onComplete = onComplete
            )
        }

        internal fun buildAcknowledgementSummary(
            item: CampusItem,
            selectedOption: BorrowDurationOption?
        ): String {
            val cleanTitle = item.title.trim().ifBlank { "this item" }
            val cleanCondition = item.condition.trim().ifBlank { "Not specified" }
            val cleanOwner = item.ownerName.trim().ifBlank { "the owner" }
            val cleanPickupSpot = CampusLocationResolver.sanitizePickupSpotForDisplay(item.pickupSpot)
            val durationPhrase = selectedOption?.let { option ->
                "${option.label} (from physical handover)"
            } ?: "the selected borrowing duration (from physical handover)"
            return "I acknowledge requesting $cleanTitle (Condition: $cleanCondition) from $cleanOwner " +
                "for $durationPhrase at pickup location $cleanPickupSpot. I agree to take reasonable " +
                "care of the item and return it within the agreed duration, calculated from physical " +
                "handover, in its received condition subject to reasonable wear and tear."
        }

        internal fun shouldResetAcknowledgementOnDurationChange(
            previousOption: BorrowDurationOption?,
            newOption: BorrowDurationOption?,
            currentlyAcknowledged: Boolean
        ): Boolean {
            return currentlyAcknowledged && previousOption?.durationMillis != newOption?.durationMillis
        }

        /**
         * Returns the permitted, readable [BorrowDurationOption] choices filtered by [maxDurationLabel]
         * (supporting aliases such as `"2 Days"` and `"3 Days"`).
         *
         * Returns an empty list for unrecognized, blank, or null listing durations so the UI never
         * falls back to a silent invalid default.
         */
        fun availableDurationOptions(maxDurationLabel: String?): List<BorrowDurationOption> {
            val spec = TimeManagementHelper.parseBorrowDuration(maxDurationLabel) ?: return emptyList()
            val candidates = CHOICES_BY_CANONICAL_LABEL[spec.canonicalLabel].orEmpty()
            return candidates.filter { option ->
                ExchangeRepository.validateRequestedBorrowDuration(maxDurationLabel, option.durationMillis) == null
            }
        }

        /**
         * Formats the listing's maximum borrowing duration for the selector header badge.
         */
        fun formatMaxDurationBadgeText(maxDurationLabel: String?): String {
            val spec = TimeManagementHelper.parseBorrowDuration(maxDurationLabel)
                ?: return "Unavailable"
            return if (spec.isFlexible) {
                "Flexible (No owner limit)"
            } else {
                "Max: ${spec.canonicalLabel}"
            }
        }

        /**
         * Validates that [selectedOption] is present and permitted under [maxDurationLabel] before
         * submitting a borrow request. Returns `null` when valid, or an error message otherwise.
         */
        @JvmOverloads
        fun validateSelectionBeforeSubmit(
            maxDurationLabel: String?,
            selectedOption: BorrowDurationOption?,
            borrowerAcknowledged: Boolean = false
        ): String? {
            val available = availableDurationOptions(maxDurationLabel)
            if (available.isEmpty()) {
                return "Borrowing duration is unavailable for this listing"
            }
            if (selectedOption == null) {
                return "Please select a borrowing duration"
            }
            if (selectedOption !in available) {
                return "Selected borrowing duration exceeds the listing limit"
            }
            val durationError = ExchangeRepository.validateRequestedBorrowDuration(
                maxDurationLabel = maxDurationLabel,
                requestedDurationMillis = selectedOption.durationMillis
            )
            if (durationError != null) {
                return durationError
            }
            if (!borrowerAcknowledged) {
                return ACKNOWLEDGEMENT_REQUIRED_ERROR
            }
            return null
        }

        /**
         * Validates [selectedOption], duration bounds, and explicit [borrowerAcknowledged] consent
         * before forwarding the agreed summary and duration to [dispatcher].
         */
        @JvmOverloads
        fun submitBorrowRequest(
            item: CampusItem,
            selectedOption: BorrowDurationOption?,
            borrowerNote: String,
            pin: String,
            borrowerAcknowledged: Boolean = false,
            dispatcher: BorrowRequestDispatcher = DEFAULT_DISPATCHER,
            onComplete: (Boolean, String?) -> Unit
        ): ExchangeItem? {
            val validationError = validateSelectionBeforeSubmit(
                maxDurationLabel = item.maxDuration,
                selectedOption = selectedOption,
                borrowerAcknowledged = borrowerAcknowledged
            )
            if (validationError != null || selectedOption == null || !borrowerAcknowledged) {
                onComplete(false, validationError ?: "Please select a borrowing duration")
                return null
            }
            return dispatcher.submit(
                item = item,
                returnTime = selectedOption.agreedSummary,
                borrowerNote = borrowerNote,
                pin = pin,
                requestedDurationMillis = selectedOption.durationMillis,
                borrowerAcknowledged = true,
                onComplete = onComplete
            )
        }
    }

    private var _binding: FragmentBottomSheetBorrowConfirmBinding? = null
    private val binding get() = _binding!!

    private var selectedDurationOption: BorrowDurationOption? = null
    private var chipByDurationMillis: Map<Long, Chip> = emptyMap()
    private var isRestoringUiState: Boolean = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentBottomSheetBorrowConfirmBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val context = requireContext()

        with(binding) {
            tvConfirmItemTitle.text = item.title
            tvConfirmLenderText.text = "Lender: ${item.ownerName} (${item.department})"
            tvConfirmPickupSpot.text = CampusLocationResolver.sanitizePickupSpotForDisplay(item.pickupSpot)

            if (item.isFree) {
                tvConfirmBadge.text = "FREE"
                tvConfirmBadge.setBackgroundResource(R.drawable.bg_badge_free)
                tvConfirmBadge.setTextColor(ContextCompat.getColor(context, R.color.white))
            } else {
                tvConfirmBadge.text = item.priceLabel
                tvConfirmBadge.setBackgroundResource(R.drawable.bg_badge_paid)
                tvConfirmBadge.setTextColor(ContextCompat.getColor(context, R.color.white))
            }

            ItemPhotoHelper.loadItemPhoto(
                context = context,
                imageView = ivConfirmItemImage,
                item = item,
                targetSizeDp = 54
            )

            setupDurationSelector()
            setupAcknowledgementSection()

            if (savedInstanceState != null) {
                isRestoringUiState = true
                val savedDurationMs = savedInstanceState.getLong(STATE_SELECTED_DURATION_MILLIS, -1L)
                if (savedDurationMs > 0L) {
                    chipByDurationMillis[savedDurationMs]?.isChecked = true
                }
                binding.cbBorrowAcknowledgement.isChecked = savedInstanceState.getBoolean(STATE_BORROWER_ACKNOWLEDGED, false)
                isRestoringUiState = false
                refreshAcknowledgementSummary()
            }

            btnCloseConfirm.setOnClickListener {
                dismiss()
            }

            btnSendBorrowRequest.setOnClickListener {
                val durationError = validateSelectionBeforeSubmit(
                    maxDurationLabel = item.maxDuration,
                    selectedOption = selectedDurationOption,
                    borrowerAcknowledged = true
                )
                if (durationError != null) {
                    tvDurationError.text = durationError
                    tvDurationError.visibility = View.VISIBLE
                    Toast.makeText(requireContext(), durationError, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                if (!cbBorrowAcknowledgement.isChecked) {
                    tvBorrowAcknowledgementError.text = ACKNOWLEDGEMENT_REQUIRED_ERROR
                    tvBorrowAcknowledgementError.visibility = View.VISIBLE
                    cbBorrowAcknowledgement.requestFocus()
                    Toast.makeText(requireContext(), ACKNOWLEDGEMENT_REQUIRED_ERROR, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                tvBorrowAcknowledgementError.visibility = View.GONE

                val note = etBorrowNote.text?.toString()?.trim().orEmpty()
                val pin = generateHandoverPin()

                btnSendBorrowRequest.isEnabled = false
                btnSendBorrowRequest.text = "Sending..."

                var createdExchange: ExchangeItem? = null
                var callbackSucceeded = false
                var passOpened = false

                fun showExchangePass(exchange: ExchangeItem) {
                    if (passOpened || !isAdded) return
                    passOpened = true
                    dismiss()
                    val passSheet = ExchangePassBottomSheetFragment.forExchange(exchange)
                    passSheet.show(parentFragmentManager, "ExchangePassSheet")
                }

                createdExchange = submitBorrowRequest(
                    item = item,
                    selectedOption = selectedDurationOption,
                    borrowerNote = note,
                    pin = pin,
                    borrowerAcknowledged = cbBorrowAcknowledgement.isChecked
                ) { success, errorMsg ->
                    if (!isAdded || _binding == null) return@submitBorrowRequest
                    if (success) {
                        callbackSucceeded = true
                        createdExchange?.let { showExchangePass(it) }
                    } else {
                        btnSendBorrowRequest.isEnabled = true
                        btnSendBorrowRequest.text = "Send Borrow Request"
                        Toast.makeText(
                            requireContext(),
                            errorMsg ?: "Unable to submit borrow request",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }

                if (callbackSucceeded && !passOpened) {
                    createdExchange?.let { showExchangePass(it) }
                }
            }
        }
    }

    private fun setupDurationSelector() {
        val context = requireContext()
        val options = availableDurationOptions(item.maxDuration)
        selectedDurationOption = null

        binding.tvMaxDurationBadge.text = formatMaxDurationBadgeText(item.maxDuration)
        binding.chipGroupBorrowDuration.removeAllViews()

        if (options.isEmpty()) {
            binding.tvMaxDurationBadge.setBackgroundResource(R.drawable.bg_badge_declined)
            binding.tvMaxDurationBadge.setTextColor(ContextCompat.getColor(context, R.color.status_declined_text))
            binding.tvDurationHint.visibility = View.GONE
            binding.tvDurationError.text = "Borrowing duration is unavailable for this listing."
            binding.tvDurationError.visibility = View.VISIBLE
            binding.btnSendBorrowRequest.isEnabled = false
            binding.btnSendBorrowRequest.alpha = 0.55f
            return
        }

        binding.tvMaxDurationBadge.setBackgroundResource(R.drawable.bg_badge_active)
        binding.tvMaxDurationBadge.setTextColor(ContextCompat.getColor(context, R.color.status_active_text))
        binding.tvDurationHint.visibility = View.VISIBLE
        binding.tvDurationHint.text = "Choose how long you need this item. Borrowing time starts after pickup handover."
        binding.tvDurationError.visibility = View.GONE
        binding.btnSendBorrowRequest.isEnabled = true
        binding.btnSendBorrowRequest.alpha = 1.0f

        val checkedBg = ContextCompat.getColor(context, R.color.chip_selected_bg)
        val uncheckedBg = ContextCompat.getColor(context, R.color.chip_bg)
        val checkedStroke = ContextCompat.getColor(context, R.color.chip_selected_bg)
        val uncheckedStroke = ContextCompat.getColor(context, R.color.chip_border)
        val checkedText = ContextCompat.getColor(context, R.color.white)
        val uncheckedText = ContextCompat.getColor(context, R.color.brand_navy)

        val states = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf()
        )
        val bgColors = ColorStateList(states, intArrayOf(checkedBg, uncheckedBg))
        val strokeColors = ColorStateList(states, intArrayOf(checkedStroke, uncheckedStroke))
        val textColors = ColorStateList(states, intArrayOf(checkedText, uncheckedText))
        val strokeWidthPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            1f,
            resources.displayMetrics
        )
        val cornerRadiusPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            16f,
            resources.displayMetrics
        )
        val chipShape = ShapeAppearanceModel.builder()
            .setAllCornerSizes(cornerRadiusPx)
            .build()

        val optionByChipId = mutableMapOf<Int, BorrowDurationOption>()
        val durationChipMap = mutableMapOf<Long, Chip>()
        options.forEach { option ->
            val chipDrawable = ChipDrawable.createFromAttributes(
                context,
                null,
                0,
                com.google.android.material.R.style.Widget_Material3_Chip_Filter
            )
            val chip = Chip(context).apply {
                setChipDrawable(chipDrawable)
                id = View.generateViewId()
                text = option.label
                isCheckable = true
                isClickable = true
                isCheckedIconVisible = true
                checkedIconTint = ColorStateList.valueOf(checkedText)
                chipBackgroundColor = bgColors
                chipStrokeColor = strokeColors
                chipStrokeWidth = strokeWidthPx
                shapeAppearanceModel = chipShape
                setTextColor(textColors)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            }
            optionByChipId[chip.id] = option
            durationChipMap[option.durationMillis] = chip
            binding.chipGroupBorrowDuration.addView(chip)
        }
        chipByDurationMillis = durationChipMap

        binding.chipGroupBorrowDuration.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull()
            val option = checkedId?.let { optionByChipId[it] }
            val previousOption = selectedDurationOption
            selectedDurationOption = option
            if (option != null) {
                binding.tvDurationError.visibility = View.GONE
                binding.tvDurationHint.text = "Agreed duration: ${option.agreedSummary}"
            } else {
                binding.tvDurationHint.text = "Choose how long you need this item. Borrowing time starts after pickup handover."
            }
            if (!isRestoringUiState &&
                shouldResetAcknowledgementOnDurationChange(
                    previousOption = previousOption,
                    newOption = option,
                    currentlyAcknowledged = binding.cbBorrowAcknowledgement.isChecked
                )
            ) {
                binding.cbBorrowAcknowledgement.isChecked = false
            }
            refreshAcknowledgementSummary()
        }
    }

    private fun setupAcknowledgementSection() {
        val fullText = "I confirm the details above and agree to the Terms & Conditions."
        val termsLabel = "Terms & Conditions"
        val start = fullText.indexOf(termsLabel)
        val linkColor = ContextCompat.getColor(requireContext(), R.color.brand_blue)
        val spannable = SpannableString(fullText)
        if (start >= 0) {
            spannable.setSpan(
                object : ClickableSpan() {
                    override fun onClick(widget: View) {
                        LegalDocumentActivity.openTermsAndConditions(requireContext())
                    }

                    override fun updateDrawState(ds: TextPaint) {
                        super.updateDrawState(ds)
                        ds.color = linkColor
                        ds.isUnderlineText = true
                        ds.isFakeBoldText = true
                    }
                },
                start,
                start + termsLabel.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }

        binding.tvBorrowAcknowledgementConsentText.text = spannable
        binding.tvBorrowAcknowledgementConsentText.movementMethod = LinkMovementMethod.getInstance()
        binding.tvBorrowAcknowledgementConsentText.highlightColor = Color.TRANSPARENT

        binding.cbBorrowAcknowledgement.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                binding.tvBorrowAcknowledgementError.visibility = View.GONE
            }
        }

        refreshAcknowledgementSummary()
    }

    private fun refreshAcknowledgementSummary() {
        _binding?.tvBorrowAcknowledgementSummary?.text = buildAcknowledgementSummary(item, selectedDurationOption)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        selectedDurationOption?.durationMillis?.let { outState.putLong(STATE_SELECTED_DURATION_MILLIS, it) }
        _binding?.cbBorrowAcknowledgement?.isChecked?.let {
            outState.putBoolean(STATE_BORROWER_ACKNOWLEDGED, it)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding?.let { b ->
            context?.let { ctx -> ItemPhotoHelper.clearGlide(ctx, b.ivConfirmItemImage) }
        }
        _binding = null
    }
}
