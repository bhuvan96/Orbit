package com.orbit.launcher

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView

internal data class PagerSlot(val id: String, val view: View)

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
        holder.container.removeAllViews()
        super.onViewRecycled(holder)
    }
}
