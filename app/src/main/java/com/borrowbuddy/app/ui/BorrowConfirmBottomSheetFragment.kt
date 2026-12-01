package com.borrowbuddy.app.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.borrowbuddy.app.R
import com.borrowbuddy.app.databinding.FragmentBottomSheetBorrowConfirmBinding
import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.util.ItemPhotoHelper
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

class BorrowConfirmBottomSheetFragment(
    private val item: CampusItem
) : BottomSheetDialogFragment() {

    private var _binding: FragmentBottomSheetBorrowConfirmBinding? = null
    private val binding get() = _binding!!

    private var selectedReturnTime = "Today, 5:00 PM"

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
            tvConfirmPickupSpot.text = item.pickupSpot

            if (item.isFree) {
                tvConfirmBadge.text = "FREE"
                tvConfirmBadge.setBackgroundResource(R.drawable.bg_badge_free)
                tvConfirmBadge.setTextColor(ContextCompat.getColor(context, R.color.white))
            } else {
                tvConfirmBadge.text = item.priceLabel
                tvConfirmBadge.setBackgroundResource(R.drawable.bg_badge_paid)
                tvConfirmBadge.setTextColor(ContextCompat.getColor(context, R.color.white))
            }

            // Image: remote Cloudinary HTTPS via Glide, local on-device file, or drawable fallback
            ItemPhotoHelper.loadItemPhoto(
                context = context,
                imageView = ivConfirmItemImage,
                item = item,
                targetSizeDp = 54
            )

            // Chips selection
            val chips = listOf(
                chipReturnToday5pm to "Today, 5:00 PM",
                chipReturnTomorrow to "Tomorrow, 12:00 PM",
                chipReturn3Days to "In 3 Days"
            )

            chips.forEach { (chipView, timeLabel) ->
                chipView.setOnClickListener {
                    selectedReturnTime = timeLabel
                    updateChipsUI(chips, timeLabel)
                }
            }

            btnCloseConfirm.setOnClickListener {
                dismiss()
            }

            btnSendBorrowRequest.setOnClickListener {
                val note = etBorrowNote.text?.toString()?.trim().orEmpty()
                val pin = (1000 + kotlin.random.Random.nextInt(9000)).toString()

                btnSendBorrowRequest.isEnabled = false
                btnSendBorrowRequest.text = "Sending..."

                var createdExchange: com.borrowbuddy.app.model.ExchangeItem? = null
                var callbackSucceeded = false
                var passOpened = false

                fun showExchangePass(exchange: com.borrowbuddy.app.model.ExchangeItem) {
                    if (passOpened || !isAdded) return
                    passOpened = true
                    dismiss()
                    val passSheet = ExchangePassBottomSheetFragment.forExchange(exchange)
                    passSheet.show(parentFragmentManager, "ExchangePassSheet")
                }

                createdExchange = com.borrowbuddy.app.model.ExchangeRepository.addBorrowRequest(
                    item = item,
                    returnTime = selectedReturnTime,
                    borrowerNote = note,
                    pin = pin
                ) { success, errorMsg ->
                    if (!isAdded || _binding == null) return@addBorrowRequest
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
                    showExchangePass(createdExchange)
                }
            }
        }
    }

    private fun updateChipsUI(chips: List<Pair<TextView, String>>, selected: String) {
        val context = context ?: return
        chips.forEach { (chip, label) ->
            if (label == selected) {
                chip.setBackgroundResource(R.drawable.bg_chip_selected)
                chip.setTextColor(ContextCompat.getColor(context, R.color.white))
            } else {
                chip.setBackgroundResource(R.drawable.bg_chip_unselected)
                chip.setTextColor(ContextCompat.getColor(context, R.color.brand_navy))
            }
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
