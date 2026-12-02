package com.borrowbuddy.app

import android.app.Activity
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Filter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.borrowbuddy.app.adapter.SelectedPhotoAdapter
import com.borrowbuddy.app.databinding.ActivityListItemBinding
import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.CampusPickupLocation
import com.borrowbuddy.app.model.ItemRepository
import com.borrowbuddy.app.model.LocationVerificationStatus
import com.borrowbuddy.app.model.StudentProfileRepository
import com.borrowbuddy.app.util.CampusPickupLocationDirectory
import com.borrowbuddy.app.util.CloudinaryConfig
import com.borrowbuddy.app.util.CloudinaryUploader
import com.borrowbuddy.app.util.ItemPhotoHelper
import com.borrowbuddy.app.util.TimeManagementHelper
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class ListingAvailabilitySelection(
    val availabilityMode: String,
    val availableFromMillis: Long?,
    val availableUntilMillis: Long?
)

sealed class AvailabilityResolutionResult {
    data class Valid(val selection: ListingAvailabilitySelection) : AvailabilityResolutionResult()
    data class Invalid(val errorMessage: String) : AvailabilityResolutionResult()
}

class ListItemActivity : AppCompatActivity() {

    private lateinit var binding: ActivityListItemBinding
    private val selectedPhotos = mutableListOf<Uri>()
    private lateinit var photoAdapter: SelectedPhotoAdapter

    private val auth by lazy { FirebaseAuth.getInstance() }
    private val firestore by lazy { FirebaseFirestore.getInstance() }

