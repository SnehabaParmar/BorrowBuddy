package com.borrowbuddy.app.ui

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.borrowbuddy.app.R
import com.borrowbuddy.app.adapter.CampusItemAdapter
import com.borrowbuddy.app.adapter.TrendingItemAdapter
import com.borrowbuddy.app.databinding.FragmentExploreBinding
import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.ItemRepository
import com.google.firebase.firestore.ListenerRegistration

class ExploreFragment : Fragment() {

    private var _binding: FragmentExploreBinding? = null
    private val binding get() = _binding!!

    // Master dataset across entire campus marketplace (backed by ItemRepository shared Firestore listener)
    private val allExploreItems = mutableListOf<CampusItem>()
    private val displayedItems = mutableListOf<CampusItem>()
    private val trendingItems = mutableListOf<CampusItem>()

    private lateinit var itemAdapter: CampusItemAdapter
    private lateinit var trendingAdapter: TrendingItemAdapter

    private var feedRegistration: ListenerRegistration? = null
    private var isFeedLoading: Boolean = true
    private var feedError: Exception? = null
    private var lastToastErrorMessage: String? = null

    // Search and filter criteria state
    private var searchQuery: String = ""
    private var selectedCategory: String? = null // null means "ALL"
    private var filterCriteria = ExploreFilterCriteria()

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
            syncQuickChipsUI()
            applyFiltersAndSort()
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
                syncQuickChipsUI()
                applyFiltersAndSort()
            }
            filterSheet.show(childFragmentManager, "ExploreFilterSheet")
        }

        binding.btnExploreFilterToggle.setOnClickListener(openSheetListener)
        binding.chipFilterSheetTrigger.setOnClickListener(openSheetListener)
    }

    private fun applyFiltersAndSort(forceAdapterRefresh: Boolean = true) {
        if (_binding == null) return

        var result = allExploreItems.filter { item ->
            // 1. Search Query Filter
            val matchesQuery = if (searchQuery.isBlank()) {
                true
            } else {
                val q = searchQuery.lowercase()
                item.title.lowercase().contains(q) ||
                        item.description.lowercase().contains(q) ||
                        item.category.lowercase().contains(q) ||
                        item.pickupSpot.lowercase().contains(q) ||
                        item.ownerName.lowercase().contains(q)
            }

            // 2. Category Filter
            val matchesCat = if (selectedCategory.isNullOrBlank()) {
                true
            } else {
                item.category.equals(selectedCategory, ignoreCase = true)
            }

            // 3. Price Type Filter
            val matchesPrice = when (filterCriteria.priceType) {
                "FREE" -> item.isFree
                "PAID" -> !item.isFree
                else -> true
            }

            // 4. Zone Filter
            val matchesZone = when (filterCriteria.zone) {
                "LIB" -> item.pickupSpot.contains("Library", ignoreCase = true) || item.pickupSpot.contains("Reading", ignoreCase = true)
                "IMBA" -> item.pickupSpot.contains("IMBA", ignoreCase = true)
                "LAB" -> item.pickupSpot.contains("Lab", ignoreCase = true) || item.pickupSpot.contains("Science", ignoreCase = true)
                "CANTEEN" -> item.pickupSpot.contains("Canteen", ignoreCase = true) || item.pickupSpot.contains("Clock", ignoreCase = true)
                else -> true
            }

            // 5. Condition Filter
            val matchesCondition = when (filterCriteria.condition) {
                "LIKE_NEW" -> item.condition.contains("Like New", ignoreCase = true) || item.condition.contains("Pristine", ignoreCase = true)
                else -> true
            }

            matchesQuery && matchesCat && matchesPrice && matchesZone && matchesCondition
        }

        // Apply Sorting
        result = when (filterCriteria.sortBy) {
            ExploreSortOption.NEAREST_FIRST -> {
                result.sortedBy { extractWalkMinutes(it.pickupSpot) }
            }
            ExploreSortOption.LOWEST_PRICE -> {
                result.sortedBy { extractPriceValue(it) }
            }
            ExploreSortOption.HIGHEST_PRICE -> {
                result.sortedByDescending { extractPriceValue(it) }
            }
            ExploreSortOption.HIGHEST_RATED -> {
                result.sortedByDescending { extractRatingValue(it.rating) }
            }
            ExploreSortOption.RECENTLY_ADDED -> {
                result.sortedByDescending { it.createdAt }
            }
        }

        if (forceAdapterRefresh || result != displayedItems) {
            displayedItems.clear()
            displayedItems.addAll(result)
            itemAdapter.notifyDataSetChanged()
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

    private fun extractWalkMinutes(spot: String): Int {
        val match = Regex("""(\d+)\s*m""").find(spot)
        return match?.groupValues?.get(1)?.toIntOrNull() ?: 10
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

    private fun resetAllFilters() {
        searchQuery = ""
        selectedCategory = null
        filterCriteria = ExploreFilterCriteria()

        binding.etExploreSearch.setText("")
        updateCategoryTilesUI()
        syncQuickChipsUI()
        applyFiltersAndSort()
    }

    private fun observeExploreItems() {
        feedRegistration?.remove()
        feedRegistration = ItemRepository.observeAllItems { state ->
            if (_binding == null || !isAdded) return@observeAllItems

            isFeedLoading = state.isLoading
            feedError = state.error

            val availableRemote = state.items.filter { it.isAvailable }
            val itemsChanged = availableRemote != allExploreItems
            if (itemsChanged) {
                allExploreItems.clear()
                allExploreItems.addAll(availableRemote)

                val nextTrending = availableRemote
                    .filter { it.rating.contains("5.0") || it.rating.contains("4.9") }
                    .take(5)
                if (nextTrending != trendingItems) {
                    trendingItems.clear()
                    trendingItems.addAll(nextTrending)
                    trendingAdapter.notifyDataSetChanged()
                }
            }

            if (state.error != null && allExploreItems.isNotEmpty()) {
                val msg = state.error.localizedMessage ?: "Failed to refresh listings"
                if (msg != lastToastErrorMessage) {
                    lastToastErrorMessage = msg
                    Toast.makeText(requireContext(), "Unable to refresh listings: $msg", Toast.LENGTH_SHORT).show()
                }
            } else if (state.error == null) {
                lastToastErrorMessage = null
            }

            applyFiltersAndSort(forceAdapterRefresh = itemsChanged)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        feedRegistration?.remove()
        feedRegistration = null
        _binding = null
    }
}
