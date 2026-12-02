package com.borrowbuddy.app.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.borrowbuddy.app.R
import com.borrowbuddy.app.adapter.CampusItemAdapter
import com.borrowbuddy.app.adapter.TrendingItemAdapter
import com.borrowbuddy.app.databinding.FragmentExploreBinding
import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.ExchangeRepository
import com.borrowbuddy.app.model.ItemRepository
import com.borrowbuddy.app.util.CampusLocationHelper
import com.borrowbuddy.app.util.CampusLocationResolver
import com.borrowbuddy.app.util.DeviceLocationManager
import com.borrowbuddy.app.util.DeviceLocationResult
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class ExploreFragment : Fragment() {

    private var _binding: FragmentExploreBinding? = null
    private val binding get() = _binding!!

    // Master dataset across entire campus marketplace (backed by ItemRepository shared Firestore listener)
    private val cachedFeedItems = mutableListOf<CampusItem>()
    private val allExploreItems = mutableListOf<CampusItem>()
    private val displayedItems = mutableListOf<CampusItem>()
    private val trendingItems = mutableListOf<CampusItem>()

    private lateinit var itemAdapter: CampusItemAdapter
    private lateinit var trendingAdapter: TrendingItemAdapter

    private var feedRegistration: ListenerRegistration? = null
    private val exchangeListener: () -> Unit = {
        activity?.runOnUiThread {
            if (_binding != null && isAdded) {
                refreshAvailableItemsFromCache()
                applyFiltersAndSort(forceAdapterRefresh = false)
            }
        }
    }
    private var isFeedLoading: Boolean = true
    private var feedError: Exception? = null
    private var lastToastErrorMessage: String? = null

    // Transient in-memory foreground device coordinates (never persisted)
    private var deviceLatitude: Double? = null
    private var deviceLongitude: Double? = null
    private var latestLocationResult: DeviceLocationResult? = null
    private var lastMainDistanceLabels: Map<String, String> = emptyMap()
    private var lastTrendingDistanceLabels: Map<String, String> = emptyMap()
    private var locationFetchJob: Job? = null
    private var isPermissionPermanentlyDenied: Boolean = false

    // Search and filter criteria state
    private var searchQuery: String = ""
    private var selectedCategory: String? = null // null means "ALL"
    private var filterCriteria = ExploreFilterCriteria()

    // Foreground location permission launcher (invoked only via explicit user action on banner)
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
                applyFiltersAndSort(forceAdapterRefresh = false)
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentExploreBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupRecyclerViews()
        setupSearch()
        setupCategoryTiles()
        setupQuickFilterChips()
        setupFilterSheet()
        setupLocation()
        syncQuickChipsUI()
        updateCategoryTilesUI()
        observeExploreItems()
    }

    private fun setupRecyclerViews() {
        // Main 2-column marketplace grid
        itemAdapter = CampusItemAdapter(displayedItems) { clickedItem ->
            val detailSheet = ItemDetailBottomSheetFragment(clickedItem)
            detailSheet.show(childFragmentManager, "ItemDetail")
        }

        binding.rvExploreItems.apply {
            layoutManager = GridLayoutManager(requireContext(), 2)
            adapter = itemAdapter
            isNestedScrollingEnabled = false
        }

        // Horizontal trending/popular items row
        trendingAdapter = TrendingItemAdapter(trendingItems) { clickedItem ->
            val detailSheet = ItemDetailBottomSheetFragment(clickedItem)
            detailSheet.show(childFragmentManager, "ItemDetailTrending")
        }

        binding.rvTrendingItems.apply {
            layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            adapter = trendingAdapter
        }

        // Empty / Error state action button
        binding.btnResetSearchAndFilter.setOnClickListener {
            if (feedError != null && allExploreItems.isEmpty()) {
                isFeedLoading = true
                feedError = null
                applyFiltersAndSort(forceAdapterRefresh = false)
                ItemRepository.refreshSharedFeed()
            } else {
                resetAllFilters()
            }
        }

        // Reset category view all button
        binding.btnResetCategoryFilter.setOnClickListener {
            selectedCategory = null
            updateCategoryTilesUI()
            applyFiltersAndSort()
        }
    }

    private fun setupSearch() {
        binding.etExploreSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim().orEmpty()
                binding.btnClearExploreSearch.visibility = if (searchQuery.isNotEmpty()) View.VISIBLE else View.GONE
                applyFiltersAndSort()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.btnClearExploreSearch.setOnClickListener {
            binding.etExploreSearch.setText("")
        }
    }

    private fun setupCategoryTiles() {
        val catMap = mapOf(
            binding.tileExploreCatAll to null,
            binding.tileExploreCatTech to "TECH",
            binding.tileExploreCatBooks to "BOOKS",
            binding.tileExploreCatLab to "LAB",
            binding.tileExploreCatEvent to "EVENT",
            binding.tileExploreCatSports to "SPORTS"
        )

        catMap.forEach { (tile, catKey) ->
            tile.setOnClickListener {
                selectedCategory = if (selectedCategory == catKey) null else catKey
                updateCategoryTilesUI()
                applyFiltersAndSort()
            }
        }
    }

    private fun updateCategoryTilesUI() {
        val context = context ?: return
        val tiles = listOf(
            Triple(binding.tileExploreCatAll, binding.tvCatAllTitle, null),
            Triple(binding.tileExploreCatTech, binding.tvCatTechTitle, "TECH"),
            Triple(binding.tileExploreCatBooks, binding.tvCatBooksTitle, "BOOKS"),
            Triple(binding.tileExploreCatLab, binding.tvCatLabTitle, "LAB"),
            Triple(binding.tileExploreCatEvent, binding.tvCatEventTitle, "EVENT"),
            Triple(binding.tileExploreCatSports, binding.tvCatSportsTitle, "SPORTS")
        )

        tiles.forEach { (tile, titleView, catKey) ->
            val isSelected = selectedCategory == catKey
            if (isSelected) {
                tile.setBackgroundResource(R.drawable.bg_category_tile_selected)
                titleView.setTextColor(ContextCompat.getColor(context, R.color.brand_blue))
            } else {
                tile.setBackgroundResource(R.drawable.bg_category_tile)
                titleView.setTextColor(ContextCompat.getColor(context, R.color.brand_navy))
            }
        }
    }

    private fun setupQuickFilterChips() {
        val context = requireContext()

        // 1. Free Only Quick Chip
        binding.chipQuickFree.setOnClickListener {
            filterCriteria = if (filterCriteria.priceType == "FREE") {
                filterCriteria.copy(priceType = "ALL")
            } else {
                filterCriteria.copy(priceType = "FREE")
            }
            syncQuickChipsUI()
            applyFiltersAndSort()
        }

        // 2. Paid Only Quick Chip
        binding.chipQuickPaid.setOnClickListener {
            filterCriteria = if (filterCriteria.priceType == "PAID") {
                filterCriteria.copy(priceType = "ALL")
            } else {
                filterCriteria.copy(priceType = "PAID")
            }
            syncQuickChipsUI()
            applyFiltersAndSort()
        }

        // 3. Top Rated Quick Chip
        binding.chipQuickTopRated.setOnClickListener {
            filterCriteria = if (filterCriteria.sortBy == ExploreSortOption.HIGHEST_RATED) {
                filterCriteria.copy(sortBy = ExploreSortOption.RECENTLY_ADDED)
            } else {
                filterCriteria.copy(sortBy = ExploreSortOption.HIGHEST_RATED)
            }
            syncQuickChipsUI()
            applyFiltersAndSort()
        }

        // 4. Nearest First Quick Chip
        binding.chipQuickNearest.setOnClickListener {
            filterCriteria = if (filterCriteria.sortBy == ExploreSortOption.NEAREST_FIRST) {
                filterCriteria.copy(sortBy = ExploreSortOption.RECENTLY_ADDED)
            } else {
                filterCriteria.copy(sortBy = ExploreSortOption.NEAREST_FIRST)
            }
            onSortOrFilterUpdated()
        }
    }

    private fun syncQuickChipsUI() {
        val context = context ?: return

        // Free chip styling
        if (filterCriteria.priceType == "FREE") {
            binding.chipQuickFree.setBackgroundResource(R.drawable.bg_chip_selected)
            binding.chipQuickFree.setTextColor(ContextCompat.getColor(context, R.color.white))
        } else {
            binding.chipQuickFree.setBackgroundResource(R.drawable.bg_chip_unselected)
            binding.chipQuickFree.setTextColor(ContextCompat.getColor(context, R.color.brand_navy))
        }

        // Paid chip styling
        if (filterCriteria.priceType == "PAID") {
            binding.chipQuickPaid.setBackgroundResource(R.drawable.bg_chip_selected)
            binding.chipQuickPaid.setTextColor(ContextCompat.getColor(context, R.color.white))
        } else {
            binding.chipQuickPaid.setBackgroundResource(R.drawable.bg_chip_unselected)
            binding.chipQuickPaid.setTextColor(ContextCompat.getColor(context, R.color.brand_navy))
        }

        // Top Rated chip styling
        if (filterCriteria.sortBy == ExploreSortOption.HIGHEST_RATED) {
            binding.chipQuickTopRated.setBackgroundResource(R.drawable.bg_chip_selected)
            binding.chipQuickTopRated.setTextColor(ContextCompat.getColor(context, R.color.white))
        } else {
            binding.chipQuickTopRated.setBackgroundResource(R.drawable.bg_chip_unselected)
            binding.chipQuickTopRated.setTextColor(ContextCompat.getColor(context, R.color.brand_navy))
        }

        // Nearest chip styling
        if (filterCriteria.sortBy == ExploreSortOption.NEAREST_FIRST) {
            binding.chipQuickNearest.setBackgroundResource(R.drawable.bg_chip_selected)
            binding.chipQuickNearest.setTextColor(ContextCompat.getColor(context, R.color.white))
        } else {
            binding.chipQuickNearest.setBackgroundResource(R.drawable.bg_chip_unselected)
            binding.chipQuickNearest.setTextColor(ContextCompat.getColor(context, R.color.brand_navy))
        }

        // Update active sort pill text
        binding.tvActiveSortLabel.text = filterCriteria.sortBy.label

        // Filter active dot on filter icon
        val hasActiveFilters = filterCriteria.isFiltered() || selectedCategory != null
        binding.viewFilterActiveDot.visibility = if (hasActiveFilters) View.VISIBLE else View.GONE
    }

    private fun setupFilterSheet() {
        val openSheetListener = View.OnClickListener {
            val filterSheet = ExploreFilterBottomSheetFragment(filterCriteria) { updatedCriteria ->
                filterCriteria = updatedCriteria
                onSortOrFilterUpdated()
            }
            filterSheet.show(childFragmentManager, "ExploreFilterSheet")
        }

        binding.btnExploreFilterToggle.setOnClickListener(openSheetListener)
        binding.chipFilterSheetTrigger.setOnClickListener(openSheetListener)
    }

    private fun onSortOrFilterUpdated() {
        syncQuickChipsUI()
        if (filterCriteria.sortBy == ExploreSortOption.NEAREST_FIRST) {
            val ctx = context
            if (ctx != null && !CampusLocationHelper.isValidCoordinates(deviceLatitude, deviceLongitude)) {
                if (DeviceLocationManager.hasLocationPermission(ctx)) {
                    isPermissionPermanentlyDenied = false
                    refreshDeviceLocation()
                } else {
                    clearTransientLocationState(DeviceLocationResult.PermissionRequired)
                }
            }
        }
        updateLocationStatusBanner()
        applyFiltersAndSort(forceAdapterRefresh = false)
    }

    private fun setupLocation() {
        binding.btnExploreLocationStatusAction.setOnClickListener {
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
            applyFiltersAndSort(forceAdapterRefresh = false)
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
            applyFiltersAndSort(forceAdapterRefresh = false)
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
        val hasValidCoords = CampusLocationHelper.isValidCoordinates(deviceLatitude, deviceLongitude)
        val bannerState = ExploreLocationCoordinator.resolveLocationBannerState(
            sortBy = filterCriteria.sortBy,
            result = latestLocationResult,
            hasValidCoordinates = hasValidCoords,
            isPermanentlyDenied = isPermissionPermanentlyDenied
        )
        if (bannerState == null) {
            binding.cardExploreLocationStatus.visibility = View.GONE
        } else {
            binding.cardExploreLocationStatus.visibility = View.VISIBLE
            binding.tvExploreLocationStatusMessage.text = bannerState.message
            binding.btnExploreLocationStatusAction.text = bannerState.actionLabel
        }
    }

    private fun applyFiltersAndSort(forceAdapterRefresh: Boolean = true) {
        if (_binding == null) return

        val displayState = ExploreLocationCoordinator.computeDisplayState(
            allExploreItems = allExploreItems,
            searchQuery = searchQuery,
            selectedCategory = selectedCategory,
            filterCriteria = filterCriteria,
            deviceLat = deviceLatitude,
            deviceLon = deviceLongitude
        )

        val mainItemsDiffer = forceAdapterRefresh || displayState.displayedItems != displayedItems
        val mainLabelsDiffer = displayState.mainDistanceLabels != lastMainDistanceLabels
        if (mainItemsDiffer) {
            displayedItems.clear()
            displayedItems.addAll(displayState.displayedItems)
        }
        if (mainItemsDiffer || mainLabelsDiffer) {
            lastMainDistanceLabels = displayState.mainDistanceLabels
            itemAdapter.updateDistanceLabels(displayState.mainDistanceLabels)
        }

        val trendingItemsDiffer = forceAdapterRefresh || displayState.trendingItems != trendingItems
        val trendingLabelsDiffer = displayState.trendingDistanceLabels != lastTrendingDistanceLabels
        if (trendingItemsDiffer) {
            trendingItems.clear()
            trendingItems.addAll(displayState.trendingItems)
        }
        if (trendingItemsDiffer || trendingLabelsDiffer) {
            lastTrendingDistanceLabels = displayState.trendingDistanceLabels
            trendingAdapter.updateDistanceLabels(displayState.trendingDistanceLabels)
        }

        // Update count badge & section title
        binding.tvItemsCountBadge.text = if (isFeedLoading && allExploreItems.isEmpty()) {
            "Loading..."
        } else {
            "${displayedItems.size} Available"
        }

        val showTrending = searchQuery.isBlank() && selectedCategory == null && trendingItems.isNotEmpty()
        if (searchQuery.isNotBlank()) {
            binding.tvAllListingsTitle.text = "Search Results (\"$searchQuery\")"
            binding.layoutTrendingSection.visibility = View.GONE
        } else if (selectedCategory != null) {
            binding.tvAllListingsTitle.text = "$selectedCategory Listings"
            binding.layoutTrendingSection.visibility = View.GONE
        } else {
            binding.tvAllListingsTitle.text = "All Campus Listings"
            binding.layoutTrendingSection.visibility = if (showTrending) View.VISIBLE else View.GONE
        }

        // Loading / Error / Empty state visibility
        when {
            isFeedLoading && allExploreItems.isEmpty() -> {
                binding.layoutLoadingState.visibility = View.VISIBLE
                binding.rvExploreItems.visibility = View.GONE
                binding.layoutEmptyState.visibility = View.GONE
            }
            feedError != null && allExploreItems.isEmpty() -> {
                binding.layoutLoadingState.visibility = View.GONE
                binding.rvExploreItems.visibility = View.GONE
                binding.layoutEmptyState.visibility = View.VISIBLE
                binding.tvEmptyTitle.text = "Unable to load campus items"
                binding.tvEmptySubtitle.text = "Please check your internet connection and try again."
                binding.btnResetSearchAndFilter.visibility = View.VISIBLE
                binding.btnResetSearchAndFilter.text = "Retry"
            }
            allExploreItems.isEmpty() -> {
                binding.layoutLoadingState.visibility = View.GONE
                binding.rvExploreItems.visibility = View.GONE
                binding.layoutEmptyState.visibility = View.VISIBLE
                binding.tvEmptyTitle.text = "No listings available yet"
                binding.tvEmptySubtitle.text = "Items listed by campus students will appear here."
                binding.btnResetSearchAndFilter.visibility = View.GONE
            }
            displayedItems.isEmpty() -> {
                binding.layoutLoadingState.visibility = View.GONE
                binding.rvExploreItems.visibility = View.GONE
                binding.layoutEmptyState.visibility = View.VISIBLE
                binding.tvEmptyTitle.text = "No campus items found"
                binding.tvEmptySubtitle.text = "Try adjusting your keywords, switching categories, or clearing active filters."
                binding.btnResetSearchAndFilter.visibility = View.VISIBLE
                binding.btnResetSearchAndFilter.text = "Reset All Filters"
            }
            else -> {
                binding.layoutLoadingState.visibility = View.GONE
                binding.rvExploreItems.visibility = View.VISIBLE
                binding.layoutEmptyState.visibility = View.GONE
            }
        }
    }

    private fun resetAllFilters() {
        searchQuery = ""
        selectedCategory = null
        filterCriteria = ExploreFilterCriteria()

        binding.etExploreSearch.setText("")
        updateCategoryTilesUI()
        syncQuickChipsUI()
        updateLocationStatusBanner()
        applyFiltersAndSort(forceAdapterRefresh = false)
    }

    private fun observeExploreItems() {
        ExchangeRepository.registerListener(exchangeListener)
        feedRegistration?.remove()
        feedRegistration = ItemRepository.observeAllItems { state ->
            if (_binding == null || !isAdded) return@observeAllItems

            isFeedLoading = state.isLoading
            feedError = state.error

            cachedFeedItems.clear()
            cachedFeedItems.addAll(state.items)
            refreshAvailableItemsFromCache()

            if (state.error != null && allExploreItems.isNotEmpty()) {
                val msg = state.error.localizedMessage ?: "Failed to refresh listings"
                if (msg != lastToastErrorMessage) {
                    lastToastErrorMessage = msg
                    Toast.makeText(requireContext(), "Unable to refresh listings: $msg", Toast.LENGTH_SHORT).show()
                }
            } else if (state.error == null) {
                lastToastErrorMessage = null
            }

            applyFiltersAndSort(forceAdapterRefresh = false)
        }
    }

    private fun refreshAvailableItemsFromCache(nowMillis: Long = System.currentTimeMillis()) {
        val availableRemote = ItemRepository.filterBorrowableItems(cachedFeedItems, nowMillis = nowMillis)
        if (availableRemote != allExploreItems) {
            allExploreItems.clear()
            allExploreItems.addAll(availableRemote)
        }
    }

    override fun onResume() {
        super.onResume()
        if (_binding == null) return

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
                applyFiltersAndSort(forceAdapterRefresh = false)
                refreshedFilters = true
            }
        }
        if (!refreshedFilters) {
            applyFiltersAndSort(forceAdapterRefresh = false)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        locationFetchJob?.cancel()
        locationFetchJob = null
        ExchangeRepository.unregisterListener(exchangeListener)
        feedRegistration?.remove()
        feedRegistration = null
        _binding = null
    }
}

