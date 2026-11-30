package com.borrowbuddy.app

import android.app.Activity
import android.app.TimePickerDialog
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.borrowbuddy.app.databinding.ActivityRequestItemBinding
import com.borrowbuddy.app.model.CampusRequestRepository
import com.borrowbuddy.app.model.GlanceRequest
import com.google.firebase.auth.FirebaseAuth
import java.util.Calendar

class RequestItemActivity : AppCompatActivity() {

    private lateinit var binding: ActivityRequestItemBinding
    private var quantity = 1
    private var customNeededByStr = "Today, 5:00 PM"

    private val auth by lazy { FirebaseAuth.getInstance() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRequestItemBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupHeader()
        setupQuantityControls()
        setupNeededByCustomPicker()
        setupPublishAction()
    }

    private fun setupHeader() {
        binding.btnBack.setOnClickListener {
            finish()
        }
    }

    private fun setupQuantityControls() {
        binding.tvQuantity.text = quantity.toString()

        binding.btnQtyMinus.setOnClickListener {
            if (quantity > 1) {
                quantity--
                binding.tvQuantity.text = quantity.toString()
            }
        }

        binding.btnQtyPlus.setOnClickListener {
            if (quantity < 10) {
                quantity++
                binding.tvQuantity.text = quantity.toString()
            }
        }
    }

    private fun setupNeededByCustomPicker() {
        binding.chipNeededCustom.setOnClickListener {
            val cal = Calendar.getInstance()
            TimePickerDialog(
                this,
                { _, hourOfDay, minute ->
                    val amPm = if (hourOfDay < 12) "AM" else "PM"
                    val hour12 = if (hourOfDay % 12 == 0) 12 else hourOfDay % 12
                    val minStr = if (minute < 10) "0$minute" else "$minute"
                    customNeededByStr = "Today, $hour12:$minStr $amPm"
                    binding.chipNeededCustom.text = customNeededByStr
                },
                cal.get(Calendar.HOUR_OF_DAY) + 1, 0, false
            ).show()
        }
    }

    private fun setupPublishAction() {
        binding.btnPublishRequest.setOnClickListener {
            handlePublish()
        }
    }

    private fun handlePublish() {
        val itemName = binding.etRequestItemName.text?.toString()?.trim().orEmpty()
        val neededAt = binding.etRequestNeededAt.text?.toString()?.trim().orEmpty()
        val description = binding.etRequestDescription.text?.toString()?.trim().orEmpty()

        // SUBMISSION VALIDATION: Only TWO fields are mandatory: Item Name & Needed At
        if (itemName.isEmpty()) {
            binding.etRequestItemName.error = "Please specify what item you need"
            binding.etRequestItemName.requestFocus()
            return
        }

        if (neededAt.isEmpty()) {
            binding.etRequestNeededAt.error = "Please enter where you need the item"
            binding.etRequestNeededAt.requestFocus()
            return
        }

        // Optional Category
        val category = when (binding.chipGroupRequestCategory.checkedChipId) {
            R.id.chipReqCatTech -> "TECH"
            R.id.chipReqCatBooks -> "BOOKS"
            R.id.chipReqCatLab -> "LAB"
            R.id.chipReqCatEvent -> "EVENT"
            R.id.chipReqCatStationery -> "STATIONERY"
            R.id.chipReqCatSports -> "SPORTS"
            else -> "" // Optional
        }

        // Optional Needed By
        val neededBy = when (binding.chipGroupNeededBy.checkedChipId) {
            R.id.chipNeededAsap -> "ASAP"
            R.id.chipNeeded2Hours -> "Within 2 Hours"
            R.id.chipNeededToday -> "Today"
            R.id.chipNeededTomorrow -> "Tomorrow"
            R.id.chipNeededCustom -> customNeededByStr
            else -> "ASAP"
        }

        // Expiration
        val expirationHours = when (binding.chipGroupExpiration.checkedChipId) {
            R.id.chipExp6h -> 6
            R.id.chipExp12h -> 12
            R.id.chipExp48h -> 48
            else -> 24 // 24 Hours default
        }

        val user = auth.currentUser
        if (user == null || user.uid.isBlank()) {
            Toast.makeText(this, "Please sign in to broadcast a request", Toast.LENGTH_SHORT).show()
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
            location = neededAt,
            item = itemName,
            avatarLetter = avatarLetter,
            description = description,
            category = category,
            quantity = quantity,
            neededBy = neededBy,
            expirationHours = expirationHours,
            state = CampusRequestRepository.STATE_ACTIVE,
            createdAt = now,
            requesterUid = user.uid
        )

        binding.btnPublishRequest.isEnabled = false
        binding.btnPublishRequest.text = "Publishing..."

        CampusRequestRepository.createRequest(glanceRequest) { success, createdRequest, errorMsg ->
            if (isFinishing || isDestroyed) return@createRequest
            if (success && createdRequest != null) {
                Toast.makeText(
                    this,
                    "Request for \"$itemName\" broadcasted to Glance feed!",
                    Toast.LENGTH_SHORT
                ).show()

                val resultIntent = Intent().apply {
                    putExtra("EXTRA_REQ_ID", createdRequest.id)
                    putExtra("EXTRA_REQ_NAME", createdRequest.name)
                    putExtra("EXTRA_REQ_ITEM", createdRequest.item)
                    putExtra("EXTRA_REQ_LOCATION", createdRequest.location)
                    putExtra("EXTRA_REQ_NEEDED_BY", createdRequest.neededBy)
                    putExtra("EXTRA_REQ_AVATAR", createdRequest.avatarLetter)
                    putExtra("EXTRA_REQ_DESC", createdRequest.description)
                    putExtra("EXTRA_REQ_QTY", createdRequest.quantity)
                    putExtra("EXTRA_REQ_EXP", createdRequest.expirationHours)
                    putExtra("EXTRA_REQ_STATE", createdRequest.state)
                    putExtra("EXTRA_REQ_CREATED_AT", createdRequest.createdAt)
                }
                setResult(Activity.RESULT_OK, resultIntent)
                finish()
            } else {
                binding.btnPublishRequest.isEnabled = true
                binding.btnPublishRequest.text = "Publish Request"
                Toast.makeText(
                    this,
                    errorMsg ?: "Failed to broadcast request. Please try again.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
}