    // Multi-Image Picker Launcher (enforcing maximum of 3 item photos)
    private val pickMultipleImagesLauncher =
        registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris: List<Uri>? ->
            if (!uris.isNullOrEmpty()) {
                val availableSlots = 3 - selectedPhotos.size
                if (availableSlots <= 0) {
                    Toast.makeText(this, "Maximum 3 photos allowed per listing", Toast.LENGTH_SHORT).show()
                    return@registerForActivityResult
                }
                val toAdd = uris.take(availableSlots)
                if (uris.size > availableSlots) {
                    Toast.makeText(this, "Only up to 3 photos can be selected", Toast.LENGTH_SHORT).show()
                }
                selectedPhotos.addAll(toAdd)
                photoAdapter.notifyDataSetChanged()
                binding.rvSelectedPhotos.visibility = View.VISIBLE
            }
        }

    // Pickup Location Selector State (sourced strictly from CampusPickupLocationDirectory)
    private val pickupLocations: List<CampusPickupLocation> = availablePickupLocations()
    private var selectedPickupLocation: CampusPickupLocation? = null

    // Availability State (backed by explicit java.time values, validated against current time on publish)
    private var selectedAvailabilityMode: String = CampusItem.AVAILABILITY_MODE_MANUAL
    private var availStartDate: LocalDate? = null
    private var availEndDate: LocalDate? = null
    private var availTimeDate: LocalDate? = null
    private var availStartTime: LocalTime? = null
    private var availEndTime: LocalTime? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityListItemBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupHeader()
        setupPhotoPicker()
        setupPricingToggle()
        setupAvailabilityControls(savedInstanceState)
        setupPickupLocationSelector(savedInstanceState?.getString(STATE_SELECTED_PICKUP_LOCATION_ID))
        setupPublishAction()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        selectedPickupLocation?.id?.let { locationId ->
            outState.putString(STATE_SELECTED_PICKUP_LOCATION_ID, locationId)
        }
        outState.putString(STATE_AVAILABILITY_MODE, selectedAvailabilityMode)
        availStartDate?.let { outState.putString(STATE_AVAIL_START_DATE, it.toString()) }
        availEndDate?.let { outState.putString(STATE_AVAIL_END_DATE, it.toString()) }
        availTimeDate?.let { outState.putString(STATE_AVAIL_TIME_DATE, it.toString()) }
        availStartTime?.let { outState.putString(STATE_AVAIL_START_TIME, it.toString()) }
        availEndTime?.let { outState.putString(STATE_AVAIL_END_TIME, it.toString()) }
    }

    private fun setupHeader() {
        binding.btnBack.setOnClickListener {
            finish()
        }
    }

    private fun setupPickupLocationSelector(restoredLocationId: String?) {
        val locationNames = pickupLocations.map { it.name }
        val adapter = object : ArrayAdapter<String>(
            this,
            android.R.layout.simple_list_item_1,
            locationNames
        ) {
            private val noOpFilter = object : Filter() {
                override fun performFiltering(constraint: CharSequence?): FilterResults {
                    return FilterResults().apply {
                        values = locationNames
                        count = locationNames.size
                    }
                }

                override fun publishResults(constraint: CharSequence?, results: FilterResults?) {
                    notifyDataSetChanged()
                }
            }

            override fun getFilter(): Filter = noOpFilter
        }

        binding.actvLendingLocation.apply {
            keyListener = null
            setAdapter(adapter)
            setOnClickListener { showDropDown() }
            setOnItemClickListener { _, _, position, _ ->
                val chosen = pickupLocations.getOrNull(position)
                val validated = CampusPickupLocationDirectory.getLocationById(chosen?.id)
                selectedPickupLocation = validated
                if (validated == null) {
                    setText("", false)
                    binding.tilLendingLocation.error = "Please select a valid campus pickup location"
                } else {
                    setText(validated.name, false)
                    binding.tilLendingLocation.error = null
                }
                binding.tvLocationVerificationNote.text = buildVerificationDisclosure(validated)
            }
        }

        val restored = CampusPickupLocationDirectory.getLocationById(restoredLocationId)
        if (restored != null) {
            selectedPickupLocation = restored
            binding.actvLendingLocation.setText(restored.name, false)
        }
        binding.tvLocationVerificationNote.text = buildVerificationDisclosure(selectedPickupLocation)
    }

    private fun setupPhotoPicker() {
        photoAdapter = SelectedPhotoAdapter(selectedPhotos) { position ->
            if (position in selectedPhotos.indices) {
                selectedPhotos.removeAt(position)
                photoAdapter.notifyItemRemoved(position)
                photoAdapter.notifyItemRangeChanged(position, selectedPhotos.size - position)
                if (selectedPhotos.isEmpty()) {
                    binding.rvSelectedPhotos.visibility = View.GONE
                }
            }
        }

        binding.rvSelectedPhotos.apply {
            layoutManager = LinearLayoutManager(this@ListItemActivity, LinearLayoutManager.HORIZONTAL, false)
            adapter = photoAdapter
        }

        binding.cardImagePicker.setOnClickListener {
            if (selectedPhotos.size >= 3) {
                Toast.makeText(this, "Maximum 3 photos reached. Remove a photo to replace.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            pickMultipleImagesLauncher.launch("image/*")
        }
    }

    private fun setupPricingToggle() {
        binding.rgPricing.setOnCheckedChangeListener { _, checkedId ->
            if (checkedId == R.id.rbPaid) {
                binding.layoutPaidInputs.visibility = View.VISIBLE
                binding.layoutFreeIndicator.visibility = View.GONE
            } else {
                binding.layoutPaidInputs.visibility = View.GONE
                binding.layoutFreeIndicator.visibility = View.VISIBLE
            }
        }
    }

    private fun setupAvailabilityControls(savedInstanceState: Bundle?) {
        val zoneId = ZoneId.systemDefault()
        val today = LocalDate.now(zoneId)

        selectedAvailabilityMode = ItemRepository.normalizeAvailabilityMode(
            savedInstanceState?.getString(STATE_AVAILABILITY_MODE)
        )
        availStartDate = parseSavedLocalDate(savedInstanceState?.getString(STATE_AVAIL_START_DATE)) ?: today
        availEndDate = parseSavedLocalDate(savedInstanceState?.getString(STATE_AVAIL_END_DATE)) ?: today.plusDays(3)
        availTimeDate = parseSavedLocalDate(savedInstanceState?.getString(STATE_AVAIL_TIME_DATE)) ?: today
        availStartTime = parseSavedLocalTime(savedInstanceState?.getString(STATE_AVAIL_START_TIME)) ?: LocalTime.of(9, 0)
        availEndTime = parseSavedLocalTime(savedInstanceState?.getString(STATE_AVAIL_END_TIME)) ?: LocalTime.of(17, 0)

        fun updateAvailabilityPickerVisibility(mode: String) {
            when (mode) {
                CampusItem.AVAILABILITY_MODE_TIME_WINDOW -> {
                    binding.layoutAvailTimePicker.visibility = View.VISIBLE
                    binding.layoutAvailDatePicker.visibility = View.GONE
                }
                CampusItem.AVAILABILITY_MODE_DATE_RANGE -> {
                    binding.layoutAvailTimePicker.visibility = View.GONE
                    binding.layoutAvailDatePicker.visibility = View.VISIBLE
                }
                else -> {
                    binding.layoutAvailTimePicker.visibility = View.GONE
                    binding.layoutAvailDatePicker.visibility = View.GONE
                }
            }
        }

        fun syncPickerLabels() {
            val dateFormatter = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.US)
            val timeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

            binding.btnAvailStartDate.text = "Start: ${availStartDate?.format(dateFormatter) ?: "Select"}"
            binding.btnAvailEndDate.text = "End: ${availEndDate?.format(dateFormatter) ?: "Select"}"
            binding.btnAvailTimeDate.text = "Date: ${availTimeDate?.format(dateFormatter) ?: "Select"}"
            binding.btnAvailStartTime.text = "From: ${availStartTime?.format(timeFormatter) ?: "Select"}"
            binding.btnAvailEndTime.text = "Until: ${availEndTime?.format(timeFormatter) ?: "Select"}"
        }

        when (selectedAvailabilityMode) {
            CampusItem.AVAILABILITY_MODE_TIME_WINDOW -> binding.rbAvailTime.isChecked = true
            CampusItem.AVAILABILITY_MODE_DATE_RANGE -> binding.rbAvailDate.isChecked = true
            else -> binding.rbAvailManual.isChecked = true
        }
        updateAvailabilityPickerVisibility(selectedAvailabilityMode)
        syncPickerLabels()

        binding.rgAvailability.setOnCheckedChangeListener { _, checkedId ->
            selectedAvailabilityMode = when (checkedId) {
                R.id.rbAvailTime -> CampusItem.AVAILABILITY_MODE_TIME_WINDOW
                R.id.rbAvailDate -> CampusItem.AVAILABILITY_MODE_DATE_RANGE
                else -> CampusItem.AVAILABILITY_MODE_MANUAL
            }
            binding.tvAvailabilityError.visibility = View.GONE
            updateAvailabilityPickerVisibility(selectedAvailabilityMode)
        }

        // Time Mode Pickers
        binding.btnAvailTimeDate.setOnClickListener {
            val initial = availTimeDate ?: today
            DatePickerDialog(
                this,
                { _, year, month, dayOfMonth ->
                    availTimeDate = LocalDate.of(year, month + 1, dayOfMonth)
                    binding.tvAvailabilityError.visibility = View.GONE
                    syncPickerLabels()
                },
                initial.year,
                initial.monthValue - 1,
                initial.dayOfMonth
            ).show()
        }

        binding.btnAvailStartTime.setOnClickListener {
            val initial = availStartTime ?: LocalTime.of(9, 0)
            TimePickerDialog(
                this,
                { _, hourOfDay, minute ->
                    availStartTime = LocalTime.of(hourOfDay, minute)
                    binding.tvAvailabilityError.visibility = View.GONE
                    syncPickerLabels()
                },
                initial.hour, initial.minute, false
            ).show()
        }

        binding.btnAvailEndTime.setOnClickListener {
            val initial = availEndTime ?: LocalTime.of(17, 0)
            TimePickerDialog(
                this,
                { _, hourOfDay, minute ->
                    availEndTime = LocalTime.of(hourOfDay, minute)
                    binding.tvAvailabilityError.visibility = View.GONE
                    syncPickerLabels()
                },
                initial.hour, initial.minute, false
            ).show()
        }

        // Date Mode Pickers
        binding.btnAvailStartDate.setOnClickListener {
            val initial = availStartDate ?: today
            DatePickerDialog(
                this,
                { _, year, month, dayOfMonth ->
                    availStartDate = LocalDate.of(year, month + 1, dayOfMonth)
                    binding.tvAvailabilityError.visibility = View.GONE
                    syncPickerLabels()
                },
                initial.year,
                initial.monthValue - 1,
                initial.dayOfMonth
            ).show()
        }

        binding.btnAvailEndDate.setOnClickListener {
            val initial = availEndDate ?: today.plusDays(3)
            DatePickerDialog(
                this,
                { _, year, month, dayOfMonth ->
                    availEndDate = LocalDate.of(year, month + 1, dayOfMonth)
                    binding.tvAvailabilityError.visibility = View.GONE
                    syncPickerLabels()
                },
                initial.year,
                initial.monthValue - 1,
                initial.dayOfMonth
            ).show()
        }
    }

    private fun parseSavedLocalDate(raw: String?): LocalDate? {
        return raw?.trim()?.takeIf { it.isNotEmpty() }?.let {
            try { LocalDate.parse(it) } catch (_: Exception) { null }
        }
    }

    private fun parseSavedLocalTime(raw: String?): LocalTime? {
        return raw?.trim()?.takeIf { it.isNotEmpty() }?.let {
            try { LocalTime.parse(it) } catch (_: Exception) { null }
        }
    }

    private fun setupPublishAction() {
        binding.btnPublishItem.setOnClickListener {
            handlePublish()
        }
    }

    private fun handlePublish() {
        val itemName = binding.etItemName.text?.toString()?.trim().orEmpty()
        val displayedLocationName = binding.actvLendingLocation.text?.toString()?.trim().orEmpty()
        val validPickupLocation = resolveValidPickupLocation(selectedPickupLocation, displayedLocationName)
        val description = binding.etDescription.text?.toString()?.trim().orEmpty()
        val brandModel = binding.etBrandModel.text?.toString()?.trim().orEmpty()

        // Mandatory Photo Check: At least one item photo required
        if (selectedPhotos.isEmpty()) {
            Toast.makeText(this, "Please upload at least one item photo", Toast.LENGTH_SHORT).show()
            binding.cardImagePicker.requestFocus()
            return
        }

        if (itemName.isEmpty()) {
            binding.etItemName.error = "Please enter item name"
            binding.etItemName.requestFocus()
            return
        }

        val currentAvailabilityMode = when (binding.rgAvailability.checkedRadioButtonId) {
            R.id.rbAvailTime -> CampusItem.AVAILABILITY_MODE_TIME_WINDOW
            R.id.rbAvailDate -> CampusItem.AVAILABILITY_MODE_DATE_RANGE
            R.id.rbAvailManual -> CampusItem.AVAILABILITY_MODE_MANUAL
            else -> selectedAvailabilityMode
        }
        val availabilityResult = resolveAvailabilitySelection(
            mode = currentAvailabilityMode,
            dateRangeStart = availStartDate,
            dateRangeEnd = availEndDate,
            timeWindowDate = availTimeDate,
            timeWindowStart = availStartTime,
            timeWindowEnd = availEndTime,
            nowMillis = System.currentTimeMillis()
        )
        if (availabilityResult is AvailabilityResolutionResult.Invalid) {
            binding.tvAvailabilityError.text = availabilityResult.errorMessage
            binding.tvAvailabilityError.visibility = View.VISIBLE
            binding.rgAvailability.requestFocus()
            Toast.makeText(this, availabilityResult.errorMessage, Toast.LENGTH_SHORT).show()
            return
        }
        binding.tvAvailabilityError.visibility = View.GONE
        val validAvailability = (availabilityResult as AvailabilityResolutionResult.Valid).selection

        if (validPickupLocation == null) {
            selectedPickupLocation = null
            binding.actvLendingLocation.setText("", false)
            binding.tvLocationVerificationNote.text = buildVerificationDisclosure(null)
            binding.tilLendingLocation.error = "Please select a valid campus pickup location"
            binding.tilLendingLocation.requestFocus()
            Toast.makeText(this, "Please select a valid campus pickup location", Toast.LENGTH_SHORT).show()
            return
        }
        binding.tilLendingLocation.error = null

        val isPaid = binding.rbPaid.isChecked
        val dailyPriceStr = binding.etDailyPrice.text?.toString()?.trim().orEmpty()
        if (isPaid && (dailyPriceStr.isEmpty() || (dailyPriceStr.toIntOrNull() ?: 0) <= 0)) {
            binding.etDailyPrice.error = "Please enter valid daily price"
            binding.etDailyPrice.requestFocus()
            return
        }

        val priceLabel = if (isPaid) "₹$dailyPriceStr/day" else "FREE"
        val depositStr = binding.etDepositPrice.text?.toString()?.trim().orEmpty().let {
            if (it.isNotEmpty()) "₹$it (Refundable)" else "None"
        }

        val category = when (binding.chipGroupCategory.checkedChipId) {
            R.id.chipCatBooks -> "BOOKS"
            R.id.chipCatLab -> "LAB"
            R.id.chipCatEvent -> "EVENT"
            R.id.chipCatStationery -> "STATIONERY"
            R.id.chipCatSports -> "SPORTS"
            R.id.chipCatBusiness -> "BUSINESS"
            R.id.chipCatCampus -> "CAMPUS"
            else -> "TECH"
        }

        val condition = when (binding.chipGroupCondition.checkedChipId) {
            R.id.chipCondBrandNew -> "Brand New"
            R.id.chipCondGood -> "Good"
            R.id.chipCondFair -> "Fair"
            R.id.chipCondNeedsAttention -> "Needs Attention"
            else -> "Like New"
        }

        val maxDuration = when (binding.chipGroupDuration.checkedChipId) {
            R.id.chipDurHours -> "A Few Hours"
            R.id.chipDur1Day -> "1 Day"
            R.id.chipDur3Days -> "Up to 3 days"
            R.id.chipDur1Week -> "1 Week"
            R.id.chipDurFlexible -> "Flexible"
            else -> "Up to 2 days"
        }

        val user = auth.currentUser
        if (user == null) {
            Toast.makeText(this, "You must be signed in to list an item", Toast.LENGTH_SHORT).show()
            return
        }

        val currentProfile = StudentProfileRepository.getCurrentUserProfile()
        val ownerUid = user.uid
        val ownerName = user.displayName?.ifBlank { currentProfile.fullName } ?: currentProfile.fullName
        val ownerCourse = if (currentProfile.department.isNotBlank() && currentProfile.yearSemester.isNotBlank()) {
            "${currentProfile.department} ${currentProfile.yearSemester}"
        } else {
            "IMSc.IT Sem 4"
        }

        val fullDescription = buildString {
            if (description.isNotEmpty()) append(description)
            if (brandModel.isNotEmpty()) {
                if (isNotEmpty()) append(" • ")
                append("Brand/Model: $brandModel")
            }
        }

        // Generate canonical Firestore document ID upfront
        val docRef = firestore.collection(ItemRepository.COLLECTION_ITEMS).document()
        val itemId = docRef.id

        // Lock publish button to prevent duplicate submissions
        binding.btnPublishItem.isEnabled = false
        binding.btnPublishItem.text = "Preparing photos..."

        // Launch lifecycle-scoped coroutine for background compression and sequential uploads
        lifecycleScope.launch {
            val uploadedUrls = mutableListOf<String>()
            val uploadedPublicIds = mutableListOf<String>()
            val tempFiles = mutableListOf<File>()

            try {
                val photosToUpload = selectedPhotos.take(3)
                for ((index, photoUri) in photosToUpload.withIndex()) {
                    binding.btnPublishItem.text = "Uploading photo ${index + 1} of ${photosToUpload.size}..."

                    val tempFile = withContext(Dispatchers.IO) {
                        ItemPhotoHelper.prepareUploadFileFromUri(this@ListItemActivity, photoUri, index)
                    }

                    if (tempFile == null) {
                        binding.btnPublishItem.isEnabled = true
                        binding.btnPublishItem.text = "Publish Listing"
                        Toast.makeText(
                            this@ListItemActivity,
                            "Unable to process photo ${index + 1} for upload.",
                            Toast.LENGTH_SHORT
                        ).show()
                        return@launch
                    }
                    tempFiles.add(tempFile)

                    val uploadResult = withContext(Dispatchers.IO) {
                        CloudinaryUploader.uploadImage(
                            file = tempFile,
                            preset = CloudinaryConfig.ITEM_UPLOAD_PRESET
                        )
                    }

                    if (uploadResult.isFailure) {
                        binding.btnPublishItem.isEnabled = true
                        binding.btnPublishItem.text = "Publish Listing"
                        val errorMsg = uploadResult.exceptionOrNull()?.message ?: "Upload failed"
                        Toast.makeText(
                            this@ListItemActivity,
                            "Failed to upload photo ${index + 1}: $errorMsg. Please retry.",
                            Toast.LENGTH_LONG
                        ).show()
                        return@launch
                    }

                    val payload = uploadResult.getOrThrow()
                    uploadedUrls.add(payload.secureUrl)
                    uploadedPublicIds.add(payload.publicId)
                }

                // Verify authenticated account has not switched during network operations
                val currentUidNow = auth.currentUser?.uid
                if (currentUidNow != ownerUid) {
                    binding.btnPublishItem.isEnabled = true
                    binding.btnPublishItem.text = "Publish Listing"
                    Toast.makeText(
                        this@ListItemActivity,
                        "Account switched during upload. Publication aborted.",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }

                // Verify that all uploaded URLs are valid HTTPS URLs
                if (uploadedUrls.isEmpty() || uploadedUrls.any { !it.startsWith("https://", ignoreCase = true) }) {
                    binding.btnPublishItem.isEnabled = true
                    binding.btnPublishItem.text = "Publish Listing"
                    Toast.makeText(
                        this@ListItemActivity,
                        "Uploaded photo URL validation failed. Please retry.",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }

                // Save primary photo to local device storage for instantaneous local access
                withContext(Dispatchers.IO) {
                    ItemPhotoHelper.saveItemPhotoFromUri(this@ListItemActivity, selectedPhotos.first(), itemId)
                }

                binding.btnPublishItem.text = "Publishing Listing..."

                val now = System.currentTimeMillis()
                val newItem = CampusItem(
                    id = itemId,
                    title = itemName,
                    description = if (fullDescription.isNotEmpty()) fullDescription else "Campus peer lending item.",
                    category = category,
                    priceLabel = priceLabel,
                    isFree = !isPaid,
                    pickupSpot = validPickupLocation.name,
                    ownerName = ownerName,
                    ownerUid = ownerUid,
                    rating = "★ 5.0",
                    imageUri = uploadedUrls.first(),
                    imageUris = uploadedUrls,
                    imagePublicIds = uploadedPublicIds,
                    drawableRes = 0,
                    department = currentProfile.department.ifBlank { "IMSc.IT" },
                    condition = condition,
                    maxDuration = maxDuration,
                    securityDeposit = depositStr,
                    completedLends = 0,
                    ownerCourse = ownerCourse,
                    createdAt = now,
                    isAvailable = true,
                    updatedAt = now,
                    pickupLocationId = validPickupLocation.id,
                    availabilityMode = validAvailability.availabilityMode,
                    availableFromMillis = validAvailability.availableFromMillis,
                    availableUntilMillis = validAvailability.availableUntilMillis
                )

                // Write complete item data to Firestore via ItemRepository
                ItemRepository.createItem(newItem) { success, errorMsg ->
                    if (isFinishing || isDestroyed) return@createItem
                    if (success) {
                        Toast.makeText(this@ListItemActivity, "Item \"$itemName\" listed successfully!", Toast.LENGTH_SHORT).show()

                        val resultIntent = Intent().apply {
                            putExtra("EXTRA_NEW_ITEM", newItem)
                            putExtra("EXTRA_NEW_ITEM_ID", newItem.id)
                            putExtra("EXTRA_NEW_ITEM_TITLE", newItem.title)
                            putExtra("EXTRA_NEW_ITEM_CATEGORY", newItem.category)
                            putExtra("EXTRA_NEW_ITEM_PRICE", newItem.priceLabel)
                            putExtra("EXTRA_NEW_ITEM_SPOT", newItem.pickupSpot)
                            putExtra("EXTRA_NEW_ITEM_FREE", newItem.isFree)
                            putExtra("EXTRA_NEW_ITEM_IMAGE", newItem.imageUri)
                            putExtra("EXTRA_NEW_ITEM_DESC", newItem.description)
                            putExtra("EXTRA_NEW_ITEM_COND", newItem.condition)
                            putExtra("EXTRA_NEW_ITEM_DUR", newItem.maxDuration)
                            putExtra("EXTRA_NEW_ITEM_DEP", newItem.securityDeposit)
                        }
                        setResult(Activity.RESULT_OK, resultIntent)
                        finish()
                    } else {
                        // Rollback local photo if write failed
                        ItemPhotoHelper.deleteItemPhoto(this@ListItemActivity, itemId)
                        binding.btnPublishItem.isEnabled = true
                        binding.btnPublishItem.text = "Publish Listing"
                        Toast.makeText(this@ListItemActivity, errorMsg ?: "Failed to publish listing. Please try again.", Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                // Clean up all temporary compressed cache files
                withContext(Dispatchers.IO) {
                    for (tempFile in tempFiles) {
                        try {
                            if (tempFile.exists()) tempFile.delete()
                        } catch (_: Exception) {}
                    }
                }
            }
        }
    }

    companion object {
        private const val STATE_SELECTED_PICKUP_LOCATION_ID = "state_selected_pickup_location_id"
        private const val STATE_AVAILABILITY_MODE = "state_availability_mode"
        private const val STATE_AVAIL_START_DATE = "state_avail_start_date"
        private const val STATE_AVAIL_END_DATE = "state_avail_end_date"
        private const val STATE_AVAIL_TIME_DATE = "state_avail_time_date"
        private const val STATE_AVAIL_START_TIME = "state_avail_start_time"
        private const val STATE_AVAIL_END_TIME = "state_avail_end_time"

        internal fun resolveAvailabilitySelection(
            mode: String,
            dateRangeStart: LocalDate?,
            dateRangeEnd: LocalDate?,
            timeWindowDate: LocalDate?,
            timeWindowStart: LocalTime?,
            timeWindowEnd: LocalTime?,
            nowMillis: Long,
            zoneId: ZoneId = ZoneId.systemDefault()
        ): AvailabilityResolutionResult {
            return when (mode) {
                CampusItem.AVAILABILITY_MODE_MANUAL -> {
                    AvailabilityResolutionResult.Valid(
                        ListingAvailabilitySelection(
                            availabilityMode = CampusItem.AVAILABILITY_MODE_MANUAL,
                            availableFromMillis = null,
                            availableUntilMillis = null
                        )
                    )
                }
                CampusItem.AVAILABILITY_MODE_DATE_RANGE -> {
                    if (dateRangeStart == null || dateRangeEnd == null) {
                        return AvailabilityResolutionResult.Invalid(
                            "Please select both start and end dates"
                        )
                    }
                    if (dateRangeEnd.isBefore(dateRangeStart)) {
                        return AvailabilityResolutionResult.Invalid(
                            "End date must be on or after start date"
                        )
                    }
                    val startMillis = TimeManagementHelper.startOfLocalDayMillis(dateRangeStart, zoneId)
                    val endMillis = TimeManagementHelper.endOfLocalDayMillis(dateRangeEnd, zoneId)
                    val validationError = TimeManagementHelper.validateAvailabilityWindow(
                        availableFromMillis = startMillis,
                        availableUntilMillis = endMillis,
                        nowMillis = nowMillis
                    )
                    if (validationError != null) {
                        AvailabilityResolutionResult.Invalid(validationError)
                    } else {
                        AvailabilityResolutionResult.Valid(
                            ListingAvailabilitySelection(
                                availabilityMode = CampusItem.AVAILABILITY_MODE_DATE_RANGE,
                                availableFromMillis = startMillis,
                                availableUntilMillis = endMillis
                            )
                        )
                    }
                }
                CampusItem.AVAILABILITY_MODE_TIME_WINDOW -> {
                    if (timeWindowDate == null || timeWindowStart == null || timeWindowEnd == null) {
                        return AvailabilityResolutionResult.Invalid(
                            "Please select date, start time, and end time"
                        )
                    }
                    if (!timeWindowEnd.isAfter(timeWindowStart)) {
                        return AvailabilityResolutionResult.Invalid(
                            "End time must be after start time"
                        )
                    }
                    val startMillis = TimeManagementHelper.localDateTimeMillis(timeWindowDate, timeWindowStart, zoneId)
                    val endMillis = TimeManagementHelper.localDateTimeMillis(timeWindowDate, timeWindowEnd, zoneId)
                    val validationError = TimeManagementHelper.validateAvailabilityWindow(
                        availableFromMillis = startMillis,
                        availableUntilMillis = endMillis,
                        nowMillis = nowMillis
                    )
                    if (validationError != null) {
                        AvailabilityResolutionResult.Invalid(validationError)
                    } else {
                        AvailabilityResolutionResult.Valid(
                            ListingAvailabilitySelection(
                                availabilityMode = CampusItem.AVAILABILITY_MODE_TIME_WINDOW,
                                availableFromMillis = startMillis,
                                availableUntilMillis = endMillis
                            )
                        )
                    }
                }
                else -> {
                    AvailabilityResolutionResult.Invalid("Unsupported availability mode: $mode")
                }
            }
        }

        internal fun availablePickupLocations(): List<CampusPickupLocation> {
            return CampusPickupLocationDirectory.getAllLocations()
        }

        internal fun resolveValidPickupLocation(
            selected: CampusPickupLocation?,
            displayedName: String?
        ): CampusPickupLocation? {
            val canonical = CampusPickupLocationDirectory.getLocationById(selected?.id) ?: return null
            val normalizedText = displayedName?.trim().orEmpty()
            return if (normalizedText == canonical.name) canonical else null
        }

        internal fun buildVerificationDisclosure(selected: CampusPickupLocation?): String {
            return when (selected?.verificationStatus) {
                LocationVerificationStatus.MAP_ESTIMATED ->
                    "Preliminary map-based campus location (not yet field-verified on-site)."
                LocationVerificationStatus.FIELD_VERIFIED ->
                    "Field-verified campus pickup point."
                LocationVerificationStatus.UNVERIFIED ->
                    "Location verification pending on-site confirmation."
                null ->
                    "Preliminary map-based campus locations (not yet field-verified on-site)."
            }
        }
    }
}
