package com.borrowbuddy.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
import androidx.recyclerview.widget.GridLayoutManager
import com.borrowbuddy.app.MainActivity
import com.borrowbuddy.app.R
import com.borrowbuddy.app.adapter.CampusItemAdapter
import com.borrowbuddy.app.databinding.FragmentHomeBinding
import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.CampusRequestRepository
import com.borrowbuddy.app.model.GlanceRequest
import com.borrowbuddy.app.model.ItemRepository
import com.borrowbuddy.app.model.NotificationRepository
import com.borrowbuddy.app.util.CampusLocationHelper
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration

class HomeFragment : Fragment() {

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    private val auth by lazy { FirebaseAuth.getInstance() }
    private val firestore by lazy { FirebaseFirestore.getInstance() }

    private lateinit var itemAdapter: CampusItemAdapter
    private val allItems = mutableListOf<CampusItem>()
    private val displayedItems = mutableListOf<CampusItem>()

    private var feedRegistration: ListenerRegistration? = null
    private var requestRegistration: ListenerRegistration? = null
    private val notificationListener: () -> Unit = {
        activity?.runOnUiThread {
            updateNotificationBadge()
        }
    }
    private var isFeedLoading: Boolean = true
    private var feedError: Exception? = null
    private var lastToastErrorMessage: String? = null

    // User GPS location for walk distance calculation (80m/min)
    private var userLatitude: Double? = 23.0368
    private var userLongitude: Double? = 72.5452

    // Live Glance banner requests from Firestore campus_requests (5-second rotation)
    private val glanceRequests = mutableListOf<GlanceRequest>()
    private val fulfilledRequestIds = mutableSetOf<String>()
    private var currentGlanceIndex = 0
    private val glanceHandler = Handler(Looper.getMainLooper())
    private val glanceRunnable = object : Runnable {
        override fun run() {
            if (_binding != null) {
                val activeRequests = glanceRequests.filter { it.state.equals("ACTIVE", ignoreCase = true) }
                if (activeRequests.size > 1) {
                    currentGlanceIndex = (currentGlanceIndex + 1) % activeRequests.size
                    updateGlanceCard(activeRequests[currentGlanceIndex], currentGlanceIndex)
                    glanceHandler.postDelayed(this, 5000)
                }
            }
        }
    }

    private var selectedCategory: String? = null
    private var filterCriteria = FilterCriteria(price = "ALL", department = "ALL", zone = "ALL")
    private var selectedFilterChip: String = "ALL" // ALL, FREE, PAID, IMBA, IMSC

