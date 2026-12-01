package com.borrowbuddy.app.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import com.borrowbuddy.app.R
import com.borrowbuddy.app.databinding.FragmentBottomSheetPostRequestBinding
import com.borrowbuddy.app.model.CampusRequestRepository
import com.borrowbuddy.app.model.GlanceRequest
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.firebase.auth.FirebaseAuth

class PostRequestBottomSheetFragment(
    private val onRequestPosted: (GlanceRequest) -> Unit
) : BottomSheetDialogFragment() {

    private var _binding: FragmentBottomSheetPostRequestBinding? = null
    private val binding get() = _binding!!

    private val auth by lazy { FirebaseAuth.getInstance() }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentBottomSheetPostRequestBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.btnBroadcastRequest.setOnClickListener {
            handleBroadcast()
        }
    }

    private fun handleBroadcast() {
        val item = binding.etRequestItem.text?.toString()?.trim().orEmpty()
        val location = binding.etRequestLocation.text?.toString()?.trim().orEmpty()

        if (item.isEmpty()) {
            binding.etRequestItem.error = "Please specify what you need"
            binding.etRequestItem.requestFocus()
            return
        }

        if (location.isEmpty()) {
            binding.etRequestLocation.error = "Please specify where you are"
            binding.etRequestLocation.requestFocus()
            return
        }

        val user = auth.currentUser
        if (user == null || user.uid.isBlank()) {
            Toast.makeText(requireContext(), "Please sign in to broadcast a request", Toast.LENGTH_SHORT).show()
            return
        }

        val displayName = user.displayName
        val userName = if (!displayName.isNullOrBlank()) {
            displayName.split(" ").firstOrNull() ?: displayName
        } else {
            "Student"
        }
        val avatarLetter = userName.firstOrNull()?.toString()?.uppercase() ?: "S"

        val now = System.currentTimeMillis()
        val glanceRequest = GlanceRequest(
            id = "",
            name = userName,
            location = location,
            item = item,
            avatarLetter = avatarLetter,
            state = CampusRequestRepository.STATE_ACTIVE,
            createdAt = now,
            requesterUid = user.uid
        )

        binding.btnBroadcastRequest.isEnabled = false
        binding.btnBroadcastRequest.text = "Broadcasting..."

        CampusRequestRepository.createRequest(glanceRequest) { success, createdRequest, errorMsg ->
            if (!isAdded || _binding == null) return@createRequest
            if (success && createdRequest != null) {
                Toast.makeText(
                    requireContext(),
                    "Request broadcasted! It now appears in the live Glance banner.",
                    Toast.LENGTH_LONG
                ).show()
                onRequestPosted(createdRequest)
                dismiss()
            } else {
                binding.btnBroadcastRequest.isEnabled = true
                binding.btnBroadcastRequest.text = "Broadcast Request"
                Toast.makeText(
                    requireContext(),
                    errorMsg ?: "Failed to broadcast request. Please try again.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
