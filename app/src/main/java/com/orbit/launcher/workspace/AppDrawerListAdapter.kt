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

    inner class DrawerVH(private val tile: IconTileView) : RecyclerView.ViewHolder(tile) {
        fun bind(entry: AppEntry, badgeCount: Int, hasPopupWidget: Boolean) {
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
            tile.onLongPressArmed = {
                if (isDrawerOpen() && canBeginDrag()) {
                    onArmTile(entry, tile)
                }
            }
            tile.onClick = { onAppClick(entry, tile) }
            tile.onLongPress = { onAppLongPress(entry, tile) }
            tile.onSwipeUp = { onAppSwipeUp(entry, tile) }
        }
    }

    companion object {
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
                row.removeAllViews()
                return false
            }
            while (pool.size < entries.size) {
                pool += IconTileView(context)
            }
            row.removeAllViews()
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
                    hasPopupWidget = layout.popupWidgets.containsKey(entry.key.storageKey),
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
                row.addView(
                    tile,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                )
            }
            return true
        }
    }
}