    // Permission launcher for foreground location
    private val locationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
            val fineGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] ?: false
            val coarseGranted = permissions[Manifest.permission.ACCESS_COARSE_LOCATION] ?: false
            if (fineGranted || coarseGranted) {
                fetchUserLocation()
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

    @SuppressLint("ClickableViewAccessibility")
    private fun setupGlanceCard() {
        val activeRequests = glanceRequests.filter { it.state.equals("ACTIVE", ignoreCase = true) }
        if (activeRequests.isNotEmpty()) {
            updateGlanceCard(activeRequests[0], 0)
            if (activeRequests.size > 1) {
                glanceHandler.removeCallbacks(glanceRunnable)
                glanceHandler.postDelayed(glanceRunnable, 5000)
            }
        } else {
            binding.cardGlance.visibility = View.GONE
        }

        binding.btnGlanceHelp.setOnClickListener {
            val currentActive = glanceRequests.filter { it.state.equals("ACTIVE", ignoreCase = true) }
            if (currentActive.isNotEmpty()) {
                val req = currentActive[currentGlanceIndex % currentActive.size]
                val helpSheet = HelpRequestBottomSheetFragment(req) { fulfilledReq ->
                    fulfilledRequestIds.add(fulfilledReq.id)
                    CampusRequestRepository.markRequestFulfilled(fulfilledReq)
                    val idx = glanceRequests.indexOfFirst { it.id == fulfilledReq.id }
                    if (idx != -1) {
                        glanceRequests[idx] = fulfilledReq
                    }
                    val remaining = glanceRequests.filter { it.state.equals("ACTIVE", ignoreCase = true) }
                    glanceHandler.removeCallbacks(glanceRunnable)
                    if (remaining.isNotEmpty()) {
                        currentGlanceIndex %= remaining.size
                        updateGlanceCard(remaining[currentGlanceIndex], currentGlanceIndex)
                        if (remaining.size > 1) {
                            glanceHandler.postDelayed(glanceRunnable, 5000)
                        }
                    } else {
                        binding.cardGlance.visibility = View.GONE
                    }
                }
                helpSheet.show(childFragmentManager, "HelpRequestSheet")
            }
        }

        // Pause auto-rotation when touched/swiped, resume on release
        binding.cardGlance.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    glanceHandler.removeCallbacks(glanceRunnable)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val activeCount = glanceRequests.count { it.state.equals("ACTIVE", ignoreCase = true) }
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
        val activeRequests = glanceRequests.filter { it.state == "ACTIVE" }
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

        // Needed By Information (Contextual)
        if (req.neededBy.isNotBlank()) {
            binding.tvGlanceNeededBy.visibility = View.VISIBLE
            binding.tvGlanceNeededBy.text = "Needed by ${req.neededBy}"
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
        val visibleRequests = remoteRequests.filter { it.id !in fulfilledRequestIds }
        if (visibleRequests == glanceRequests) return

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
        if (request.id.isBlank() || request.item.isBlank() || !request.state.equals("ACTIVE", ignoreCase = true)) {
            return
        }
        fulfilledRequestIds.remove(request.id)
        val merged = CampusRequestRepository.upsertActiveRequest(glanceRequests, request)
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
        val finePerm = ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_FINE_LOCATION)
        val coarsePerm = ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_COARSE_LOCATION)
        if (finePerm == PackageManager.PERMISSION_GRANTED || coarsePerm == PackageManager.PERMISSION_GRANTED) {
            fetchUserLocation()
        } else {
            locationPermissionLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun fetchUserLocation() {
        try {
            val locationManager = requireContext().getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            val location = locationManager?.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: locationManager?.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            if (location != null) {
                val latChanged = userLatitude != location.latitude || userLongitude != location.longitude
                userLatitude = location.latitude
                userLongitude = location.longitude
                if (latChanged && allItems.isNotEmpty()) {
                    recalculateProximity()
                }
            }
        } catch (_: Exception) {}
    }

    private fun recalculateProximity() {
        val updatedList = allItems.map { item ->
            val zoneName = item.pickupSpot.split("•").first().trim()
            val formatted = CampusLocationHelper.formatZoneWithWalkTime(userLatitude, userLongitude, zoneName)
            item.copy(pickupSpot = formatted)
        }
        allItems.clear()
        allItems.addAll(updatedList)
        applyFilters()
    }

    private fun observeFirestoreItems() {
        feedRegistration?.remove()
        feedRegistration = ItemRepository.observeAllItems { state ->
            if (_binding == null || !isAdded) return@observeAllItems

            isFeedLoading = state.isLoading
            feedError = state.error

            val formattedItems = state.items
                .filter { it.isAvailable }
                .map { item ->
                    val zoneName = item.pickupSpot.split("•").first().trim()
                    val formattedSpot = CampusLocationHelper.formatZoneWithWalkTime(userLatitude, userLongitude, zoneName)
                    if (formattedSpot == item.pickupSpot) item else item.copy(pickupSpot = formattedSpot)
                }

            val itemsChanged = formattedItems != allItems
            if (itemsChanged) {
                allItems.clear()
                allItems.addAll(formattedItems)
            }

            if (state.error != null && allItems.isNotEmpty()) {
                val msg = state.error.localizedMessage ?: "Failed to refresh listings"
                if (msg != lastToastErrorMessage) {
                    lastToastErrorMessage = msg
                    Toast.makeText(requireContext(), "Unable to refresh listings: $msg", Toast.LENGTH_SHORT).show()
                }
            } else if (state.error == null) {
                lastToastErrorMessage = null
            }

            applyFilters(forceAdapterRefresh = itemsChanged)
        }
    }

    private fun applyFilters(forceAdapterRefresh: Boolean = true) {
        if (_binding == null) return
        val query = binding.etSearch.text?.toString()?.trim().orEmpty().lowercase()

        val filtered = allItems.filter { item ->
            val matchesQuery = query.isEmpty() ||
                    item.title.lowercase().contains(query) ||
                    item.description.lowercase().contains(query) ||
                    item.pickupSpot.lowercase().contains(query) ||
                    item.ownerName.lowercase().contains(query)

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

            val matchesZone = when (filterCriteria.zone) {
                "LIB" -> item.pickupSpot.contains("Library", ignoreCase = true)
                "IMBA" -> item.pickupSpot.contains("IMBA", ignoreCase = true)
                "LAB" -> item.pickupSpot.contains("Lab", ignoreCase = true)
                "CANTEEN" -> item.pickupSpot.contains("Canteen", ignoreCase = true)
                else -> true
            }

            // Proximity rule for Home screen "Available near you":
            // Display ONLY items physically nearby (within 5 minutes walk), unless explicitly searched by text
            val isNearbyItem = if (query.isNotEmpty()) true else {
                CampusLocationHelper.isNearby(userLatitude, userLongitude, item.pickupSpot, maxMinutes = 5)
            }

            matchesQuery && matchesCategory && matchesPrice && matchesDept && matchesZone && isNearbyItem
        }

        // Proximity sort: closest items appear first (preserving createdAt order on equal distance)
        val sorted = CampusLocationHelper.sortItemsByProximity(filtered, userLatitude, userLongitude)

        if (forceAdapterRefresh || sorted != displayedItems) {
            displayedItems.clear()
            displayedItems.addAll(sorted)
            itemAdapter.notifyDataSetChanged()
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
        if (item.id.isBlank() || !item.isAvailable) return
        val formattedSpot = CampusLocationHelper.formatZoneWithWalkTime(userLatitude, userLongitude, item.pickupSpot)
        val prepared = item.copy(pickupSpot = formattedSpot)
        if (allItems.any { it.id == prepared.id }) return
        allItems.add(0, prepared)
        if (_binding != null) {
            applyFilters()
            binding.rvCampusItems.scrollToPosition(0)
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
            val activeRequests = glanceRequests.filter { it.state.equals("ACTIVE", ignoreCase = true) }
            if (activeRequests.size > 1) {
                glanceHandler.removeCallbacks(glanceRunnable)
                glanceHandler.postDelayed(glanceRunnable, 5000)
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        glanceHandler.removeCallbacks(glanceRunnable)
        NotificationRepository.unregisterListener(notificationListener)
        feedRegistration?.remove()
        feedRegistration = null
        requestRegistration?.remove()
        requestRegistration = null
        _binding = null
    }
}
