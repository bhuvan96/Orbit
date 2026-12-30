package com.orbit.launcher.workspace

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.ui.dp

internal sealed interface DrawerRow {
    val id: String

    data class App(
        override val id: String,
        val entry: AppEntry,
        val badgeCount: Int,
        val hasPopupWidget: Boolean
    ) : DrawerRow
}

internal class AppDrawerListAdapter(
    private val iconPipelineProvider: () -> IconPipeline?,
    private val paletteProvider: () -> OrbitPalette,
    private val prefsProvider: () -> OrbitPrefs,
    private val canBeginDrag: () -> Boolean,
    private val isDrawerOpen: () -> Boolean,
    private val onArmTile: (AppEntry, IconTileView) -> Unit,
    private val onAppClick: (AppEntry, View) -> Unit,
    private val onAppLongPress: (AppEntry, View) -> Unit,
    private val onAppSwipeUp: (AppEntry, View) -> Unit
) : ListAdapter<DrawerRow, AppDrawerListAdapter.DrawerVH>(RowDiff) {

    private object RowDiff : DiffUtil.ItemCallback<DrawerRow>() {
        override fun areItemsTheSame(oldItem: DrawerRow, newItem: DrawerRow): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: DrawerRow, newItem: DrawerRow): Boolean =
            oldItem == newItem

        override fun getChangePayload(oldItem: DrawerRow, newItem: DrawerRow): Any? {
            if (oldItem is DrawerRow.App && newItem is DrawerRow.App &&
                oldItem.entry == newItem.entry &&
                oldItem.hasPopupWidget == newItem.hasPopupWidget &&
                oldItem.badgeCount != newItem.badgeCount
            ) {
                return BADGE_ONLY
            }
            return null
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DrawerVH {
        val tile = IconTileView(parent.context).apply {
            layoutParams = RecyclerView.LayoutParams(
                RecyclerView.LayoutParams.MATCH_PARENT,
                RecyclerView.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = parent.dp(8)
            }
        }
        return DrawerVH(tile)
    }

    override fun onBindViewHolder(holder: DrawerVH, position: Int) {
        val row = getItem(position) as DrawerRow.App
        holder.bind(row.entry, row.badgeCount, row.hasPopupWidget)
    }

    override fun onBindViewHolder(holder: DrawerVH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it === BADGE_ONLY }) {
            val row = getItem(position) as DrawerRow.App
            holder.bindBadgeOnly(row.badgeCount)
            return
        }
        super.onBindViewHolder(holder, position, payloads)
    }

    inner class DrawerVH(private val tile: IconTileView) : RecyclerView.ViewHolder(tile) {
        private var boundEntry: AppEntry? = null

        init {
            tile.onLongPressArmed = {
                val entry = boundEntry
                if (entry != null && isDrawerOpen() && canBeginDrag()) {
                    onArmTile(entry, tile)
                }
            }
            tile.onClick = { boundEntry?.let { onAppClick(it, tile) } }
            tile.onLongPress = { boundEntry?.let { onAppLongPress(it, tile) } }
            tile.onSwipeUp = { boundEntry?.let { onAppSwipeUp(it, tile) } }
        }

        fun bind(entry: AppEntry, badgeCount: Int, hasPopupWidget: Boolean) {
            boundEntry = entry
            val pipeline = iconPipelineProvider() ?: return
            tile.bindApp(
                entry = entry,
                iconPipeline = pipeline,
                palette = paletteProvider(),
                prefs = prefsProvider(),
                badgeCount = badgeCount,
                hasPopupWidget = hasPopupWidget,
                showLabel = true,
                iconSizeDp = 54,
                onSurfaceLabel = true
            )
            tile.enableLongPressDrag = canBeginDrag()
        }

        fun bindBadgeOnly(badgeCount: Int) {
            tile.updateBadgeCount(badgeCount, paletteProvider())
        }
    }

    companion object {
        private val BADGE_ONLY = Any()

        /**
         * Shared horizontal pooled IconTileView strip binder used by both Frequent/Smart strip
         * and inline search app matches.
         */
        fun bindTileStrip(
            context: Context,
            row: LinearLayout,
            pool: MutableList<IconTileView>,
            entries: List<AppEntry>,
            iconPipeline: IconPipeline?,
            palette: OrbitPalette,
            prefs: OrbitPrefs,
            layout: OrbitLayout,
            badgeCounts: Map<String, Int>,
            iconSizeDp: Int,
            canBeginDrag: Boolean,
            isDrawerOpen: () -> Boolean,
            onArmTile: (AppEntry, IconTileView) -> Unit,
            onClick: (AppEntry, IconTileView) -> Unit,
            onLongPress: (AppEntry, IconTileView) -> Unit,
            onSwipeUp: (AppEntry, IconTileView) -> Unit
        ): Boolean {
            if (entries.isEmpty() || iconPipeline == null) {
                if (row.childCount > 0) row.removeAllViews()
                return false
            }
            while (pool.size < entries.size) {
                pool += IconTileView(context)
            }
            val canReuse = row.childCount == entries.size &&
                entries.indices.all { idx -> row.getChildAt(idx) === pool[idx] }
            if (!canReuse) {
                row.removeAllViews()
            }
            entries.forEachIndexed { idx, entry ->
                val tile = pool[idx]
                tile.cancelPendingLongPress()
                SpringPhysics.resetTransforms(tile)
                tile.alpha = 1f
                tile.bindApp(
                    entry = entry,
                    iconPipeline = iconPipeline,
                    palette = palette,
                    prefs = prefs,
                    badgeCount = badgeCounts[entry.key.packageName] ?: 0,
                    hasPopupWidget = layout.hasPopupWidgetOrPending(entry.key.storageKey),
                    showLabel = true,
                    iconSizeDp = iconSizeDp,
                    onSurfaceLabel = true
                )
                tile.enableLongPressDrag = canBeginDrag
                tile.onLongPressArmed = {
                    if (isDrawerOpen() && canBeginDrag) {
                        onArmTile(entry, tile)
                    }
                }
                tile.onClick = { onClick(entry, tile) }
                tile.onLongPress = { onLongPress(entry, tile) }
                tile.onSwipeUp = { onSwipeUp(entry, tile) }
                if (!canReuse) {
                    (tile.parent as? ViewGroup)?.removeView(tile)
                    row.addView(
                        tile,
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    )
                }
            }
            return true
        }
    }
}
