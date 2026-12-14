package com.orbit.launcher.workspace

import android.content.Context
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi

/**
 * Material 3 Expressive bottom sheet for assigning a custom swipe-down shortcut
 * (quick action or companion app) to any Home/Dock icon.
 */
object SwipeShortcutPickerSheet {

    const val ACTION_SEARCH = "action:search"
    const val ACTION_NOTE = "action:note"
    const val ACTION_AUDIO = "action:audio"
    const val ACTION_LOCK = "action:lock"

    fun show(
        context: Context,
        sourceApp: AppEntry,
        currentBinding: String?,
        allApps: List<AppEntry>,
        iconPipeline: IconPipeline,
        onAssigned: (String?) -> Unit
    ) {
        val palette = OrbitTheme.resolve(context)
        val presets = listOf(
            Triple(R.drawable.ic_search, "Search Orbit", ACTION_SEARCH),
            Triple(R.drawable.ic_note, "Quick Capture", ACTION_NOTE),
            Triple(R.drawable.ic_headphones, "Audio Output", ACTION_AUDIO),
            Triple(R.drawable.ic_lock, "Lock Screen", ACTION_LOCK)
        )

        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = "Swipe Down on ${sourceApp.label}",
            subtitle = "Trigger a fast action or launch a companion app"
        ) { sheet, col ->
            val rowCount = presets.size + 1 + if (currentBinding != null) 1 else 0
            presets.forEachIndexed { idx, (iconRes, label, targetKey) ->
                val isSelected = currentBinding == targetKey
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = iconRes,
                        title = label,
                        subtitle = if (isSelected) "Active shortcut" else null,
                        pos = OrbitUi.SegmentPos.forIndex(idx, rowCount),
                        tintPrimary = isSelected,
                        bottomMarginDp = 2
                    ) {
                        sheet.dismiss()
                        onAssigned(targetKey)
                    }
                )
            }

            val pickAppIdx = presets.size
            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_apps,
                    title = "Launch Companion App…",
                    subtitle = "Choose any installed app",
                    pos = OrbitUi.SegmentPos.forIndex(pickAppIdx, rowCount),
                    tintPrimary = true,
                    showChevron = true,
                    bottomMarginDp = if (currentBinding != null) 2 else 0
                ) {
                    sheet.dismiss()
                    AppPickerSheet.show(
                        context = context,
                        title = "Companion App for ${sourceApp.label}",
                        actionLabel = "Set Shortcut",
                        apps = allApps,
                        iconPipeline = iconPipeline,
                        excludeKeys = setOf(sourceApp.key),
                        minSelection = 1
                    ) { _, picked ->
                        picked.firstOrNull()?.let { onAssigned(it.storageKey) }
                    }
                }
            )

            if (currentBinding != null) {
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = R.drawable.ic_close,
                        title = "Clear Shortcut",
                        pos = OrbitUi.SegmentPos.BOTTOM,
                        bottomMarginDp = 0
                    ) {
                        sheet.dismiss()
                        onAssigned(null)
                    }
                )
            }
        }.show()
    }
}
