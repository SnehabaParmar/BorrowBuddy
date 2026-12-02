package com.borrowbuddy.app.adapter

import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.borrowbuddy.app.R
import com.borrowbuddy.app.databinding.ItemMyListingGridCardBinding
import com.borrowbuddy.app.model.CampusItem
import com.borrowbuddy.app.model.ItemRepository
import com.borrowbuddy.app.model.OwnerListingBadgeStatus
import com.borrowbuddy.app.util.CampusLocationResolver
import com.borrowbuddy.app.util.ItemPhotoHelper
import com.google.firebase.auth.FirebaseAuth

class MyListingsAdapter(
    private var items: List<CampusItem>,
    private val currentUidProvider: () -> String? = {
        try {
            FirebaseAuth.getInstance().currentUser?.uid
        } catch (_: Exception) {
            null
        }
    },
    private val onToggleAvailability: ((CampusItem) -> Unit)? = null,
    private val onItemClick: (CampusItem) -> Unit
) : RecyclerView.Adapter<MyListingsAdapter.ListingViewHolder>() {

    private var updatingItemIds: Set<String> = emptySet()

    inner class ListingViewHolder(val binding: ItemMyListingGridCardBinding) :
        RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ListingViewHolder {
        val binding = ItemMyListingGridCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ListingViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ListingViewHolder, position: Int) {
        val item = items[position]
        val context = holder.itemView.context

        with(holder.binding) {
            tvItemTitle.text = item.title
            tvItemCategoryCondition.text = "${item.category} • ${item.condition}"
            tvItemSpot.text = CampusLocationResolver.sanitizePickupSpotForDisplay(item.pickupSpot)
            tvItemDuration.text = item.maxDuration
            tvRating.text = item.rating

            // Price badge
            if (item.isFree) {
                tvPriceBadge.text = "FREE"
                tvPriceBadge.setBackgroundResource(R.drawable.bg_badge_free)
                tvPriceBadge.setTextColor(ContextCompat.getColor(context, R.color.white))
            } else {
                tvPriceBadge.text = item.priceLabel
                tvPriceBadge.setBackgroundResource(R.drawable.bg_badge_paid)
                tvPriceBadge.setTextColor(ContextCompat.getColor(context, R.color.white))
            }

            // Availability badge & owner Pause/Resume control
            val uiState = ItemRepository.resolveOwnerListingUiState(
                item = item,
                currentUid = currentUidProvider()
            )
            applyAvailabilityBadge(tvAvailabilityBadge, uiState.badgeStatus, uiState.badgeLabel)

            val isUpdating = updatingItemIds.contains(item.id)
            if (uiState.showToggleControl && onToggleAvailability != null) {
                btnToggleAvailability.visibility = View.VISIBLE
                val canTap = uiState.canToggleAvailability && !isUpdating
                btnToggleAvailability.isEnabled = canTap
                btnToggleAvailability.alpha = if (canTap) 1.0f else 0.55f
                btnToggleAvailability.text = if (isUpdating) "Updating..." else uiState.toggleButtonText
                btnToggleAvailability.setOnClickListener {
                    if (canTap) {
                        onToggleAvailability.invoke(item)
                    }
                }
            } else {
                btnToggleAvailability.visibility = View.GONE
                btnToggleAvailability.setOnClickListener(null)
            }

            // Image handling: remote Cloudinary HTTPS via Glide, local on-device file, or category fallback
            ItemPhotoHelper.loadItemPhoto(
                context = context,
                imageView = ivItemImage,
                item = item,
                fallbackContainer = layoutFallback,
                fallbackIcon = ivFallbackIcon,
                targetSizeDp = 140
            )

            root.setOnClickListener {
                onItemClick(item)
            }
        }
    }

    override fun getItemCount(): Int = items.size

    fun setUpdatingItemIds(ids: Set<String>) {
        updatingItemIds = ids.toSet()
        notifyDataSetChanged()
    }

    fun updateList(newItems: List<CampusItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    companion object {
        fun applyAvailabilityBadge(
            badgeView: TextView,
            badgeStatus: OwnerListingBadgeStatus,
            label: String = badgeStatus.label
        ) {
            val ctx = badgeView.context
            val (bgRes, textColorRes) = when (badgeStatus) {
                OwnerListingBadgeStatus.AVAILABLE -> R.drawable.bg_badge_free to R.color.white
                OwnerListingBadgeStatus.PAUSED -> R.drawable.bg_badge_completed to R.color.status_completed_text
                OwnerListingBadgeStatus.UPCOMING -> R.drawable.bg_badge_pending to R.color.status_pending_text
                OwnerListingBadgeStatus.EXPIRED -> R.drawable.bg_badge_declined to R.color.status_declined_text
                OwnerListingBadgeStatus.RESERVED -> R.drawable.bg_badge_return to R.color.status_return_text
                OwnerListingBadgeStatus.HANDOVER_IN_PROGRESS -> R.drawable.bg_badge_return to R.color.status_return_text
                OwnerListingBadgeStatus.LENT_OUT -> R.drawable.bg_badge_active to R.color.status_active_text
            }
            badgeView.text = label
            badgeView.setBackgroundResource(bgRes)
            badgeView.setTextColor(ContextCompat.getColor(ctx, textColorRes))
        }
    }

    private fun getFallbackDrawable(item: CampusItem): Int {
        val titleLower = item.title.lowercase()
        val descLower = item.description.lowercase()
        val cat = item.category.uppercase()

        return when {
            titleLower.contains("calc") || descLower.contains("calc") -> R.drawable.item_calculator
            titleLower.contains("dongle") || titleLower.contains("hdmi") || titleLower.contains("hub") || descLower.contains("type-c") -> R.drawable.item_dongle
            titleLower.contains("note") || titleLower.contains("dsa") || titleLower.contains("study") -> R.drawable.item_notes
            titleLower.contains("arduino") || titleLower.contains("robot") || titleLower.contains("sensor") -> R.drawable.item_arduino
            titleLower.contains("coat") || titleLower.contains("apron") || titleLower.contains("lab") -> R.drawable.item_lab_coat
            titleLower.contains("tripod") || titleLower.contains("camera") || titleLower.contains("mount") -> R.drawable.item_tripod
            titleLower.contains("cable") || titleLower.contains("charger") || titleLower.contains("usb") -> R.drawable.item_cables
            titleLower.contains("book") || titleLower.contains("dbms") || titleLower.contains("concept") -> R.drawable.item_dbms_book
            titleLower.contains("badminton") || titleLower.contains("racket") || titleLower.contains("sport") -> R.drawable.item_badminton
            titleLower.contains("clicker") || titleLower.contains("presenter") || titleLower.contains("remote") -> R.drawable.item_clicker
            cat == "BOOKS" -> R.drawable.item_notes
            cat == "LAB" -> R.drawable.item_lab_coat
            cat == "EVENT" -> R.drawable.item_tripod
            cat == "SPORTS" -> R.drawable.item_badminton
            cat == "STATIONERY" -> R.drawable.item_calculator
            else -> R.drawable.item_calculator
        }
    }

    private fun getCategoryIcon(category: String): Int {
        return when (category.uppercase()) {
            "TECH" -> R.drawable.ic_cat_tech
            "BOOKS" -> R.drawable.ic_cat_books
            "LAB" -> R.drawable.ic_cat_lab
            "EVENT" -> R.drawable.ic_cat_event
            "STATIONERY" -> R.drawable.ic_cat_stationery
            "SPORTS" -> R.drawable.ic_cat_sports
            "BUSINESS" -> R.drawable.ic_cat_business
            "CAMPUS" -> R.drawable.ic_cat_campus
            else -> R.drawable.ic_cat_tech
        }
    }
}
