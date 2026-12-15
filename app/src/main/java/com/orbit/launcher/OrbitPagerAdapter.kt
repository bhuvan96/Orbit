package com.orbit.launcher

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView

internal data class PagerSlot(val id: String, val view: View)

/**
 * Pure JVM-testable slot-index math for the Home pager & Edit Mode peeking carousel
 * (handling optional Feed at slot 0 and optional trailing "+ New Screen" ghost card).
 */
internal object EditCarouselSlotMath {
    const val FEED_SLOT_ID = "__feed__"
    const val ADD_PAGE_SLOT_ID = "__add_page__"

    fun homeStartIndex(feedEnabled: Boolean): Int = if (feedEnabled) 1 else 0

    fun shouldShowTrailingAddCard(inEditMode: Boolean, homePageCount: Int, maxHomePages: Int): Boolean =
        inEditMode && homePageCount < maxHomePages

    fun totalSlots(feedEnabled: Boolean, homePageCount: Int, hasTrailingAddCard: Boolean): Int =
        homeStartIndex(feedEnabled) + homePageCount + if (hasTrailingAddCard) 1 else 0

    fun isTrailingAddSlot(position: Int, feedEnabled: Boolean, homePageCount: Int, hasTrailingAddCard: Boolean): Boolean =
        hasTrailingAddCard && position == homeStartIndex(feedEnabled) + homePageCount

    fun clampHomeIndex(position: Int, feedEnabled: Boolean, homePageCount: Int): Int {
        if (homePageCount <= 0) return 0
        return (position - homeStartIndex(feedEnabled)).coerceIn(0, homePageCount - 1)
    }
}

/**
 * DiffUtil-backed ViewPager2 adapter with collision-free monotonic Long stable IDs.
 */
internal class OrbitPagerAdapter : RecyclerView.Adapter<OrbitPagerAdapter.PageVH>() {

    class PageVH(val container: FrameLayout) : RecyclerView.ViewHolder(container)

    private var slots: List<PagerSlot> = emptyList()
    private val stableIds = HashMap<String, Long>(16)
    private var nextStableId = 1L

    init {
        setHasStableIds(true)
    }

    fun submitPages(nextSlots: List<PagerSlot>) {
        val oldSlots = slots
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldSlots.size
            override fun getNewListSize(): Int = nextSlots.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldSlots[oldItemPosition].id == nextSlots[newItemPosition].id

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldSlots[oldItemPosition].view === nextSlots[newItemPosition].view
        })
        slots = nextSlots
        diff.dispatchUpdatesTo(this)
    }

    override fun getItemCount(): Int = slots.size

    override fun getItemId(position: Int): Long =
        stableIds.getOrPut(slots[position].id) { nextStableId++ }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageVH {
        val container = FrameLayout(parent.context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        return PageVH(container)
    }

    override fun onBindViewHolder(holder: PageVH, position: Int) {
        resetContainerTransforms(holder.container)
        val pageView = slots[position].view
        if (pageView.parent !== holder.container) {
            (pageView.parent as? ViewGroup)?.removeView(pageView)
            holder.container.removeAllViews()
            holder.container.addView(
                pageView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
    }

    override fun onViewRecycled(holder: PageVH) {
        resetContainerTransforms(holder.container)
        holder.container.removeAllViews()
        super.onViewRecycled(holder)
    }

    private fun resetContainerTransforms(container: FrameLayout) {
        container.animate().cancel()
        container.scaleX = 1f
        container.scaleY = 1f
        container.alpha = 1f
        container.translationX = 0f
        container.translationY = 0f
    }
}
