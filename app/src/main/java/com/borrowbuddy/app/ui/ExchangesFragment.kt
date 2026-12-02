package com.borrowbuddy.app.ui

import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.borrowbuddy.app.R
import com.borrowbuddy.app.databinding.FragmentExchangesBinding
import com.borrowbuddy.app.databinding.ItemExchangeCardBinding
import com.borrowbuddy.app.databinding.ItemExchangeEmptyStateBinding
import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.ExchangeItem
import com.borrowbuddy.app.model.ExchangeRepository
import com.borrowbuddy.app.model.ExchangeStatus
import com.borrowbuddy.app.model.ExchangeType
import com.borrowbuddy.app.util.ItemPhotoHelper
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import java.io.File

class ExchangesFragment : Fragment() {

    companion object {
        private var savedTab: ExchangeType = ExchangeType.BORROW
        private var savedBorrowCategory: String = "PENDING"   // "PENDING", "ACTIVE", "HISTORY"
        private var savedLendCategory: String = "INCOMING"    // "INCOMING", "ACTIVE", "HISTORY"
        private var hasPendingNavigation: Boolean = false

        fun navigateTo(tab: ExchangeType, category: String) {
            savedTab = tab
            if (tab == ExchangeType.BORROW) {
                savedBorrowCategory = category
            } else {
                savedLendCategory = category
            }
            hasPendingNavigation = true
        }
    }

    private var _binding: FragmentExchangesBinding? = null
    private val binding get() = _binding!!