/**
 * Pure Kotlin state coordinator for ExploreFragment filtering, coordinate-based sorting,
 * isolated main/trending distance-label maps, and non-intrusive Nearest First status UI.
 */
internal object ExploreLocationCoordinator {

    data class ExploreDisplayState(
        val displayedItems: List<CampusItem>,
        val trendingItems: List<CampusItem>,
        val mainDistanceLabels: Map<String, String>,
        val trendingDistanceLabels: Map<String, String>
    )

    data class LocationBannerState(
        val message: String,
        val actionLabel: String
    )

    fun computeDisplayState(
        allExploreItems: List<CampusItem>,
        searchQuery: String,
        selectedCategory: String?,
        filterCriteria: ExploreFilterCriteria,
        deviceLat: Double?,
        deviceLon: Double?,
        nowMillis: Long = System.currentTimeMillis()
    ): ExploreDisplayState {
        val normalizedQuery = searchQuery.trim().lowercase()
        val borrowableItems = ItemRepository.filterBorrowableItems(allExploreItems, nowMillis = nowMillis)

        val filtered = borrowableItems.filter { item ->
            val matchesQuery = normalizedQuery.isEmpty() ||
                item.title.lowercase().contains(normalizedQuery) ||
                item.description.lowercase().contains(normalizedQuery) ||
                item.category.lowercase().contains(normalizedQuery) ||
                item.pickupSpot.lowercase().contains(normalizedQuery) ||
                item.ownerName.lowercase().contains(normalizedQuery)

            val matchesCat = selectedCategory.isNullOrBlank() ||
                item.category.equals(selectedCategory, ignoreCase = true)

            val matchesPrice = when (filterCriteria.priceType) {
                "FREE" -> item.isFree
                "PAID" -> !item.isFree
                else -> true
            }

            val matchesZone = CampusLocationResolver.matchesZoneFilter(item, filterCriteria.zone)

            val matchesCondition = when (filterCriteria.condition) {
                "LIKE_NEW" -> {
                    item.condition.contains("Like New", ignoreCase = true) ||
                        item.condition.contains("Pristine", ignoreCase = true)
                }
                else -> true
            }

            matchesQuery && matchesCat && matchesPrice && matchesZone && matchesCondition
        }

        val hasValidDeviceLocation = CampusLocationHelper.isValidCoordinates(deviceLat, deviceLon)

        val sorted = when (filterCriteria.sortBy) {
            ExploreSortOption.NEAREST_FIRST -> {
                if (hasValidDeviceLocation) {
                    CampusLocationResolver.sortItemsByDistance(filtered, deviceLat, deviceLon)
                } else {
                    filtered
                }
            }
            ExploreSortOption.LOWEST_PRICE -> filtered.sortedBy { extractPriceValue(it) }
            ExploreSortOption.HIGHEST_PRICE -> filtered.sortedByDescending { extractPriceValue(it) }
            ExploreSortOption.HIGHEST_RATED -> filtered.sortedByDescending { extractRatingValue(it.rating) }
            ExploreSortOption.RECENTLY_ADDED -> filtered.sortedByDescending { it.createdAt }
        }

        val trending = borrowableItems
            .filter { it.rating.contains("5.0") || it.rating.contains("4.9") }
            .take(5)

        val mainLabels = computeDistanceLabels(sorted, deviceLat, deviceLon, hasValidDeviceLocation)
        val trendingLabels = computeDistanceLabels(trending, deviceLat, deviceLon, hasValidDeviceLocation)

        return ExploreDisplayState(
            displayedItems = sorted,
            trendingItems = trending,
            mainDistanceLabels = mainLabels,
            trendingDistanceLabels = trendingLabels
        )
    }

