package com.orbit.launcher.workspace

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.AppLauncher
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.BackupPopupWidgetSpec
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.ShareHelper
import com.orbit.launcher.core.WorkspaceItem
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Pixel/iOS-minimal 2-tier long-press menu for apps:
 * - Primary sheet: 40dp App header + 4-icon Quick Action Bar (Pin/Remove, Customize, Info, Uninstall)
 *   + up to 3 dynamic app shortcuts.
 * - Secondary "Customize" sheet: Pop-up Widget, Swipe-Down Shortcut, Mindful Pause, Dock, Move Screen, Share, Hide.
 */
object AppActionMenu {

    private val shortcutExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "OrbitShortcutMenu").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    fun show(
        context: Context,
        entry: AppEntry,
        layout: OrbitLayout,
        appLauncher: AppLauncher,
        iconPipeline: IconPipeline? = null,
        isOnHome: Boolean,
        isInDock: Boolean,
        homeIndex: Int = -1,
        homeItemCount: Int = 0,
        dockIndex: Int = -1,
        dockItemCount: Int = 0,
        homeFolders: List<WorkspaceItem.Folder> = emptyList(),
        homePageCount: Int = 1,
        currentPageIndex: Int = 0,
        onBindPopupWidget: (AppEntry) -> Unit,
        onRemovePopupWidget: (AppEntry) -> Unit,
        onToggleHome: (AppEntry, Boolean) -> Unit,
        onMoveHomeItem: ((Int, Int) -> Unit)? = null,
        onAddToExistingFolder: ((AppEntry, WorkspaceItem.Folder) -> Unit)? = null,
        onCreateFolderWithApp: ((AppEntry) -> Unit)? = null,
        onEnterRearrangeMode: (() -> Unit)? = null,
        onMoveToPage: ((AppEntry, Int) -> Unit)? = null,
        onAddToDock: (AppEntry) -> Unit,
        onMoveDockItem: ((Int, Int) -> Unit)? = null,
        onRemoveFromDock: ((AppEntry) -> Unit)? = null,
        onHideApp: (AppEntry) -> Unit,
        isMindful: Boolean = false,
        onToggleMindful: ((AppEntry) -> Unit)? = null,
        onPinShortcut: ((ShortcutInfo) -> Unit)? = null,
        onKeepActive: ((AppEntry) -> Unit)? = null,
        onRestorePopupWidget: ((AppEntry, BackupPopupWidgetSpec) -> Unit)? = null
    ) {
        val palette = OrbitTheme.resolve(context)
        fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()

        val subtitle = buildString {
            append(
                when (entry.profile) {
                    ProfileKind.WORK -> "Work app"
                    ProfileKind.PRIVATE -> "Private Space"
                    ProfileKind.CLONE -> "Cloned app"
                    else -> "App"
                }
            )
            if (isOnHome) append(" • Screen ${currentPageIndex + 1}")
            if (isInDock) append(" • Dock")
        }

        val dialog = OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = entry.label,
            subtitle = subtitle
        ) { sheet, root ->
            // Compact 4-icon quick action bar
            val quickBar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            if (iconPipeline != null) {
                val miniIconRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(18).toFloat()
                        setColor(palette.surfaceContainerHighest)
                    }
                }
                val appIcon = ImageView(context)
                iconPipeline.bind(appIcon, entry, dp(36))
                val pkgText = TextView(context).apply {
                    text = entry.key.packageName
                    textSize = 12.5f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(palette.onSurfaceVariant)
                }
                miniIconRow.addView(appIcon, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(10) })
                miniIconRow.addView(pkgText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                root.addView(
                    miniIconRow,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(10) }
                )
            }

            quickBar.addView(
                actionTile(
                    context = context,
                    palette = palette,
                    iconRes = if (isOnHome) R.drawable.ic_delete else R.drawable.ic_add,
                    label = if (isOnHome) "Remove" else "Pin",
                    accent = !isOnHome
                ) {
                    sheet.dismiss()
                    onToggleHome(entry, isOnHome)
                },
                tileLp(context, isLast = false)
            )
            quickBar.addView(
                actionTile(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_tune,
                    label = "Customize",
                    accent = true
                ) {
                    sheet.dismiss()
                    showCustomizeSheet(
                        context = context,
                        palette = palette,
                        entry = entry,
                        layout = layout,
                        isOnHome = isOnHome,
                        isInDock = isInDock,
                        homePageCount = homePageCount,
                        currentPageIndex = currentPageIndex,
                        isMindful = isMindful,
                        onBindPopupWidget = onBindPopupWidget,
                        onRestorePopupWidget = onRestorePopupWidget,
                        onRemovePopupWidget = onRemovePopupWidget,
                        onToggleMindful = onToggleMindful,
                        onAddToDock = onAddToDock,
                        onRemoveFromDock = onRemoveFromDock,
                        onMoveToPage = onMoveToPage,
                        onHideApp = onHideApp
                    )
                },
                tileLp(context, isLast = false)
            )
            quickBar.addView(
                actionTile(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_info,
                    label = "Info",
                    accent = false
                ) {
                    sheet.dismiss()
                    appLauncher.openAppInfo(entry)
                },
                tileLp(context, isLast = false)
            )
            quickBar.addView(
                actionTile(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_delete,
                    label = "Uninstall",
                    accent = false
                ) {
                    sheet.dismiss()
                    appLauncher.uninstall(entry)
                },
                tileLp(context, isLast = true)
            )
            root.addView(
                quickBar,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )

            if (onKeepActive != null) {
                val keepActiveRow = OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_timer,
                    title = context.getString(R.string.ws_keep_active),
                    subtitle = context.getString(R.string.ws_timed_presence_with_pocket_shield_micro_scro),
                    pos = OrbitUi.SegmentPos.SINGLE,
                    tintPrimary = true,
                    showChevron = true,
                    bottomMarginDp = 0
                ) {
                    sheet.dismiss()
                    onKeepActive(entry)
                }
                root.addView(
                    keepActiveRow,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(10) }
                )
            }

            // Dynamic App Shortcuts (up to 3) loaded asynchronously
            val shortcutsContainer = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
            }
            root.addView(
                shortcutsContainer,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
            )

            loadAppShortcutsAsync(context, entry) { shortcuts ->
                if (!sheet.isShowing || shortcuts.isEmpty()) return@loadAppShortcutsAsync
                val valid = shortcuts.filter {
                    !(it.shortLabel ?: it.longLabel)?.toString().isNullOrBlank()
                }
                if (valid.isEmpty()) return@loadAppShortcutsAsync
                shortcutsContainer.removeAllViews()
                valid.forEachIndexed { idx, sc ->
                    val label = (sc.shortLabel ?: sc.longLabel)?.toString().orEmpty()
                    val row = OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = R.drawable.ic_sparkle,
                        title = label,
                        subtitle = context.getString(R.string.ws_app_shortcut),
                        pos = OrbitUi.SegmentPos.forIndex(idx, valid.size),
                        tintPrimary = true,
                        bottomMarginDp = if (idx < valid.lastIndex) 2 else 0
                    ) {
                        sheet.dismiss()
                        appLauncher.launchShortcut(sc)
                    }
                    if (onPinShortcut != null) {
                        val pinChip = TextView(context).apply {
                            text = context.getString(R.string.ws_pin)
                            textSize = 12f
                            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                            setTextColor(palette.onPrimaryContainer)
                            setPadding(dp(11), dp(6), dp(11), dp(6))
                            background = OrbitUi.rippleCard(palette.primaryContainer, dp(14).toFloat(), palette)
                            contentDescription = "Pin $label to Home"
                            setOnClickListener {
                                sheet.dismiss()
                                onPinShortcut(sc)
                            }
                        }
                        row.addView(
                            pinChip,
                            LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { marginStart = dp(8) }
                        )
                    }
                    shortcutsContainer.addView(row)
                }
                shortcutsContainer.visibility = View.VISIBLE
            }
        }
        dialog.show()
    }

    private fun showCustomizeSheet(
        context: Context,
        palette: OrbitPalette,
        entry: AppEntry,
        layout: OrbitLayout,
        isOnHome: Boolean,
        isInDock: Boolean,
        homePageCount: Int,
        currentPageIndex: Int,
        isMindful: Boolean,
        onBindPopupWidget: (AppEntry) -> Unit,
        onRemovePopupWidget: (AppEntry) -> Unit,
        onToggleMindful: ((AppEntry) -> Unit)?,
        onAddToDock: (AppEntry) -> Unit,
        onRemoveFromDock: ((AppEntry) -> Unit)?,
        onMoveToPage: ((AppEntry, Int) -> Unit)?,
        onHideApp: (AppEntry) -> Unit,
        onRestorePopupWidget: ((AppEntry, BackupPopupWidgetSpec) -> Unit)? = null
    ) {
        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = "Customize ${entry.label}",
            subtitle = context.getString(R.string.ws_focus_widgets_placement)
        ) { sheet, root ->
            val actions = ArrayList<ActionSpec>()
            val hasLivePopup = layout.popupWidgets.containsKey(entry.key.storageKey)
            val pendingPopup = layout.pendingPopupWidgetFor(entry.key.storageKey)
            val hasAnyPopup = hasLivePopup || pendingPopup != null
            if (!hasLivePopup && pendingPopup != null && onRestorePopupWidget != null) {
                actions += ActionSpec(
                    iconRes = R.drawable.ic_widgets,
                    title = "Restore Pop-up Widget",
                    subtitle = pendingPopup.label.ifBlank { "Tap to restore backed-up swipe-up widget" },
                    tintPrimary = true
                ) {
                    sheet.dismiss()
                    onRestorePopupWidget(entry, pendingPopup)
                }
            }
            actions += ActionSpec(
                iconRes = R.drawable.ic_widgets,
                title = if (hasAnyPopup) "Change Pop-up Widget" else "Bind Swipe-Up Pop-up Widget",
                subtitle = context.getString(R.string.ws_swipe_up_on_icon_to_peek_widget),
                tintPrimary = !hasAnyPopup
            ) {
                sheet.dismiss()
                onBindPopupWidget(entry)
            }
            if (hasAnyPopup) {
                actions += ActionSpec(
                    iconRes = R.drawable.ic_close,
                    title = context.getString(R.string.ws_remove_pop_up_widget),
                    subtitle = null,
                    tintPrimary = false
                ) {
                    sheet.dismiss()
                    onRemovePopupWidget(entry)
                }
            }
            if (onToggleMindful != null) {
                actions += ActionSpec(
                    iconRes = R.drawable.ic_shield,
                    title = if (isMindful) "Disable Mindful Pause" else "Enable Mindful Pause",
                    subtitle = if (isMindful) "Launch immediately without check-in" else "Add a 2-second pause before opening",
                    tintPrimary = !isMindful
                ) {
                    sheet.dismiss()
                    onToggleMindful(entry)
                }
            }
            if (isInDock && onRemoveFromDock != null) {
                actions += ActionSpec(
                    iconRes = R.drawable.ic_delete,
                    title = context.getString(R.string.ws_remove_from_dock),
                    subtitle = null,
                    tintPrimary = false
                ) {
                    sheet.dismiss()
                    onRemoveFromDock(entry)
                }
            } else if (!isInDock) {
                actions += ActionSpec(
                    iconRes = R.drawable.ic_apps,
                    title = context.getString(R.string.ws_pin_to_dock),
                    subtitle = null,
                    tintPrimary = false
                ) {
                    sheet.dismiss()
                    onAddToDock(entry)
                }
            }
            if (isOnHome && homePageCount > 1 && onMoveToPage != null) {
                actions += ActionSpec(
                    iconRes = R.drawable.ic_apps,
                    title = context.getString(R.string.ws_move_to_another_screen),
                    subtitle = context.getString(R.string.ws_choose_target_home_screen),
                    tintPrimary = false,
                    showChevron = true
                ) {
                    sheet.dismiss()
                    showMoveScreenSheet(context, palette, entry, homePageCount, currentPageIndex, onMoveToPage)
                }
            }
            actions += ActionSpec(
                iconRes = R.drawable.ic_share,
                title = context.getString(R.string.ws_share_app),
                subtitle = context.getString(R.string.ws_share_play_store_link),
                tintPrimary = false
            ) {
                sheet.dismiss()
                ShareHelper.shareApp(context, entry.label, entry.key.packageName)
            }
            actions += ActionSpec(
                iconRes = R.drawable.ic_visibility_off,
                title = context.getString(R.string.ws_hide_from_drawer),
                subtitle = null,
                tintPrimary = false
            ) {
                sheet.dismiss()
                onHideApp(entry)
            }

            actions.forEachIndexed { idx, spec ->
                val pos = OrbitUi.SegmentPos.forIndex(idx, actions.size)
                root.addView(
                    OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = spec.iconRes,
                        title = spec.title,
                        subtitle = spec.subtitle,
                        pos = pos,
                        tintPrimary = spec.tintPrimary,
                        showChevron = spec.showChevron,
                        bottomMarginDp = if (idx < actions.lastIndex) 2 else 0,
                        onClick = spec.onClick
                    )
                )
            }
        }.show()
    }

    private fun actionTile(
        context: Context,
        palette: OrbitPalette,
        iconRes: Int,
        label: String,
        accent: Boolean,
        onClick: () -> Unit
    ): LinearLayout {
        val d = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * d).roundToInt()
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setPadding(dp(6), dp(10), dp(6), dp(10))
            background = OrbitUi.rippleCard(
                fillColor = if (accent) palette.primaryContainer else palette.surfaceContainerHighest,
                radiusPx = dp(18).toFloat(),
                palette = palette
            )
            val icon = ImageView(context).apply {
                setImageDrawable(ContextCompat.getDrawable(context, iconRes))
                setColorFilter(if (accent) palette.onPrimaryContainer else palette.onSurface)
            }
            val tv = TextView(context).apply {
                text = label
                textSize = 11.5f
                maxLines = 1
                gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(if (accent) palette.onPrimaryContainer else palette.onSurface)
                setPadding(0, dp(4), 0, 0)
            }
            addView(icon, LinearLayout.LayoutParams(dp(20), dp(20)))
            addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            setOnClickListener { onClick() }
        }
    }

    private fun tileLp(context: Context, isLast: Boolean): LinearLayout.LayoutParams {
        val gap = (6 * context.resources.displayMetrics.density).roundToInt()
        return LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (!isLast) marginEnd = gap
        }
    }

    private data class ActionSpec(
        val iconRes: Int,
        val title: String,
        val subtitle: String?,
        val tintPrimary: Boolean,
        val showChevron: Boolean = false,
        val onClick: () -> Unit
    )

    private fun showMoveScreenSheet(
        context: Context,
        palette: OrbitPalette,
        entry: AppEntry,
        homePageCount: Int,
        currentPageIndex: Int,
        onMoveToPage: (AppEntry, Int) -> Unit
    ) {
        val targets = (0 until homePageCount).filter { it != currentPageIndex }
        if (targets.isEmpty()) return
        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = "Move ${entry.label}",
            subtitle = context.getString(R.string.ws_select_destination_home_screen)
        ) { sheet, col ->
            targets.forEachIndexed { idx, targetIdx ->
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = R.drawable.ic_apps,
                        title = "Screen ${targetIdx + 1}",
                        pos = OrbitUi.SegmentPos.forIndex(idx, targets.size),
                        tintPrimary = idx == 0,
                        bottomMarginDp = if (idx < targets.lastIndex) 2 else 0
                    ) {
                        sheet.dismiss()
                        onMoveToPage(entry, targetIdx)
                    }
                )
            }
        }.show()
    }

    private fun loadAppShortcutsAsync(
        context: Context,
        entry: AppEntry,
        onLoaded: (List<ShortcutInfo>) -> Unit
    ) {
        val appContext = context.applicationContext
        shortcutExecutor.execute {
            val la = appContext.getSystemService(LauncherApps::class.java)
            val list = if (la != null && runCatching { la.hasShortcutHostPermission() }.getOrDefault(false)) {
                runCatching {
                    val query = LauncherApps.ShortcutQuery()
                        .setPackage(entry.key.packageName)
                        .setQueryFlags(
                            LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                                LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST
                        )
                    val user = entry.user ?: Process.myUserHandle()
                    la.getShortcuts(query, user).orEmpty().take(3)
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            mainHandler.post { onLoaded(list) }
        }
    }
}
