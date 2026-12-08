package com.borrowbuddy.app.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import com.borrowbuddy.app.MainActivity
import com.borrowbuddy.app.databinding.FragmentBottomSheetExchangePassBinding
import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.ExchangeItem
import com.borrowbuddy.app.model.ExchangeRepository
import com.borrowbuddy.app.model.ExchangeStatus
import com.borrowbuddy.app.util.CampusLocationResolver
import com.borrowbuddy.app.util.QRCodeHelper
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

class ExchangePassBottomSheetFragment(
    private val item: CampusItem = CampusItem(),
    private val returnTime: String = "",
    private val borrowerNote: String = "",
    private val fixedPin: String? = null,
    private val exchangeId: String = item.id,
    private val targetCategory: String = "PENDING"
) : BottomSheetDialogFragment() {

    companion object {
        private const val ARG_EXCHANGE_ID = "arg_exchange_id"
        private const val ARG_FIXED_PIN = "arg_fixed_pin"
        private const val ARG_TARGET_CATEGORY = "arg_target_category"
        private const val ARG_TITLE = "arg_title"
        private const val ARG_PICKUP_SPOT = "arg_pickup_spot"
        private const val ARG_OWNER_NAME = "arg_owner_name"
        private const val ARG_RETURN_TIME = "arg_return_time"
        private const val ARG_DUE_LABEL = "arg_due_label"
        private const val ARG_AGREED_DURATION = "arg_agreed_duration"
        private const val RETURN_TIME_UNAVAILABLE = "Return time unavailable"

        fun forExchange(exchange: ExchangeItem): ExchangePassBottomSheetFragment {
            val timeInfo = ExchangeTimePresenter.buildDisplayInfo(exchange)
            val destinationCategory = when (timeInfo.effectiveStatus) {
                ExchangeStatus.AWAITING_RESPONSE -> "PENDING"
                ExchangeStatus.ACCEPTED,
                ExchangeStatus.HANDOVER_PENDING,
                ExchangeStatus.BORROWED,
                ExchangeStatus.RETURN_PENDING,
                ExchangeStatus.OVERDUE -> "ACTIVE"
                else -> "HISTORY"
            }
            val campusItem = CampusItem(
                id = exchange.id,
                title = exchange.title,
                pickupSpot = exchange.pickupSpot,
                ownerName = exchange.ownerName,
                department = exchange.ownerDept,
                isFree = exchange.isFree,
                priceLabel = exchange.priceLabel
            )
            val resolvedReturnTime = timeInfo.formattedDueDateTime
                ?: timeInfo.detailReturnValue.ifBlank { RETURN_TIME_UNAVAILABLE }
            return ExchangePassBottomSheetFragment(
                item = campusItem,
                returnTime = resolvedReturnTime,
                borrowerNote = exchange.borrowerNote,
                fixedPin = exchange.pin,
                exchangeId = exchange.id,
                targetCategory = destinationCategory
            ).apply {
                arguments = Bundle().apply {
                    putString(ARG_EXCHANGE_ID, exchange.id)
                    putString(ARG_FIXED_PIN, exchange.pin)
                    putString(ARG_TARGET_CATEGORY, destinationCategory)
                    putString(ARG_TITLE, exchange.title)
                    putString(ARG_PICKUP_SPOT, exchange.pickupSpot)
                    putString(ARG_OWNER_NAME, exchange.ownerName)
                    putString(ARG_RETURN_TIME, resolvedReturnTime)
                    putString(ARG_DUE_LABEL, timeInfo.passDueDisplayText)
                    timeInfo.passAgreedDurationText?.let { putString(ARG_AGREED_DURATION, it) }
                }
            }
        }
    }

    private var _binding: FragmentBottomSheetExchangePassBinding? = null
    private val binding get() = _binding!!
    private var resolvedExchangeId: String = ""
    private var resolvedOwnerName: String = ""
    private var resolvedZoneName: String = ""
    private var repoListener: (() -> Unit)? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentBottomSheetExchangePassBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        with(binding) {
            resolvedExchangeId = (arguments?.getString(ARG_EXCHANGE_ID) ?: exchangeId).trim()
            val initialArgPin = (arguments?.getString(ARG_FIXED_PIN) ?: fixedPin)?.trim().orEmpty()
            val resolvedTitle = arguments?.getString(ARG_TITLE) ?: item.title
            val resolvedPickupSpot = arguments?.getString(ARG_PICKUP_SPOT) ?: item.pickupSpot
            resolvedOwnerName = arguments?.getString(ARG_OWNER_NAME) ?: item.ownerName
            val resolvedReturnTime = (arguments?.getString(ARG_RETURN_TIME) ?: returnTime)
                .ifBlank { RETURN_TIME_UNAVAILABLE }
            val resolvedDueLabel = arguments?.getString(ARG_DUE_LABEL)
                ?: if (resolvedReturnTime == RETURN_TIME_UNAVAILABLE) {
                    RETURN_TIME_UNAVAILABLE
                } else {
                    "Due: $resolvedReturnTime"
                }
            val resolvedAgreedDuration = arguments?.getString(ARG_AGREED_DURATION)
            val resolvedCategory = arguments?.getString(ARG_TARGET_CATEGORY) ?: targetCategory

            resolvedZoneName = CampusLocationResolver.sanitizePickupSpotForDisplay(resolvedPickupSpot)

            tvPassItemTitle.text = resolvedTitle
            tvPassDueTime.text = resolvedDueLabel
            tvPassSpot.text = "Handover Spot: $resolvedZoneName"

            if (!resolvedAgreedDuration.isNullOrBlank()) {
                tvPassAgreedDuration.text = resolvedAgreedDuration
                tvPassAgreedDuration.visibility = View.VISIBLE
            } else {
                tvPassAgreedDuration.visibility = View.GONE
            }

            val initialPin = initialArgPin.ifBlank {
                ExchangeRepository.getCachedBorrowPin(resolvedExchangeId).orEmpty()
            }
            val initialPayload = QRCodeHelper.buildHandoverPayload(resolvedExchangeId, initialPin)

            if (initialPayload != null) {
                renderHandoverPass(initialPin, initialPayload)
            } else if (resolvedExchangeId.isBlank()) {
                renderUnavailablePass(
                    "Unable to generate handover pass: missing exchange ID or PIN.",
                    showToast = true
                )
            } else {
                ivHandoverQR.setImageDrawable(null)
                tvHandoverPin.text = "Loading PIN..."
                tvHandoverInstructions.text =
                    "Loading your private handover pass..."

                val listener: () -> Unit = {
                    if (isAdded && _binding != null) {
                        val hydratedPin = ExchangeRepository.getCachedBorrowPin(resolvedExchangeId).orEmpty()
                        val hydratedPayload = QRCodeHelper.buildHandoverPayload(resolvedExchangeId, hydratedPin)
                        if (hydratedPayload != null) {
                            view.post {
                                if (isAdded && _binding != null) {
                                    renderHandoverPass(hydratedPin, hydratedPayload)
                                }
                            }
                        }
                    }
                }
                repoListener = listener
                ExchangeRepository.registerListener(listener)

                ExchangeRepository.fetchHandoverPinForBorrower(resolvedExchangeId) { fetchedPin, errorMsg ->
                    view.post {
                        if (!isAdded || _binding == null) return@post
                        val fetchedPayload = fetchedPin?.let {
                            QRCodeHelper.buildHandoverPayload(resolvedExchangeId, it)
                        }
                        if (fetchedPin != null && fetchedPayload != null) {
                            renderHandoverPass(fetchedPin, fetchedPayload)
                        } else {
                            renderUnavailablePass(
                                errorMsg ?: "Unable to display handover pass because the 4-digit PIN is unavailable right now.",
                                showToast = true
                            )
                        }
                    }
                }
            }

            btnClosePass.setOnClickListener {
                dismiss()
            }

            // "View in Exchanges" switches to the Exchanges tab and highlights the relevant category
            btnViewInExchanges.setOnClickListener {
                dismiss()
                ExchangesFragment.navigateTo(com.borrowbuddy.app.model.ExchangeType.BORROW, resolvedCategory)
                (activity as? MainActivity)?.navigateToTab(3)
            }
        }
    }

    private fun renderHandoverPass(pin: String, qrPayload: String) {
        val currentBinding = _binding ?: return
        currentBinding.tvHandoverPin.text = "PIN: $pin"
        val qrBitmap = QRCodeHelper.generateHandoverQR(qrPayload, size = 400)
        currentBinding.ivHandoverQR.setImageBitmap(qrBitmap)
        currentBinding.tvHandoverInstructions.text =
            "Show this QR to $resolvedOwnerName at $resolvedZoneName during pickup & return to verify handover."
    }

    private fun renderUnavailablePass(message: String, showToast: Boolean) {
        val currentBinding = _binding ?: return
        currentBinding.ivHandoverQR.setImageDrawable(null)
        currentBinding.tvHandoverPin.text = "PIN Unavailable"
        currentBinding.tvHandoverInstructions.text = message
        if (showToast && isAdded) {
            Toast.makeText(
                requireContext(),
                message,
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onDestroyView() {
        repoListener?.let { ExchangeRepository.unregisterListener(it) }
        repoListener = null
        super.onDestroyView()
        _binding = null
    }
}