    fun resolveLocationBannerState(
        sortBy: ExploreSortOption,
        result: DeviceLocationResult?,
        hasValidCoordinates: Boolean,
        isPermanentlyDenied: Boolean
    ): LocationBannerState? {
        if (hasValidCoordinates && result is DeviceLocationResult.Success) {
            return null
        }
        if (sortBy != ExploreSortOption.NEAREST_FIRST) {
            return null
        }

        return when (result) {
            is DeviceLocationResult.PermissionRequired, null -> {
                if (isPermanentlyDenied) {
                    LocationBannerState(
                        message = "Location permission is disabled. Enable it in App Settings to sort nearest first.",
                        actionLabel = "Open Settings"
                    )
                } else {
                    LocationBannerState(
                        message = "Allow location access to sort nearest first and view distances.",
                        actionLabel = "Allow"
                    )
                }
            }
            is DeviceLocationResult.LocationServicesDisabled -> {
                LocationBannerState(
                    message = "Device location services are turned off. Turn them on to sort nearest first.",
                    actionLabel = "Location Settings"
                )
            }
            is DeviceLocationResult.Unavailable -> {
                LocationBannerState(
                    message = "Nearest-first sorting is temporarily unavailable (location unavailable); showing default order.",
                    actionLabel = "Retry"
                )
            }
            is DeviceLocationResult.Success -> {
                LocationBannerState(
                    message = "Nearest-first sorting is temporarily unavailable; showing default order.",
                    actionLabel = "Retry"
                )
            }
        }
    }

    private fun computeDistanceLabels(
        items: List<CampusItem>,
        deviceLat: Double?,
        deviceLon: Double?,
        hasValidDeviceLocation: Boolean
    ): Map<String, String> {
        if (!hasValidDeviceLocation) return emptyMap()
        return buildMap {
            items.forEach { item ->
                if (item.id.isNotBlank()) {
                    val meters = CampusLocationResolver.calculateDistanceMeters(item, deviceLat, deviceLon)
                    CampusLocationResolver.formatDistanceLabel(meters)?.let { label ->
                        put(item.id, label)
                    }
                }
            }
        }
    }

    private fun extractPriceValue(item: CampusItem): Int {
        if (item.isFree) return 0
        val match = Regex("""(\d+)""").find(item.priceLabel)
        return match?.groupValues?.get(1)?.toIntOrNull() ?: 20
    }

    private fun extractRatingValue(rating: String): Float {
        val cleaned = rating.replace("★", "").trim()
        return cleaned.toFloatOrNull() ?: 4.5f
    }
}
