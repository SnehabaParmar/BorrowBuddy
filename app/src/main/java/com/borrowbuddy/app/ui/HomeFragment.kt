package com.borrowbuddy.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.borrowbuddy.app.MainActivity
import com.borrowbuddy.app.R
import com.borrowbuddy.app.adapter.CampusItemAdapter
import com.borrowbuddy.app.databinding.FragmentHomeBinding
import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.CampusRequestRepository
import com.borrowbuddy.app.model.ExchangeRepository
import com.borrowbuddy.app.model.GlanceRequest
import com.borrowbuddy.app.model.ItemRepository
import com.borrowbuddy.app.model.NotificationRepository
import com.borrowbuddy.app.util.CampusLocationHelper
import com.borrowbuddy.app.util.CampusLocationResolver
import com.borrowbuddy.app.util.DeviceLocationManager
import com.borrowbuddy.app.util.DeviceLocationResult
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class HomeFragment : Fragment() {

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    private val auth by lazy { FirebaseAuth.getInstance() }
    private val firestore by lazy { FirebaseFirestore.getInstance() }

    private lateinit var itemAdapter: CampusItemAdapter
    private val cachedFeedItems = mutableListOf<CampusItem>()
    private val allItems = mutableListOf<CampusItem>()
    private val displayedItems = mutableListOf<CampusItem>()

    private var feedRegistration: ListenerRegistration? = null
    private var requestRegistration: ListenerRegistration? = null
    private val exchangeListener: () -> Unit = {
        activity?.runOnUiThread {
            if (_binding != null && isAdded) {
                refreshAvailableItemsFromCache()
                applyFilters(forceAdapterRefresh = false)
            }
        }
    }
    private val notificationListener: () -> Unit = {
        activity?.runOnUiThread {
            updateNotificationBadge()
        }
    }
    private var isFeedLoading: Boolean = true
    private var feedError: Exception? = null
    private var lastToastErrorMessage: String? = null

    // Transient in-memory foreground device coordinates (never stored persistently)
    private var deviceLatitude: Double? = null
    private var deviceLongitude: Double? = null
    private var latestLocationResult: DeviceLocationResult? = null
    private var lastDisplayedDistanceLabels: Map<String, String> = emptyMap()
    private var locationFetchJob: Job? = null
    private var isPermissionPermanentlyDenied: Boolean = false

    // Live Glance banner requests from Firestore campus_requests (5-second rotation)
    private val glanceRequests = mutableListOf<GlanceRequest>()
    private val fulfilledRequestIds = mutableSetOf<String>()
    private var currentGlanceIndex = 0
    private val glanceHandler = Handler(Looper.getMainLooper())
    private val glanceRunnable = object : Runnable {
        override fun run() {
            if (_binding != null) {
                val activeRequests = pruneExpiredGlanceRequests()
                if (activeRequests.isEmpty()) {
                    currentGlanceIndex = 0
                    binding.cardGlance.visibility = View.GONE
                    return
                }
                if (activeRequests.size == 1) {
                    currentGlanceIndex = 0
                    updateGlanceCard(activeRequests[0], 0)
                    return
                }
                currentGlanceIndex = (currentGlanceIndex + 1) % activeRequests.size
                updateGlanceCard(activeRequests[currentGlanceIndex], currentGlanceIndex)
                glanceHandler.postDelayed(this, 5000)
            }
        }
    }

    private var selectedCategory: String? = null
    private var filterCriteria = FilterCriteria(price = "ALL", department = "ALL", zone = "ALL")
    private var selectedFilterChip: String = "ALL" // ALL, FREE, PAID, IMBA, IMSC

    // Permission launcher for foreground location (invoked only by user action on banner)
    private val locationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
            val ctx = context
            val fineGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] ?: false
            val coarseGranted = permissions[Manifest.permission.ACCESS_COARSE_LOCATION] ?: false
            val granted = fineGranted || coarseGranted ||
                (ctx != null && DeviceLocationManager.hasLocationPermission(ctx))

            if (granted) {
                isPermissionPermanentlyDenied = false
                refreshDeviceLocation()
            } else {
                clearTransientLocationState(DeviceLocationResult.PermissionRequired)
                isPermissionPermanentlyDenied = !shouldShowAnyLocationRationale()
                updateLocationStatusBanner()
                applyFilters(forceAdapterRefresh = false)
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupGreeting()
        setupGlanceCard()
        setupRecyclerView()
        setupSearchAndFilters()
        setupCategoryTiles()
        setupNotifications()
        setupLocation()
        observeFirestoreItems()
        observeCampusRequests()
    }

    private fun setupGreeting() {
        val user = auth.currentUser
        val displayName = user?.displayName
        if (!displayName.isNullOrBlank()) {
            val firstName = displayName.split(" ").firstOrNull() ?: displayName
            binding.tvGreeting.text = "Hello, $firstName!"
        } else {
            binding.tvGreeting.text = "Hello, Harsh!"
        }

        user?.uid?.let { uid ->
            firestore.collection("users").document(uid).get()
                .addOnSuccessListener { document ->
                    if (_binding != null && document.exists()) {
                        val name = document.getString("name")
                        if (!name.isNullOrBlank()) {
                            val firstName = name.split(" ").firstOrNull() ?: name
                            binding.tvGreeting.text = "Hello, $firstName!"
                        }
                    }
                }
        }
    }

    companion object {
        internal fun buildGlanceTimingText(
            request: GlanceRequest,
            nowMillis: Long = System.currentTimeMillis()
        ): String? {
            val neededByPart = request.neededBy.trim().takeIf { it.isNotEmpty() }?.let { "Needed by $it" }
            val expiresPart = CampusRequestRepository.formatRemainingValidity(request, nowMillis)
            val parts = listOfNotNull(neededByPart, expiresPart)
            return parts.takeIf { it.isNotEmpty() }?.joinToString(" • ")
        }
    }

    private fun pruneExpiredGlanceRequests(nowMillis: Long = System.currentTimeMillis()): List<GlanceRequest> {
        val active = CampusRequestRepository.normalizeActiveRequests(glanceRequests, nowMillis)
            .filter { it.id !in fulfilledRequestIds }
        if (active != glanceRequests) {
            glanceRequests.clear()
            glanceRequests.addAll(active)
        }
        return active
    }

    private fun refreshVisibleGlanceRequests(nowMillis: Long = System.currentTimeMillis()) {
        if (_binding == null) return
        glanceHandler.removeCallbacks(glanceRunnable)
        val activeRequests = pruneExpiredGlanceRequests(nowMillis)
        if (activeRequests.isEmpty()) {
            currentGlanceIndex = 0
            binding.cardGlance.visibility = View.GONE
            return
        }
        currentGlanceIndex %= activeRequests.size
        updateGlanceCard(activeRequests[currentGlanceIndex], currentGlanceIndex)
        if (activeRequests.size > 1) {
            glanceHandler.postDelayed(glanceRunnable, 5000)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupGlanceCard() {
        refreshVisibleGlanceRequests()

        binding.btnGlanceHelp.setOnClickListener {
            val now = System.currentTimeMillis()
            val previousCandidate = glanceRequests.getOrNull(currentGlanceIndex)
            val currentActive = pruneExpiredGlanceRequests(now)

            if (previousCandidate != null && !CampusRequestRepository.isRequestActive(previousCandidate, now)) {
                Toast.makeText(
                    requireContext(),
                    "This request has expired and is no longer active.",
                    Toast.LENGTH_SHORT
                ).show()
                refreshVisibleGlanceRequests(now)
                return@setOnClickListener
            }

            if (currentActive.isEmpty()) {
                refreshVisibleGlanceRequests(now)
                Toast.makeText(
                    requireContext(),
                    "This request has expired and is no longer active.",
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }

            val req = currentActive[currentGlanceIndex % currentActive.size]
            if (!CampusRequestRepository.isRequestActive(req, now)) {
                refreshVisibleGlanceRequests(now)
                Toast.makeText(
                    requireContext(),
                    "This request has expired and is no longer active.",
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }

            val helpSheet = HelpRequestBottomSheetFragment(
                request = req,
                onMarkFulfilled = { fulfilledReq ->
                    fulfilledRequestIds.add(fulfilledReq.id)
                    CampusRequestRepository.markRequestFulfilled(fulfilledReq)
                    val idx = glanceRequests.indexOfFirst { it.id == fulfilledReq.id }
                    if (idx != -1) {
                        glanceRequests[idx] = fulfilledReq
                    }
                    refreshVisibleGlanceRequests()
                },
                onRequestExpired = { expiredReq ->
                    glanceRequests.removeAll { it.id == expiredReq.id }
                    refreshVisibleGlanceRequests()
                }
            )
            helpSheet.show(childFragmentManager, "HelpRequestSheet")
        }

        // Pause auto-rotation when touched/swiped, resume on release
        binding.cardGlance.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    glanceHandler.removeCallbacks(glanceRunnable)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val activeCount = pruneExpiredGlanceRequests().size
                    if (activeCount > 1) {
                        glanceHandler.removeCallbacks(glanceRunnable)
                        glanceHandler.postDelayed(glanceRunnable, 5000)
                    }
                }
            }
            false
        }
    }

    private fun updateGlanceCard(req: GlanceRequest, index: Int) {
        val now = System.currentTimeMillis()
        val activeRequests = pruneExpiredGlanceRequests(now)
        if (activeRequests.isEmpty()) {
            binding.cardGlance.visibility = View.GONE
            return
        }
        binding.cardGlance.visibility = View.VISIBLE

        // Visual Hero: Requested Item Name
        binding.tvGlanceHeadline.text = req.item.ifBlank { "${req.name} needs an item" }

        // Requester Soft Avatar & Location
        binding.tvGlanceAvatar.text = req.avatarLetter.ifBlank { req.name.firstOrNull()?.uppercase() ?: "S" }
        binding.tvGlanceLocation.text = "${req.name} • ${req.location}"

        // Contextual navigation to Requester's Public Student Profile via reliable requester UID
        val openRequesterProfile: (View) -> Unit = {
            if (req.requesterUid.isNotBlank()) {
                com.borrowbuddy.app.StudentProfileActivity.start(requireContext(), req.requesterUid, req.name)
            } else {
                android.widget.Toast.makeText(requireContext(), "Requester profile is currently unavailable", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        binding.tvGlanceAvatar.setOnClickListener(openRequesterProfile)
        binding.tvGlanceLocation.setOnClickListener(openRequesterProfile)

        // Needed By & Remaining Validity Information (Contextual)
        val timingText = buildGlanceTimingText(req, now)
        if (timingText != null) {
            binding.tvGlanceNeededBy.visibility = View.VISIBLE
            binding.tvGlanceNeededBy.text = timingText
        } else {
            binding.tvGlanceNeededBy.visibility = View.GONE
        }

        // Invisible legacy field for backward compatibility
        binding.tvGlanceText.text = "${req.name} at ${req.location} needs a ${req.item}"

        // Subtle White Carousel Pagination Indicators
        val activeWidth = (12 * resources.displayMetrics.density).toInt()
        val inactiveWidth = (4 * resources.displayMetrics.density).toInt()
        val dotHeight = (4 * resources.displayMetrics.density).toInt()

        val dots = listOf(binding.dot0, binding.dot1, binding.dot2)
        dots.forEachIndexed { i, dot ->
            val layoutParams = dot.layoutParams
            layoutParams.height = dotHeight
            if (i == (index % dots.size)) {
                layoutParams.width = activeWidth
                dot.alpha = 1.0f
                dot.setBackgroundResource(R.drawable.bg_glance_dot_active)
            } else {
                layoutParams.width = inactiveWidth
                dot.alpha = 0.35f
                dot.setBackgroundResource(R.drawable.bg_glance_dot_inactive)
            }
            dot.layoutParams = layoutParams
        }
    }

    private fun observeCampusRequests() {
        requestRegistration?.remove()
        requestRegistration = CampusRequestRepository.listenActiveRequests(
            onUpdate = { remoteRequests ->
                if (_binding == null || !isAdded) return@listenActiveRequests
                applyRemoteCampusRequests(remoteRequests)
            }
        )
    }

    private fun applyRemoteCampusRequests(remoteRequests: List<GlanceRequest>) {
        val now = System.currentTimeMillis()
        val visibleRequests = CampusRequestRepository.normalizeActiveRequests(remoteRequests, now)
            .filter { it.id !in fulfilledRequestIds }
        if (visibleRequests == glanceRequests) {
            refreshVisibleGlanceRequests(now)
            return
        }

        val previousIds = glanceRequests.mapTo(mutableSetOf()) { it.id }
        val currentRequestId = glanceRequests.getOrNull(currentGlanceIndex)?.id

        glanceRequests.clear()
        glanceRequests.addAll(visibleRequests)

        glanceHandler.removeCallbacks(glanceRunnable)
        if (visibleRequests.isEmpty()) {
            currentGlanceIndex = 0
            binding.cardGlance.visibility = View.GONE
            return
        }

        val hasNewRequest = visibleRequests.any { it.id !in previousIds }
        currentGlanceIndex = if (hasNewRequest || currentRequestId == null) {
            0
        } else {
            visibleRequests.indexOfFirst { it.id == currentRequestId }.takeIf { it >= 0 } ?: 0
        }

        updateGlanceCard(visibleRequests[currentGlanceIndex], currentGlanceIndex)
        if (visibleRequests.size > 1) {
            glanceHandler.postDelayed(glanceRunnable, 5000)
        }
    }

    fun addCampusRequest(request: GlanceRequest) {
        val now = System.currentTimeMillis()
        if (!CampusRequestRepository.isRequestActive(request, now)) {
            refreshVisibleGlanceRequests(now)
            return
        }
        fulfilledRequestIds.remove(request.id)
        val merged = CampusRequestRepository.upsertActiveRequest(glanceRequests, request, now)
            .filter { it.id !in fulfilledRequestIds }
        glanceRequests.clear()
        glanceRequests.addAll(merged)

        val targetIndex = glanceRequests.indexOfFirst { it.id == request.id }.takeIf { it >= 0 } ?: 0
        currentGlanceIndex = targetIndex
        if (_binding != null && glanceRequests.isNotEmpty()) {
            updateGlanceCard(glanceRequests[currentGlanceIndex], currentGlanceIndex)
            glanceHandler.removeCallbacks(glanceRunnable)
            if (glanceRequests.size > 1) {
                glanceHandler.postDelayed(glanceRunnable, 5000)
            }
        }
    }

    private fun setupRecyclerView() {
        itemAdapter = CampusItemAdapter(displayedItems) { clickedItem ->
            val detailSheet = ItemDetailBottomSheetFragment(clickedItem)
            detailSheet.show(childFragmentManager, "ItemDetail")
        }

        binding.rvCampusItems.apply {
            layoutManager = GridLayoutManager(requireContext(), 2)
            adapter = itemAdapter
            isNestedScrollingEnabled = false
        }

        // View All button navigates directly to the Explore tab (slot 1)
        binding.btnViewAll.setOnClickListener {
            (activity as? MainActivity)?.navigateToTab(1)
        }
    }

    private fun setupSearchAndFilters() {
        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString()?.trim().orEmpty()
                binding.btnClearSearch.visibility = if (query.isNotEmpty()) View.VISIBLE else View.GONE
                applyFilters()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.btnClearSearch.setOnClickListener {
            binding.etSearch.setText("")
        }

        // Filter button toggles the visibility of the chips
        binding.btnFilterToggle.setOnClickListener {
            val isVisible = binding.scrollFilterChips.visibility == View.VISIBLE
            binding.scrollFilterChips.visibility = if (isVisible) View.GONE else View.VISIBLE
        }

        binding.btnFilterToggle.setOnLongClickListener {
            val filterSheet = FilterBottomSheetFragment(filterCriteria) { updatedCriteria ->
                filterCriteria = updatedCriteria
                selectedFilterChip = when {
                    updatedCriteria.price == "FREE" -> "FREE"
                    updatedCriteria.price == "PAID" -> "PAID"
                    updatedCriteria.department == "IMBA" -> "IMBA"
                    updatedCriteria.department == "IMSC" -> "IMSC"
                    else -> "ALL"
                }
                syncChipsUI()
                applyFilters()
            }
            filterSheet.show(childFragmentManager, "FilterBottomSheet")
            true
        }

        setupChips()

        binding.btnResetSearch.setOnClickListener {
            if (feedError != null && allItems.isEmpty()) {
                isFeedLoading = true
                feedError = null
                applyFilters()
                ItemRepository.refreshSharedFeed()
            } else {
                resetAllFilters()
            }
        }
    }

    private fun setupChips() {
        val chips = listOf(
            binding.chipAll to "ALL",
            binding.chipFree to "FREE",
            binding.chipPaid to "PAID",
            binding.chipIMBA to "IMBA",
            binding.chipIMSC to "IMSC"
        )

        chips.forEach { (chipView, filterKey) ->
            chipView.setOnClickListener {
                selectedFilterChip = filterKey
                filterCriteria = when (filterKey) {
                    "FREE" -> filterCriteria.copy(price = "FREE")
                    "PAID" -> filterCriteria.copy(price = "PAID")
                    "IMBA" -> filterCriteria.copy(department = "IMBA")
                    "IMSC" -> filterCriteria.copy(department = "IMSC")
                    else -> filterCriteria.copy(price = "ALL", department = "ALL")
                }
                syncChipsUI()
                applyFilters()
            }
        }
    }

    private fun syncChipsUI() {
        val context = context ?: return
        val chips = listOf(
            binding.chipAll to "ALL",
            binding.chipFree to "FREE",
            binding.chipPaid to "PAID",
            binding.chipIMBA to "IMBA",
            binding.chipIMSC to "IMSC"
        )

        chips.forEach { (chip, key) ->
            if (key == selectedFilterChip) {
                chip.setBackgroundResource(R.drawable.bg_chip_selected)
                chip.setTextColor(ContextCompat.getColor(context, R.color.white))
            } else {
                chip.setBackgroundResource(R.drawable.bg_chip_unselected)
                chip.setTextColor(ContextCompat.getColor(context, R.color.brand_navy))
            }
        }
    }

    private fun resetAllFilters() {
        binding.etSearch.setText("")
        selectedCategory = null
        selectedFilterChip = "ALL"
        filterCriteria = FilterCriteria()
        syncChipsUI()
        resetCategoryTileBackgrounds()
        applyFilters()
    }

    private fun setupCategoryTiles() {
        binding.tileCatTech.setOnClickListener { handleCategoryClick("TECH", binding.tileCatTech) }
        binding.tileCatBooks.setOnClickListener { handleCategoryClick("BOOKS", binding.tileCatBooks) }
        binding.tileCatLab.setOnClickListener { handleCategoryClick("LAB", binding.tileCatLab) }
        binding.tileCatEvent.setOnClickListener { handleCategoryClick("EVENT", binding.tileCatEvent) }
        binding.tileCatStationery.setOnClickListener { handleCategoryClick("STATIONERY", binding.tileCatStationery) }
        binding.tileCatSports.setOnClickListener { handleCategoryClick("SPORTS", binding.tileCatSports) }
        binding.tileCatBusiness.setOnClickListener { handleCategoryClick("BUSINESS", binding.tileCatBusiness) }
        binding.tileCatCampus.setOnClickListener { handleCategoryClick("CAMPUS", binding.tileCatCampus) }

        binding.btnSeeAllCategories.setOnClickListener {
            selectedCategory = null
            resetCategoryTileBackgrounds()
            applyFilters()
        }
    }

    private fun handleCategoryClick(category: String, clickedView: View) {
        if (selectedCategory == category) {
            selectedCategory = null
            resetCategoryTileBackgrounds()
        } else {
            selectedCategory = category
            resetCategoryTileBackgrounds()
            clickedView.setBackgroundResource(R.drawable.bg_category_tile_selected)
        }
        applyFilters()
    }

    private fun resetCategoryTileBackgrounds() {
        binding.tileCatTech.setBackgroundResource(R.drawable.bg_category_tile)
        binding.tileCatBooks.setBackgroundResource(R.drawable.bg_category_tile)
        binding.tileCatLab.setBackgroundResource(R.drawable.bg_category_tile)
        binding.tileCatEvent.setBackgroundResource(R.drawable.bg_category_tile)
        binding.tileCatStationery.setBackgroundResource(R.drawable.bg_category_tile)
        binding.tileCatSports.setBackgroundResource(R.drawable.bg_category_tile)
        binding.tileCatBusiness.setBackgroundResource(R.drawable.bg_category_tile)
        binding.tileCatCampus.setBackgroundResource(R.drawable.bg_category_tile)
    }

    private fun setupNotifications() {
        NotificationRepository.startListening()
        NotificationRepository.registerListener(notificationListener)
        updateNotificationBadge()

        binding.btnNotificationBell.setOnClickListener {
            val intent = android.content.Intent(requireContext(), com.borrowbuddy.app.NotificationsActivity::class.java)
            startActivity(intent)
        }
    }

    private fun updateNotificationBadge() {
        val ctx = context ?: return
        if (_binding == null || !isAdded) return
        val unreadCount = NotificationRepository.getUnreadCount(ctx)
        binding.viewNotifDot.visibility = if (unreadCount > 0) View.VISIBLE else View.GONE
    }

    private fun setupLocation() {
        binding.btnLocationStatusAction.setOnClickListener {
            handleLocationBannerAction()
        }

        val ctx = context ?: return
        if (DeviceLocationManager.hasLocationPermission(ctx)) {
            isPermissionPermanentlyDenied = false
            refreshDeviceLocation()
        } else {
            clearTransientLocationState(DeviceLocationResult.PermissionRequired)
            updateLocationStatusBanner()
        }
    }

    private fun refreshDeviceLocation() {
        val ctx = context ?: return
        if (_binding == null || !isAdded) return
        if (locationFetchJob?.isActive == true) return

        if (!DeviceLocationManager.hasLocationPermission(ctx)) {
            clearTransientLocationState(DeviceLocationResult.PermissionRequired)
            updateLocationStatusBanner()
            applyFilters(forceAdapterRefresh = false)
            return
        }

        locationFetchJob = viewLifecycleOwner.lifecycleScope.launch {
            val result = DeviceLocationManager.getCurrentLocation(ctx)
            if (_binding == null || !isAdded) return@launch

            when (result) {
                is DeviceLocationResult.Success -> {
                    if (CampusLocationHelper.isValidCoordinates(result.latitude, result.longitude)) {
                        deviceLatitude = result.latitude
                        deviceLongitude = result.longitude
                        latestLocationResult = result
                        isPermissionPermanentlyDenied = false
                    } else {
                        clearTransientLocationState(
                            DeviceLocationResult.Unavailable("Received invalid device coordinates")
                        )
                    }
                }
                is DeviceLocationResult.PermissionRequired -> {
                    clearTransientLocationState(result)
                }
                is DeviceLocationResult.LocationServicesDisabled -> {
                    clearTransientLocationState(result)
                }
                is DeviceLocationResult.Unavailable -> {
                    clearTransientLocationState(result)
                }
            }

            updateLocationStatusBanner()
            applyFilters(forceAdapterRefresh = false)
        }
    }

    private fun clearTransientLocationState(result: DeviceLocationResult) {
        deviceLatitude = null
        deviceLongitude = null
        latestLocationResult = result
    }

    private fun shouldShowAnyLocationRationale(): Boolean {
        return shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION) ||
            shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    private fun handleLocationBannerAction() {
        val ctx = context ?: return
        when (latestLocationResult) {
            is DeviceLocationResult.LocationServicesDisabled -> openLocationServicesSettings(ctx)
            is DeviceLocationResult.PermissionRequired, null -> {
                if (DeviceLocationManager.hasLocationPermission(ctx)) {
                    isPermissionPermanentlyDenied = false
                    refreshDeviceLocation()
                } else if (isPermissionPermanentlyDenied) {
                    openAppDetailsSettings(ctx)
                } else {
                    locationPermissionLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        )
                    )
                }
            }
            is DeviceLocationResult.Unavailable -> {
                if (!DeviceLocationManager.hasLocationPermission(ctx)) {
                    clearTransientLocationState(DeviceLocationResult.PermissionRequired)
                    updateLocationStatusBanner()
                } else {
                    refreshDeviceLocation()
                }
            }
            is DeviceLocationResult.Success -> Unit
        }
    }

    private fun openLocationServicesSettings(ctx: android.content.Context) {
        try {
            startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
        } catch (_: Exception) {
            Toast.makeText(ctx, "Unable to open location settings", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openAppDetailsSettings(ctx: android.content.Context) {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", ctx.packageName, null)
            }
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(ctx, "Unable to open app settings", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateLocationStatusBanner() {
        if (_binding == null) return
        val hasValidDeviceCoords = CampusLocationHelper.isValidCoordinates(deviceLatitude, deviceLongitude)
        binding.tvSectionTitle.text = if (hasValidDeviceCoords) {
            "Available near you"
        } else {
            "Available on campus"
        }

        val bannerState = HomeLocationCoordinator.resolveLocationBannerState(
            result = latestLocationResult,
            hasValidCoordinates = hasValidDeviceCoords,
            isPermanentlyDenied = isPermissionPermanentlyDenied
        )
        if (bannerState == null) {
            binding.cardLocationStatus.visibility = View.GONE
        } else {
            binding.cardLocationStatus.visibility = View.VISIBLE
            binding.tvLocationStatusMessage.text = bannerState.message
            binding.btnLocationStatusAction.text = bannerState.actionLabel
        }
    }

    private fun observeFirestoreItems() {
        ExchangeRepository.registerListener(exchangeListener)
        feedRegistration?.remove()
        feedRegistration = ItemRepository.observeAllItems { state ->
            if (_binding == null || !isAdded) return@observeAllItems

            isFeedLoading = state.isLoading
            feedError = state.error

            cachedFeedItems.clear()
            cachedFeedItems.addAll(state.items)
            refreshAvailableItemsFromCache()

            if (state.error != null && allItems.isNotEmpty()) {
                val msg = state.error.localizedMessage ?: "Failed to refresh listings"
                if (msg != lastToastErrorMessage) {
                    lastToastErrorMessage = msg
                    Toast.makeText(requireContext(), "Unable to refresh listings: $msg", Toast.LENGTH_SHORT).show()
                }
            } else if (state.error == null) {
                lastToastErrorMessage = null
            }

            applyFilters(forceAdapterRefresh = false)
        }
    }

    private fun refreshAvailableItemsFromCache(nowMillis: Long = System.currentTimeMillis()) {
        val availableItems = ItemRepository.filterBorrowableItems(cachedFeedItems, nowMillis = nowMillis)
        if (availableItems != allItems) {
            allItems.clear()
            allItems.addAll(availableItems)
        }
    }

    private fun applyFilters(forceAdapterRefresh: Boolean = true) {
        if (_binding == null) return
        val query = binding.etSearch.text?.toString().orEmpty()

        val displayState = HomeLocationCoordinator.computeDisplayState(
            allItems = allItems,
            query = query,
            selectedCategory = selectedCategory,
            filterCriteria = filterCriteria,
            deviceLat = deviceLatitude,
            deviceLon = deviceLongitude
        )

        val itemsDiffer = forceAdapterRefresh || displayState.displayedItems != displayedItems
        val labelsDiffer = displayState.distanceLabels != lastDisplayedDistanceLabels

        if (itemsDiffer) {
            displayedItems.clear()
            displayedItems.addAll(displayState.displayedItems)
        }
        if (itemsDiffer || labelsDiffer) {
            lastDisplayedDistanceLabels = displayState.distanceLabels
            itemAdapter.updateDistanceLabels(displayState.distanceLabels)
        }

        when {
            isFeedLoading && allItems.isEmpty() -> {
                binding.layoutLoadingState.visibility = View.VISIBLE
                binding.layoutEmptyState.visibility = View.GONE
                binding.rvCampusItems.visibility = View.GONE
            }
            feedError != null && allItems.isEmpty() -> {
                binding.layoutLoadingState.visibility = View.GONE
                binding.rvCampusItems.visibility = View.GONE
                binding.layoutEmptyState.visibility = View.VISIBLE
                binding.tvEmptyTitle.text = "Unable to load campus listings"
                binding.tvEmptySubtitle.visibility = View.VISIBLE
                binding.tvEmptySubtitle.text = "Please check your internet connection and try again."
                binding.btnResetSearch.visibility = View.VISIBLE
                binding.btnResetSearch.text = "Retry"
            }
            allItems.isEmpty() -> {
                binding.layoutLoadingState.visibility = View.GONE
                binding.rvCampusItems.visibility = View.GONE
                binding.layoutEmptyState.visibility = View.VISIBLE
                binding.tvEmptyTitle.text = "No listings available yet"
                binding.tvEmptySubtitle.visibility = View.VISIBLE
                binding.tvEmptySubtitle.text = "Be the first student to share an item on campus."
                binding.btnResetSearch.visibility = View.GONE
            }
            displayedItems.isEmpty() -> {
                binding.layoutLoadingState.visibility = View.GONE
                binding.rvCampusItems.visibility = View.GONE
                binding.layoutEmptyState.visibility = View.VISIBLE
                binding.tvEmptyTitle.text = "No matching items found"
                binding.tvEmptySubtitle.visibility = View.GONE
                binding.btnResetSearch.visibility = View.VISIBLE
                binding.btnResetSearch.text = "Show all items"
            }
            else -> {
                binding.layoutLoadingState.visibility = View.GONE
                binding.layoutEmptyState.visibility = View.GONE
                binding.rvCampusItems.visibility = View.VISIBLE
            }
        }
    }

    fun addNewItem(item: CampusItem) {
        if (item.id.isBlank()) return
        if (cachedFeedItems.none { it.id == item.id }) {
            cachedFeedItems.add(0, item)
        }
        refreshAvailableItemsFromCache()
        if (_binding != null) {
            applyFilters(forceAdapterRefresh = false)
            if (allItems.any { it.id == item.id }) {
                binding.rvCampusItems.scrollToPosition(0)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        glanceHandler.removeCallbacks(glanceRunnable)
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null) {
            NotificationRepository.startListening()
            updateNotificationBadge()
            refreshAvailableItemsFromCache()
            var refreshedFilters = false
            val ctx = context
            if (ctx != null) {
                if (DeviceLocationManager.hasLocationPermission(ctx)) {
                    isPermissionPermanentlyDenied = false
                    if (latestLocationResult !is DeviceLocationResult.Success ||
                        deviceLatitude == null ||
                        deviceLongitude == null
                    ) {
                        refreshDeviceLocation()
                    }
                } else if (deviceLatitude != null ||
                    deviceLongitude != null ||
                    latestLocationResult !is DeviceLocationResult.PermissionRequired
                ) {
                    clearTransientLocationState(DeviceLocationResult.PermissionRequired)
                    updateLocationStatusBanner()
                    applyFilters(forceAdapterRefresh = false)
                    refreshedFilters = true
                }
            }
            if (!refreshedFilters) {
                applyFilters(forceAdapterRefresh = false)
            }
            refreshVisibleGlanceRequests()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        locationFetchJob?.cancel()
        locationFetchJob = null
        glanceHandler.removeCallbacks(glanceRunnable)
        ExchangeRepository.unregisterListener(exchangeListener)
        NotificationRepository.unregisterListener(notificationListener)
        feedRegistration?.remove()
        feedRegistration = null
        requestRegistration?.remove()
        requestRegistration = null
        _binding = null
    }
}

/**
 * Pure Kotlin state coordinator for HomeFragment filtering, proximity ordering, distance label
 * calculation, and non-intrusive location banner messages.
 */
internal object HomeLocationCoordinator {

    data class HomeDisplayState(
        val displayedItems: List<CampusItem>,
        val distanceLabels: Map<String, String>
    )

    data class LocationBannerState(
        val message: String,
        val actionLabel: String
    )

    fun computeDisplayState(
        allItems: List<CampusItem>,
        query: String,
        selectedCategory: String?,
        filterCriteria: FilterCriteria,
        deviceLat: Double?,
        deviceLon: Double?,
        nowMillis: Long = System.currentTimeMillis()
    ): HomeDisplayState {
        val normalizedQuery = query.trim().lowercase()
        val borrowableItems = ItemRepository.filterBorrowableItems(allItems, nowMillis = nowMillis)

        val filtered = borrowableItems.filter { item ->
            val matchesQuery = normalizedQuery.isEmpty() ||
                item.title.lowercase().contains(normalizedQuery) ||
                item.description.lowercase().contains(normalizedQuery) ||
                item.pickupSpot.lowercase().contains(normalizedQuery) ||
                item.ownerName.lowercase().contains(normalizedQuery)

            val matchesCategory = selectedCategory == null ||
                item.category.equals(selectedCategory, ignoreCase = true)

            val matchesPrice = when (filterCriteria.price) {
                "FREE" -> item.isFree
                "PAID" -> !item.isFree
                else -> true
            }

            val matchesDept = when (filterCriteria.department) {
                "IMBA" -> item.department.equals("IMBA", ignoreCase = true)
                "IMSC" -> item.department.contains("IMSc", ignoreCase = true)
                else -> true
            }

            val matchesZone = CampusLocationResolver.matchesZoneFilter(item, filterCriteria.zone)

            matchesQuery && matchesCategory && matchesPrice && matchesDept && matchesZone
        }

        val hasValidDeviceLocation = CampusLocationHelper.isValidCoordinates(deviceLat, deviceLon)
        val sorted = if (hasValidDeviceLocation) {
            CampusLocationResolver.sortItemsByDistance(filtered, deviceLat, deviceLon)
        } else {
            filtered
        }

        val distanceLabels = if (hasValidDeviceLocation) {
            buildMap {
                sorted.forEach { item ->
                    if (item.id.isNotBlank()) {
                        val meters = CampusLocationResolver.calculateDistanceMeters(item, deviceLat, deviceLon)
                        CampusLocationResolver.formatDistanceLabel(meters)?.let { label ->
                            put(item.id, label)
                        }
                    }
                }
            }
        } else {
            emptyMap()
        }

        return HomeDisplayState(
            displayedItems = sorted,
            distanceLabels = distanceLabels
        )
    }

    fun resolveLocationBannerState(
        result: DeviceLocationResult?,
        hasValidCoordinates: Boolean,
        isPermanentlyDenied: Boolean
    ): LocationBannerState? {
        if (result is DeviceLocationResult.Success && hasValidCoordinates) {
            return null
        }

        return when (result) {
            is DeviceLocationResult.PermissionRequired, null -> {
                if (isPermanentlyDenied) {
                    LocationBannerState(
                        message = "Location permission is disabled. Enable it in App Settings to view distances.",
                        actionLabel = "Open Settings"
                    )
                } else {
                    LocationBannerState(
                        message = "Allow location access to view distances to campus pickup spots.",
                        actionLabel = "Allow"
                    )
                }
            }
            is DeviceLocationResult.LocationServicesDisabled -> {
                LocationBannerState(
                    message = "Device location services are turned off. Turn them on to view distances.",
                    actionLabel = "Location Settings"
                )
            }
            is DeviceLocationResult.Unavailable -> {
                LocationBannerState(
                    message = "Current device location is unavailable right now.",
                    actionLabel = "Retry"
                )
            }
            is DeviceLocationResult.Success -> {
                LocationBannerState(
                    message = "Current device location is unavailable right now.",
                    actionLabel = "Retry"
                )
            }
        }
    }
}