    private val repoListener: () -> Unit = {
        activity?.runOnUiThread {
            if (isAdded && _binding != null) {
                populateAll()
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentExchangesBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        childFragmentManager.setFragmentResultListener(
            HandoverVerificationBottomSheetFragment.REQUEST_KEY,
            viewLifecycleOwner
        ) { _, bundle ->
            val parsed = HandoverVerificationBottomSheetFragment.parseFragmentResult(bundle)
                ?: return@setFragmentResultListener
            val (targetExchangeId, verificationResult) = parsed
            ExchangeRepository.confirmHandoverWithVerification(targetExchangeId, verificationResult) { success, err ->
                val ctx = context ?: return@confirmHandoverWithVerification
                if (!isAdded || _binding == null) return@confirmHandoverWithVerification
                if (success) {
                    Toast.makeText(ctx, "Handover verified! Lending active.", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(ctx, err ?: "Unable to verify handover", Toast.LENGTH_LONG).show()
                }
            }
        }

        setupTabs()
        setupCategorySelectors()
        ExchangeRepository.registerListener(repoListener)
        ExchangeRepository.startListening()

        val initialCategory = "${savedTab.name}_${if (savedTab == ExchangeType.BORROW) savedBorrowCategory else savedLendCategory}"
        ExchangeRepository.markCategorySeen(initialCategory)

        hasPendingNavigation = false
        switchTab(savedTab)
        populateAll()
    }

    override fun onResume() {
        super.onResume()
        if (_binding == null) return
        if (hasPendingNavigation) {
            hasPendingNavigation = false
            switchTab(savedTab)
        }
        populateAll()
    }

    private fun setupTabs() {
        binding.tabBorrow.setOnClickListener {
            switchTab(ExchangeType.BORROW)
        }

        binding.tabLend.setOnClickListener {
            switchTab(ExchangeType.LEND)
        }
    }

    private fun setupCategorySelectors() {
        // BORROW Categories
        binding.catBorrowPending.setOnClickListener {
            switchCategory("PENDING")
        }
        binding.catBorrowActive.setOnClickListener {
            switchCategory("ACTIVE")
        }
        binding.catBorrowHistory.setOnClickListener {
            switchCategory("HISTORY")
        }

        // LEND Categories
        binding.catLendIncoming.setOnClickListener {
            switchCategory("INCOMING")
        }
        binding.catLendActive.setOnClickListener {
            switchCategory("ACTIVE")
        }
        binding.catLendHistory.setOnClickListener {
            switchCategory("HISTORY")
        }
    }

    private fun switchTab(tab: ExchangeType) {
        savedTab = tab
        val context = requireContext()

        if (tab == ExchangeType.BORROW) {
            binding.tabBorrow.setBackgroundResource(R.drawable.bg_segmented_tab_selected)
            binding.tvTabBorrowLabel.setTextColor(ContextCompat.getColor(context, R.color.white))

            binding.tabLend.setBackgroundResource(android.R.color.transparent)
            binding.tvTabLendLabel.setTextColor(ContextCompat.getColor(context, R.color.brand_slate))

            binding.layoutBorrowCategorySelector.visibility = View.VISIBLE
            binding.layoutLendCategorySelector.visibility = View.GONE
        } else {
            binding.tabLend.setBackgroundResource(R.drawable.bg_segmented_tab_selected)
            binding.tvTabLendLabel.setTextColor(ContextCompat.getColor(context, R.color.white))

            binding.tabBorrow.setBackgroundResource(android.R.color.transparent)
            binding.tvTabBorrowLabel.setTextColor(ContextCompat.getColor(context, R.color.brand_slate))

            binding.layoutBorrowCategorySelector.visibility = View.GONE
            binding.layoutLendCategorySelector.visibility = View.VISIBLE
        }

        val viewedCategory = if (tab == ExchangeType.BORROW) savedBorrowCategory else savedLendCategory
        ExchangeRepository.markCategorySeen("${tab.name}_$viewedCategory")

        updateCategorySelectorUI()
        updateUnderlineIndicator(animate = false)
        populateActiveCards()
    }

    private fun switchCategory(category: String) {
        if (savedTab == ExchangeType.BORROW) {
            savedBorrowCategory = category
        } else {
            savedLendCategory = category
        }

        ExchangeRepository.markCategorySeen("${savedTab.name}_$category")

        updateCategorySelectorUI()
        updateUnderlineIndicator(animate = true)
        populateActiveCards()
        binding.scrollContainer.smoothScrollTo(0, 0)
    }

    private fun updateCategorySelectorUI() {
        if (_binding == null) return
        val context = requireContext()

        if (savedTab == ExchangeType.BORROW) {
            setCategoryTabStyle(binding.tvCatBorrowPendingLabel, savedBorrowCategory == "PENDING", context)
            setCategoryTabStyle(binding.tvCatBorrowActiveLabel, savedBorrowCategory == "ACTIVE", context)
            setCategoryTabStyle(binding.tvCatBorrowHistoryLabel, savedBorrowCategory == "HISTORY", context)
        } else {
            setCategoryTabStyle(binding.tvCatLendIncomingLabel, savedLendCategory == "INCOMING", context)
            setCategoryTabStyle(binding.tvCatLendActiveLabel, savedLendCategory == "ACTIVE", context)
            setCategoryTabStyle(binding.tvCatLendHistoryLabel, savedLendCategory == "HISTORY", context)
        }

        // Unseen Activity Indicator Dots
        binding.dotBorrowUnseen.visibility = if (ExchangeRepository.hasUnseenActivity(ExchangeType.BORROW)) View.VISIBLE else View.GONE
        binding.dotLendUnseen.visibility = if (ExchangeRepository.hasUnseenActivity(ExchangeType.LEND)) View.VISIBLE else View.GONE

        binding.dotCatBorrowPending.visibility = if (ExchangeRepository.isCategoryUnseen("BORROW_PENDING")) View.VISIBLE else View.GONE
        binding.dotCatBorrowActive.visibility = if (ExchangeRepository.isCategoryUnseen("BORROW_ACTIVE")) View.VISIBLE else View.GONE
        binding.dotCatBorrowHistory.visibility = if (ExchangeRepository.isCategoryUnseen("BORROW_HISTORY")) View.VISIBLE else View.GONE

        binding.dotCatLendIncoming.visibility = if (ExchangeRepository.isCategoryUnseen("LEND_INCOMING")) View.VISIBLE else View.GONE
        binding.dotCatLendActive.visibility = if (ExchangeRepository.isCategoryUnseen("LEND_ACTIVE")) View.VISIBLE else View.GONE
        binding.dotCatLendHistory.visibility = if (ExchangeRepository.isCategoryUnseen("LEND_HISTORY")) View.VISIBLE else View.GONE
    }

    private fun updateUnderlineIndicator(animate: Boolean) {
        if (_binding == null) return

        val isBorrow = savedTab == ExchangeType.BORROW
        val container = if (isBorrow) binding.layoutBorrowCategorySelector else binding.layoutLendCategorySelector
        val indicator = if (isBorrow) binding.indicatorBorrow else binding.indicatorLend
        val category = if (isBorrow) savedBorrowCategory else savedLendCategory

        val index = when (category) {
            "PENDING", "INCOMING" -> 0
            "ACTIVE" -> 1
            else -> 2
        }

        container.post {
            if (_binding == null) return@post
            val totalWidth = container.width
            if (totalWidth <= 0) return@post

            val tabWidth = totalWidth / 3
            if (indicator.layoutParams.width != tabWidth) {
                indicator.layoutParams.width = tabWidth
                indicator.requestLayout()
            }

            val targetX = index * tabWidth.toFloat()
            if (animate) {
                indicator.animate()
                    .translationX(targetX)
                    .setDuration(200)
                    .setInterpolator(android.view.animation.DecelerateInterpolator())
                    .start()
            } else {
                indicator.translationX = targetX
            }
        }
    }

    private fun setCategoryTabStyle(label: TextView, isSelected: Boolean, context: android.content.Context) {
        if (isSelected) {
            label.setTextColor(ContextCompat.getColor(context, R.color.brand_blue))
        } else {
            label.setTextColor(ContextCompat.getColor(context, R.color.brand_slate))
        }
    }

    private fun populateAll() {
        if (_binding == null) return

        val allBorrow = ExchangeRepository.getBorrowItems()
        val allLend = ExchangeRepository.getLendItems()

        // Main Tab Labels (without numerical counts)
        binding.tvTabBorrowLabel.text = "BORROW"
        binding.tvTabLendLabel.text = "LEND"

        // Filter BORROW Categories
        val pendingBorrow = allBorrow.filter { it.status == ExchangeStatus.AWAITING_RESPONSE }
        val activeBorrow = allBorrow.filter {
            it.status in listOf(
                ExchangeStatus.ACCEPTED,
                ExchangeStatus.HANDOVER_PENDING,
                ExchangeStatus.BORROWED,
                ExchangeStatus.RETURN_PENDING,
                ExchangeStatus.OVERDUE
            )
        }
        val historyBorrow = allBorrow.filter {
            it.status in listOf(
                ExchangeStatus.COMPLETED,
                ExchangeStatus.DECLINED,
                ExchangeStatus.CANCELLED
            )
        }

        binding.tvCatBorrowPendingLabel.text = "Pending (${pendingBorrow.size})"
        binding.tvCatBorrowActiveLabel.text = "Active (${activeBorrow.size})"
        binding.tvCatBorrowHistoryLabel.text = "History (${historyBorrow.size})"

        // Filter LEND Categories
        val incomingLend = allLend.filter { it.status == ExchangeStatus.AWAITING_RESPONSE }
        val activeLend = allLend.filter {
            it.status in listOf(
                ExchangeStatus.ACCEPTED,
                ExchangeStatus.HANDOVER_PENDING,
                ExchangeStatus.BORROWED,
                ExchangeStatus.RETURN_PENDING,
                ExchangeStatus.OVERDUE
            )
        }
        val historyLend = allLend.filter {
            it.status in listOf(
                ExchangeStatus.COMPLETED,
                ExchangeStatus.DECLINED,
                ExchangeStatus.CANCELLED
            )
        }

        binding.tvCatLendIncomingLabel.text = "Incoming (${incomingLend.size})"
        binding.tvCatLendActiveLabel.text = "Active (${activeLend.size})"
        binding.tvCatLendHistoryLabel.text = "History (${historyLend.size})"

        updateCategorySelectorUI()
        updateUnderlineIndicator(animate = false)
        populateActiveCards()
    }

    private fun populateActiveCards() {
        if (_binding == null) return

        val container = binding.layoutExchangeCardsList
        clearContainerGlideTargets(container, R.id.ivItemImage)
        container.removeAllViews()

        val allBorrow = ExchangeRepository.getBorrowItems()
        val allLend = ExchangeRepository.getLendItems()

        val (heading, items, emptyTitle, emptySubtitle) = if (savedTab == ExchangeType.BORROW) {
            when (savedBorrowCategory) {
                "PENDING" -> {
                    val list = allBorrow.filter { it.status == ExchangeStatus.AWAITING_RESPONSE }
                    Quadruple(
                        "Pending Requests",
                        list,
                        "No Pending Requests",
                        "You haven't requested any items recently."
                    )
                }
                "ACTIVE" -> {
                    val list = allBorrow.filter {
                        it.status in listOf(
                            ExchangeStatus.ACCEPTED,
                            ExchangeStatus.HANDOVER_PENDING,
                            ExchangeStatus.BORROWED,
                            ExchangeStatus.RETURN_PENDING,
                            ExchangeStatus.OVERDUE
                        )
                    }
                    Quadruple(
                        "Active Borrowings",
                        list,
                        "No Active Borrowings",
                        "Items you borrow and currently hold will appear here."
                    )
                }
                else -> {
                    val list = allBorrow.filter {
                        it.status in listOf(
                            ExchangeStatus.COMPLETED,
                            ExchangeStatus.DECLINED,
                            ExchangeStatus.CANCELLED
                        )
                    }
                    Quadruple(
                        "Borrow History",
                        list,
                        "No Borrow History",
                        "Past completed or cancelled borrowings will be logged here."
                    )
                }
            }
        } else {
            when (savedLendCategory) {
                "INCOMING" -> {
                    val list = allLend.filter { it.status == ExchangeStatus.AWAITING_RESPONSE }
                    Quadruple(
                        "Incoming Requests",
                        list,
                        "No Incoming Requests",
                        "When other students request your items, they will appear here."
                    )
                }
                "ACTIVE" -> {
                    val list = allLend.filter {
                        it.status in listOf(
                            ExchangeStatus.ACCEPTED,
                            ExchangeStatus.HANDOVER_PENDING,
                            ExchangeStatus.BORROWED,
                            ExchangeStatus.RETURN_PENDING,
                            ExchangeStatus.OVERDUE
                        )
                    }
                    Quadruple(
                        "Currently Lent",
                        list,
                        "No Currently Lent Items",
                        "Items you have shared that are currently with peers will appear here."
                    )
                }
                else -> {
                    val list = allLend.filter {
                        it.status in listOf(
                            ExchangeStatus.COMPLETED,
                            ExchangeStatus.DECLINED,
                            ExchangeStatus.CANCELLED
                        )
                    }
                    Quadruple(
                        "Lending History",
                        list,
                        "No Lending History",
                        "Past lent items and returned exchanges will be archived here."
                    )
                }
            }
        }

        binding.tvCategoryHeading.text = heading

        if (items.isEmpty()) {
            container.addView(createEmptyView(emptyTitle, emptySubtitle))
        } else {
            items.forEach { item ->
                container.addView(createCardView(item))
            }
        }
    }

    private fun createEmptyView(title: String, subtitle: String): View {
        val emptyBinding = ItemExchangeEmptyStateBinding.inflate(layoutInflater)
        emptyBinding.tvEmptyTitle.text = title
        emptyBinding.tvEmptySubtitle.text = subtitle
        return emptyBinding.root
    }

    private fun createCardView(item: ExchangeItem): View {
        val cardBinding = ItemExchangeCardBinding.inflate(layoutInflater)
        val context = requireContext()
        val timeInfo = ExchangeTimePresenter.buildDisplayInfo(item)

        // Status Badge & Header Info
        bindStatusBadge(cardBinding, item, timeInfo.effectiveStatus)
        cardBinding.tvDurationPrice.text = "${item.priceLabel} • ${item.duration}"
        cardBinding.tvItemTitle.text = item.title

        // Image: remote Cloudinary HTTPS via Glide, local item file, or drawable fallback
        bindExchangeImage(cardBinding.ivItemImage, item)

        // Person Info
        val otherStudentName = if (item.type == ExchangeType.BORROW) item.ownerName else item.borrowerName
        val otherStudentUid = if (item.type == ExchangeType.BORROW) item.ownerUid else item.borrowerUid
        if (item.type == ExchangeType.BORROW) {
            cardBinding.tvPersonInfo.text = "Owner: ${item.ownerName} (${item.ownerDept})"
            cardBinding.ivPersonRole.setImageResource(R.drawable.ic_user)
        } else {
            cardBinding.tvPersonInfo.text = "Borrower: ${item.borrowerName} (${item.borrowerDept})"
            cardBinding.ivPersonRole.setImageResource(R.drawable.ic_user)
        }

        // Direct contextual navigation to Public Student Profile
        cardBinding.layoutPersonInfo.setOnClickListener {
            val uid = if (otherStudentUid.isNotBlank()) otherStudentUid else null
            com.borrowbuddy.app.StudentProfileActivity.start(context, uid, otherStudentName)
        }

        // Location
        cardBinding.tvPickupSpot.text = com.borrowbuddy.app.util.CampusLocationResolver.sanitizePickupSpotForDisplay(item.pickupSpot)

        // Return Schedule & Remaining / Overdue Status
        if (timeInfo.cardScheduleSummary != null) {
            cardBinding.layoutReturnSchedule.visibility = View.VISIBLE
            cardBinding.tvReturnSchedule.text = timeInfo.cardScheduleSummary
            if (timeInfo.isOverdue) {
                cardBinding.tvReturnSchedule.setTextColor(ContextCompat.getColor(context, R.color.status_declined_text))
                cardBinding.ivScheduleIcon.imageTintList = ContextCompat.getColorStateList(context, R.color.status_declined_text)
            } else if (timeInfo.effectiveStatus == ExchangeStatus.BORROWED) {
                cardBinding.tvReturnSchedule.setTextColor(ContextCompat.getColor(context, R.color.brand_navy))
                cardBinding.ivScheduleIcon.imageTintList = ContextCompat.getColorStateList(context, R.color.status_borrowed_text)
            } else {
                cardBinding.tvReturnSchedule.setTextColor(ContextCompat.getColor(context, R.color.brand_slate))
                cardBinding.ivScheduleIcon.imageTintList = ContextCompat.getColorStateList(context, R.color.brand_slate)
            }

            if (timeInfo.countdownLabel != null) {
                cardBinding.tvTimeStatusPill.visibility = View.VISIBLE
                cardBinding.tvTimeStatusPill.text = timeInfo.countdownLabel
                if (timeInfo.isOverdue) {
                    cardBinding.tvTimeStatusPill.setBackgroundResource(R.drawable.bg_badge_declined)
                    cardBinding.tvTimeStatusPill.setTextColor(ContextCompat.getColor(context, R.color.status_declined_text))
                } else {
                    cardBinding.tvTimeStatusPill.setBackgroundResource(R.drawable.bg_badge_borrowed)
                    cardBinding.tvTimeStatusPill.setTextColor(ContextCompat.getColor(context, R.color.status_borrowed_text))
                }
            } else {
                cardBinding.tvTimeStatusPill.visibility = View.GONE
            }
        } else {
            cardBinding.layoutReturnSchedule.visibility = View.GONE
        }

        // Borrower Note
        if (item.borrowerNote.isNotEmpty()) {
            cardBinding.layoutBorrowerNote.visibility = View.VISIBLE
            cardBinding.tvBorrowerNote.text = "\"${item.borrowerNote}\""
        } else {
            cardBinding.layoutBorrowerNote.visibility = View.GONE
        }

        // Entire Card Click Opens Details
        cardBinding.root.setOnClickListener {
            openDetailSheet(item.id)
        }

        // Contextual Buttons Configuration
        setupCardActions(cardBinding, item, timeInfo.effectiveStatus)

        return cardBinding.root
    }

    private fun bindStatusBadge(
        cardBinding: ItemExchangeCardBinding,
        item: ExchangeItem,
        effectiveStatus: ExchangeStatus = item.status
    ) {
        val context = requireContext()
        when (effectiveStatus) {
            ExchangeStatus.AWAITING_RESPONSE -> {
                cardBinding.tvStatusBadge.text = if (item.type == ExchangeType.BORROW) "Awaiting Response" else "Action Required"
                cardBinding.tvStatusBadge.setBackgroundResource(R.drawable.bg_badge_pending)
                cardBinding.tvStatusBadge.setTextColor(ContextCompat.getColor(context, R.color.status_pending_text))
            }
            ExchangeStatus.ACCEPTED,
            ExchangeStatus.HANDOVER_PENDING -> {
                cardBinding.tvStatusBadge.text = "Handover Pending"
                cardBinding.tvStatusBadge.setBackgroundResource(R.drawable.bg_badge_active)
                cardBinding.tvStatusBadge.setTextColor(ContextCompat.getColor(context, R.color.status_active_text))
            }
            ExchangeStatus.BORROWED -> {
                cardBinding.tvStatusBadge.text = "Borrowed"
                cardBinding.tvStatusBadge.setBackgroundResource(R.drawable.bg_badge_borrowed)
                cardBinding.tvStatusBadge.setTextColor(ContextCompat.getColor(context, R.color.status_borrowed_text))
            }
            ExchangeStatus.RETURN_PENDING -> {
                cardBinding.tvStatusBadge.text = "Return Pending"
                cardBinding.tvStatusBadge.setBackgroundResource(R.drawable.bg_badge_return)
                cardBinding.tvStatusBadge.setTextColor(ContextCompat.getColor(context, R.color.status_return_text))
            }
            ExchangeStatus.COMPLETED -> {
                cardBinding.tvStatusBadge.text = "Completed"
                cardBinding.tvStatusBadge.setBackgroundResource(R.drawable.bg_badge_completed)
                cardBinding.tvStatusBadge.setTextColor(ContextCompat.getColor(context, R.color.status_completed_text))
            }
            ExchangeStatus.DECLINED -> {
                cardBinding.tvStatusBadge.text = "Declined"
                cardBinding.tvStatusBadge.setBackgroundResource(R.drawable.bg_badge_declined)
                cardBinding.tvStatusBadge.setTextColor(ContextCompat.getColor(context, R.color.status_declined_text))
            }
            ExchangeStatus.CANCELLED -> {
                cardBinding.tvStatusBadge.text = "Cancelled"
                cardBinding.tvStatusBadge.setBackgroundResource(R.drawable.bg_badge_completed)
                cardBinding.tvStatusBadge.setTextColor(ContextCompat.getColor(context, R.color.status_completed_text))
            }
            ExchangeStatus.OVERDUE -> {
                cardBinding.tvStatusBadge.text = "Overdue"
                cardBinding.tvStatusBadge.setBackgroundResource(R.drawable.bg_badge_declined)
                cardBinding.tvStatusBadge.setTextColor(ContextCompat.getColor(context, R.color.status_declined_text))
            }
            else -> {
                cardBinding.tvStatusBadge.text = effectiveStatus.displayName
            }
        }
    }

    private fun setupCardActions(
        cardBinding: ItemExchangeCardBinding,
        item: ExchangeItem,
        effectiveStatus: ExchangeStatus = item.status
    ) {
        val context = requireContext()

        if (item.type == ExchangeType.BORROW) {
            when (effectiveStatus) {
                ExchangeStatus.AWAITING_RESPONSE -> {
                    cardBinding.btnActionSecondary.text = "Cancel"
                    cardBinding.btnActionSecondary.setTextColor(ContextCompat.getColor(context, R.color.status_declined_text))
                    cardBinding.btnActionSecondary.strokeColor = ContextCompat.getColorStateList(context, R.color.status_declined_text)
                    cardBinding.btnActionSecondary.setOnClickListener {
                        cardBinding.btnActionSecondary.isEnabled = false
                        ExchangeRepository.cancelRequest(item.id) { success, err ->
                            val ctx = context ?: return@cancelRequest
                            if (!isAdded || _binding == null) return@cancelRequest
                            if (success) {
                                Toast.makeText(ctx, "Request cancelled", Toast.LENGTH_SHORT).show()
                            } else {
                                cardBinding.btnActionSecondary.isEnabled = true
                                Toast.makeText(ctx, err ?: "Unable to cancel request", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }

                    cardBinding.btnActionPrimary.text = "View Details"
                    cardBinding.btnActionPrimary.setBackgroundColor(ContextCompat.getColor(context, R.color.brand_navy))
                    cardBinding.btnActionPrimary.setOnClickListener {
                        openDetailSheet(item.id)
                    }
                }
                ExchangeStatus.ACCEPTED,
                ExchangeStatus.HANDOVER_PENDING -> {
                    cardBinding.btnActionSecondary.text = "View Details"
                    cardBinding.btnActionSecondary.setTextColor(ContextCompat.getColor(context, R.color.brand_navy))
                    cardBinding.btnActionSecondary.strokeColor = ContextCompat.getColorStateList(context, R.color.border_light)
                    cardBinding.btnActionSecondary.setOnClickListener {
                        openDetailSheet(item.id)
                    }

                    cardBinding.btnActionPrimary.text = "Show QR Pass"
                    cardBinding.btnActionPrimary.setBackgroundColor(ContextCompat.getColor(context, R.color.brand_blue))
                    cardBinding.btnActionPrimary.setOnClickListener {
                        openPassSheet(item)
                    }
                }
                ExchangeStatus.BORROWED,
                ExchangeStatus.OVERDUE -> {
                    cardBinding.btnActionSecondary.visibility = View.VISIBLE
                    cardBinding.btnActionSecondary.text = "View Details"
                    cardBinding.btnActionSecondary.setTextColor(ContextCompat.getColor(context, R.color.brand_navy))
                    cardBinding.btnActionSecondary.strokeColor = ContextCompat.getColorStateList(context, R.color.border_light)
                    cardBinding.btnActionSecondary.setOnClickListener {
                        openDetailSheet(item.id)
                    }

                    cardBinding.btnActionPrimary.text = "Initiate Return"
                    cardBinding.btnActionPrimary.setBackgroundColor(ContextCompat.getColor(context, R.color.brand_turquoise))
                    cardBinding.btnActionPrimary.setOnClickListener {
                        cardBinding.btnActionPrimary.isEnabled = false
                        ExchangeRepository.initiateReturn(item.id) { success, err ->
                            val ctx = context ?: return@initiateReturn
                            if (!isAdded || _binding == null) return@initiateReturn
                            if (success) {
                                Toast.makeText(ctx, "Return initiated! Meet owner to hand back item.", Toast.LENGTH_SHORT).show()
                            } else {
                                cardBinding.btnActionPrimary.isEnabled = true
                                Toast.makeText(ctx, err ?: "Unable to initiate return", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                else -> {
                    cardBinding.btnActionSecondary.visibility = View.GONE
                    cardBinding.btnActionPrimary.text = "View Details"
                    cardBinding.btnActionPrimary.setBackgroundColor(ContextCompat.getColor(context, R.color.brand_navy))
                    cardBinding.btnActionPrimary.setOnClickListener {
                        openDetailSheet(item.id)
                    }
                }
            }
        } else {
            // LEND Tab
            when (effectiveStatus) {
                ExchangeStatus.AWAITING_RESPONSE -> {
                    cardBinding.btnActionSecondary.text = "Decline"
                    cardBinding.btnActionSecondary.setTextColor(ContextCompat.getColor(context, R.color.status_declined_text))
                    cardBinding.btnActionSecondary.strokeColor = ContextCompat.getColorStateList(context, R.color.status_declined_text)
                    cardBinding.btnActionSecondary.setOnClickListener {
                        cardBinding.btnActionSecondary.isEnabled = false
                        cardBinding.btnActionPrimary.isEnabled = false
                        ExchangeRepository.declineRequest(item.id) { success, err ->
                            val ctx = context ?: return@declineRequest
                            if (!isAdded || _binding == null) return@declineRequest
                            if (success) {
                                Toast.makeText(ctx, "Request declined", Toast.LENGTH_SHORT).show()
                            } else {
                                cardBinding.btnActionSecondary.isEnabled = true
                                cardBinding.btnActionPrimary.isEnabled = true
                                Toast.makeText(ctx, err ?: "Unable to decline request", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }

                    cardBinding.btnActionPrimary.text = "Accept"
                    cardBinding.btnActionPrimary.setBackgroundColor(ContextCompat.getColor(context, R.color.brand_blue))
                    cardBinding.btnActionPrimary.setOnClickListener {
                        cardBinding.btnActionPrimary.isEnabled = false
                        cardBinding.btnActionSecondary.isEnabled = false
                        ExchangeRepository.acceptRequest(item.id) { success, err ->
                            val ctx = context ?: return@acceptRequest
                            if (!isAdded || _binding == null) return@acceptRequest
                            if (success) {
                                Toast.makeText(ctx, "Request accepted! Scheduled for handover.", Toast.LENGTH_SHORT).show()
                            } else {
                                cardBinding.btnActionPrimary.isEnabled = true
                                cardBinding.btnActionSecondary.isEnabled = true
                                Toast.makeText(ctx, err ?: "Unable to accept request", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                ExchangeStatus.ACCEPTED,
                ExchangeStatus.HANDOVER_PENDING -> {
                    cardBinding.btnActionSecondary.text = "View Details"
                    cardBinding.btnActionSecondary.setTextColor(ContextCompat.getColor(context, R.color.brand_navy))
                    cardBinding.btnActionSecondary.strokeColor = ContextCompat.getColorStateList(context, R.color.border_light)
                    cardBinding.btnActionSecondary.setOnClickListener {
                        openDetailSheet(item.id)
                    }

                    cardBinding.btnActionPrimary.text = "Confirm Handover"
                    cardBinding.btnActionPrimary.setBackgroundColor(ContextCompat.getColor(context, R.color.brand_blue))
                    cardBinding.btnActionPrimary.setOnClickListener {
                        if (childFragmentManager.findFragmentByTag("HandoverVerificationSheet") != null) {
                            return@setOnClickListener
                        }
                        val sheet = HandoverVerificationBottomSheetFragment.newInstance(
                            expectedExchangeId = item.id,
                            itemTitle = item.title,
                            borrowerName = item.borrowerName
                        )
                        sheet.show(childFragmentManager, "HandoverVerificationSheet")
                    }
                }
                ExchangeStatus.RETURN_PENDING -> {
                    cardBinding.btnActionSecondary.text = "View Details"
                    cardBinding.btnActionSecondary.setTextColor(ContextCompat.getColor(context, R.color.brand_navy))
                    cardBinding.btnActionSecondary.strokeColor = ContextCompat.getColorStateList(context, R.color.border_light)
                    cardBinding.btnActionSecondary.setOnClickListener {
                        openDetailSheet(item.id)
                    }

                    cardBinding.btnActionPrimary.text = "Confirm Return"
                    cardBinding.btnActionPrimary.setBackgroundColor(ContextCompat.getColor(context, R.color.brand_turquoise))
                    cardBinding.btnActionPrimary.setOnClickListener {
                        cardBinding.btnActionPrimary.isEnabled = false
                        ExchangeRepository.confirmReturn(item.id) { success, err ->
                            val ctx = context ?: return@confirmReturn
                            if (!isAdded || _binding == null) return@confirmReturn
                            if (success) {
                                Toast.makeText(ctx, "Return confirmed! Exchange completed.", Toast.LENGTH_SHORT).show()
                            } else {
                                cardBinding.btnActionPrimary.isEnabled = true
                                Toast.makeText(ctx, err ?: "Unable to confirm return", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                else -> {
                    cardBinding.btnActionSecondary.visibility = View.GONE
                    cardBinding.btnActionPrimary.text = "View Details"
                    cardBinding.btnActionPrimary.setBackgroundColor(ContextCompat.getColor(context, R.color.brand_navy))
                    cardBinding.btnActionPrimary.setOnClickListener {
                        openDetailSheet(item.id)
                    }
                }
            }
        }
    }

    private fun openDetailSheet(id: String) {
        val sheet = ExchangeDetailBottomSheetFragment.newInstance(id)
        sheet.show(childFragmentManager, "ExchangeDetailSheet")
    }

    private fun openPassSheet(item: ExchangeItem) {
        val passSheet = ExchangePassBottomSheetFragment.forExchange(item)
        passSheet.show(childFragmentManager, "ExchangePassSheet")
    }

    private fun bindExchangeImage(imageView: ImageView, item: ExchangeItem) {
        val ctx = context ?: return
        ItemPhotoHelper.clearGlide(ctx, imageView)

        val remoteUrl = item.imageUri.trim()
        val density = try { ctx.resources.displayMetrics.density } catch (_: Exception) { 1f }
        val thumbPx = (60 * density).toInt().coerceAtLeast(64)

        if (remoteUrl.startsWith("https://", ignoreCase = true)) {
            try {
                Glide.with(ctx)
                    .load(remoteUrl)
                    .override(thumbPx, thumbPx)
                    .diskCacheStrategy(DiskCacheStrategy.ALL)
                    .placeholder(R.drawable.bg_image_fallback)
                    .listener(object : RequestListener<Drawable> {
                        override fun onLoadFailed(
                            e: GlideException?,
                            model: Any?,
                            target: Target<Drawable>,
                            isFirstResource: Boolean
                        ): Boolean {
                            applyExchangeLocalOrFallback(ctx, imageView, item, thumbPx)
                            return true
                        }

                        override fun onResourceReady(
                            resource: Drawable,
                            model: Any,
                            target: Target<Drawable>?,
                            dataSource: DataSource,
                            isFirstResource: Boolean
                        ): Boolean {
                            return false
                        }
                    })
                    .into(imageView)
                return
            } catch (_: Exception) {
                // Fall through to local/drawable fallback
            }
        }

        applyExchangeLocalOrFallback(ctx, imageView, item, thumbPx)
    }

    private fun applyExchangeLocalOrFallback(
        ctx: android.content.Context,
        imageView: ImageView,
        item: ExchangeItem,
        thumbPx: Int
    ) {
        val localPath = ItemPhotoHelper.getLocalItemPhotoPath(ctx, item.itemId)
        if (!localPath.isNullOrBlank()) {
            val bitmap = ItemPhotoHelper.decodeSampledBitmap(File(localPath), thumbPx, thumbPx)
            if (bitmap != null) {
                imageView.setImageBitmap(bitmap)
                return
            }
        }
        imageView.setImageResource(if (item.drawableRes != 0) item.drawableRes else R.drawable.bg_image_fallback)
    }

    private fun clearContainerGlideTargets(container: LinearLayout, imageViewId: Int) {
        val ctx = context ?: return
        for (i in 0 until container.childCount) {
            val img = container.getChildAt(i).findViewById<ImageView>(imageViewId)
            if (img != null) {
                ItemPhotoHelper.clearGlide(ctx, img)
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding?.let { b ->
            clearContainerGlideTargets(b.layoutExchangeCardsList, R.id.ivItemImage)
        }
        ExchangeRepository.unregisterListener(repoListener)
        _binding = null
    }

    private data class Quadruple<A, B, C, D>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D
    )
}
