package com.borrowbuddy.app.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.borrowbuddy.app.R
import com.borrowbuddy.app.databinding.FragmentBottomSheetHelpRequestBinding
import com.borrowbuddy.app.model.CampusRequestRepository
import com.borrowbuddy.app.model.GlanceRequest
import com.google.android.material.bottomsheet.BottomSheetDialogFragment

class HelpRequestBottomSheetFragment @JvmOverloads constructor(
    private val request: GlanceRequest,
    private val onMarkFulfilled: ((GlanceRequest) -> Unit)? = null,
    private val onRequestExpired: ((GlanceRequest) -> Unit)? = null
) : BottomSheetDialogFragment() {

    private var _binding: FragmentBottomSheetHelpRequestBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentBottomSheetHelpRequestBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        bindRequestDetails()
        setupActions()
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null && isAdded) {
            refreshExpirationState()
        }
    }

    private fun bindRequestDetails() {
        binding.tvHelpAvatar.text = request.avatarLetter
        binding.tvHelpRequesterName.text = request.name
        binding.tvHelpItemName.text = request.item
        binding.tvHelpLocation.text = "Needed at: ${request.location}"
        binding.tvHelpNeededBy.text = "Needed by: ${request.neededBy}"

        if (request.description.isNotBlank()) {
            binding.tvHelpDescription.text = request.description
            binding.tvHelpDescription.visibility = View.VISIBLE
        } else {
            binding.tvHelpDescription.visibility = View.GONE
        }

        refreshExpirationState()

        binding.btnCloseHelpSheet.setOnClickListener {
            dismiss()
        }
    }

    private fun refreshExpirationState(nowMillis: Long = System.currentTimeMillis()) {
        val ctx = context ?: return
        val b = _binding ?: return

        if (CampusRequestRepository.isRequestExpired(request, nowMillis)) {
            b.tvHelpStatusBadge.text = "EXPIRED"
            b.tvHelpStatusBadge.setBackgroundResource(R.drawable.bg_badge_declined)
            b.tvHelpStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.status_declined_text))
            b.btnConfirmHelp.isEnabled = false
            b.btnConfirmHelp.text = "Request Expired"
            return
        }

        val remainingValidity = CampusRequestRepository.formatRemainingValidity(request, nowMillis)
        b.tvHelpStatusBadge.setBackgroundResource(R.drawable.bg_green_pill)
        b.tvHelpStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.status_borrowed_text))
        b.tvHelpStatusBadge.text = if (remainingValidity != null) {
            "Active • $remainingValidity"
        } else {
            "ACTIVE REQUEST"
        }
    }

    private fun setupActions() {
        binding.btnConfirmHelp.setOnClickListener {
            val now = System.currentTimeMillis()
            if (CampusRequestRepository.isRequestExpired(request, now)) {
                refreshExpirationState(now)
                Toast.makeText(
                    requireContext(),
                    "This request has expired and can no longer be fulfilled.",
                    Toast.LENGTH_SHORT
                ).show()
                onRequestExpired?.invoke(request)
                return@setOnClickListener
            }

            binding.layoutHelpSuccessState.visibility = View.VISIBLE
            binding.tvHelpSuccessMsg.text =
                "Awesome! We've notified ${request.name} that you can help with \"${request.item}\" at ${request.location}."
            binding.btnConfirmHelp.text = "Assistance Confirmed ✓"
            binding.btnConfirmHelp.isEnabled = false

            Toast.makeText(
                requireContext(),
                "Thank you for helping ${request.name}!",
                Toast.LENGTH_SHORT
            ).show()

            Handler(Looper.getMainLooper()).postDelayed({
                if (isAdded) dismiss()
            }, 2000)
        }

        binding.btnMarkFulfilled.setOnClickListener {
            Toast.makeText(
                requireContext(),
                "Request marked as fulfilled!",
                Toast.LENGTH_SHORT
            ).show()
            onMarkFulfilled?.invoke(request.copy(state = "FULFILLED"))
            dismiss()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
