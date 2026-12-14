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
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.AppLauncher
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.ShareHelper
import com.orbit.launcher.core.WorkspaceItem
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Material 3 Expressive long-press menu for apps:
 * - Quick Position & Group strip (move left/right, group into folder, enter Rearrange mode)
 * - Async-loaded dynamic shortcuts (0ms menu open)
 * - Pop-up Widget binding, Screen/Folder movement, Dock controls, Hide, App Info, Uninstall.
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
        hasSwipeDownShortcut: Boolean = false,
        onToggleMindful: ((AppEntry) -> Unit)? = null,
        onConfigureSwipeDown: ((AppEntry) -> Unit)? = null
    ) {
        val palette = OrbitTheme.resolve(context)
        fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()

        val subtitle = buildString {
            append(
                when (entry.profile) {
                    ProfileKind.WORK -> "Work app"
                    ProfileKind.PRIVATE -> "Private Space"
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
            // Header icon + subtle quick placement summary
            if (iconPipeline != null) {
                val iconCard = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(20).toFloat()
                        setColor(palette.surfaceContainerHighest)
                    }
                }
                val appIcon = ImageView(context)
                iconPipeline.bind(appIcon, entry, dp(44))
                val pkgText = TextView(context).apply {
                    text = if (isOnHome && onMoveHomeItem != null) {
                        "Position ${homeIndex + 1} of $homeItemCount"
                    } else if (isInDock && dockIndex >= 0) {
                        "Dock slot ${dockIndex + 1} of $dockItemCount"
                    } else {
                        entry.key.packageName
                    }
                    textSize = 13f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextColor(palette.onSurfaceVariant)
                }
                iconCard.addView(appIcon, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) })
                iconCard.addView(pkgText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                root.addView(
                    iconCard,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(10) }
                )
            }

            // Quick Position / Group strip for Home or Dock items
            if ((isOnHome && homeIndex >= 0) || (isInDock && dockIndex >= 0)) {
                val strip = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                if (isOnHome && homeIndex >= 0 && onMoveHomeItem != null) {
                    if (homeIndex > 0) {
                        strip.addView(
                            stripButton(context, palette, "← Left") {
                                sheet.dismiss()
                                onMoveHomeItem(homeIndex, homeIndex - 1)
                            },
                            stripLp(context)
                        )
                    }
                    if (homeIndex < homeItemCount - 1) {
                        strip.addView(
                            stripButton(context, palette, "Right →") {
                                sheet.dismiss()
                                onMoveHomeItem(homeIndex, homeIndex + 1)
                            },
                            stripLp(context)
                        )
                    }
                    if (onAddToExistingFolder != null || onCreateFolderWithApp != null) {
                        strip.addView(
                            stripButton(context, palette, "Group…", accent = true) {
                                sheet.dismiss()
                                showGroupWithFolderSheet(
                                    context = context,
                                    palette = palette,
                                    entry = entry,
                                    homeFolders = homeFolders,
                                    onAddToExistingFolder = onAddToExistingFolder,
                                    onCreateFolderWithApp = onCreateFolderWithApp
                                )
                            },
                            stripLp(context)
                        )
                    }
                    if (onEnterRearrangeMode != null) {
                        strip.addView(
                            stripButton(context, palette, "Rearrange") {
                                sheet.dismiss()
                                onEnterRearrangeMode()
                            },
                            stripLp(context)
                        )
                    }
                } else if (isInDock && dockIndex >= 0 && onMoveDockItem != null) {
                    if (dockIndex > 0) {
                        strip.addView(
                            stripButton(context, palette, "← Left") {
                                sheet.dismiss()
                                onMoveDockItem(dockIndex, dockIndex - 1)
                            },
                            stripLp(context)
                        )
                    }
                    if (dockIndex < dockItemCount - 1) {
                        strip.addView(
                            stripButton(context, palette, "Right →") {
                                sheet.dismiss()
                                onMoveDockItem(dockIndex, dockIndex + 1)
                            },
                            stripLp(context)
                        )
                    }
                }
                if (strip.childCount > 0) {
                    root.addView(
                        strip,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(12) }
                    )
                }
            }

            // Placeholder container populated asynchronously so long-press opens in <1ms
            val shortcutsContainer = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
            }
            root.addView(
                shortcutsContainer,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            )

            // Action items grouped cleanly with Expressive segmented radii
            val actions = ArrayList<ActionSpec>()
            val hasPopup = layout.popupWidgets.containsKey(entry.key.storageKey)
            actions += ActionSpec(
                iconRes = R.drawable.ic_widgets,
                title = if (hasPopup) "Change Pop-up Widget" else "Bind Swipe-Up Pop-up Widget",
                subtitle = "Swipe up on icon to peek widget",
                tintPrimary = true
            ) {
                sheet.dismiss()
                onBindPopupWidget(entry)
            }
            if (hasPopup) {
                actions += ActionSpec(
                    iconRes = R.drawable.ic_close,
                    title = "Remove Pop-up Widget",
                    subtitle = null,
                    tintPrimary = false
                ) {
                    sheet.dismiss()
                    onRemovePopupWidget(entry)
                }
            }
            val pinLabel = when {
                isOnHome -> "Remove from Home"
                homePageCount > 1 -> "Pin to Screen ${currentPageIndex + 1}"
                else -> "Pin to Home"
            }
            actions += ActionSpec(
                iconRes = if (isOnHome) R.drawable.ic_delete else R.drawable.ic_add,
                title = pinLabel,
                subtitle = null,
                tintPrimary = !isOnHome
            ) {
                sheet.dismiss()
                onToggleHome(entry, isOnHome)
            }
            if (isOnHome && homePageCount > 1 && onMoveToPage != null) {
                actions += ActionSpec(
                    iconRes = R.drawable.ic_apps,
                    title = "Move to Another Screen",
                    subtitle = "Choose target home screen",
                    tintPrimary = false,
                    showChevron = true
                ) {
                    sheet.dismiss()
                    showMoveScreenSheet(context, palette, entry, homePageCount, currentPageIndex, onMoveToPage)
                }
            }
            if (isInDock && onRemoveFromDock != null) {
                actions += ActionSpec(
                    iconRes = R.drawable.ic_delete,
                    title = "Remove from Dock",
                    subtitle = null,
                    tintPrimary = false
                ) {
                    sheet.dismiss()
                    onRemoveFromDock(entry)
                }
            } else if (!isInDock && layout.dock.size < 5) {
                actions += ActionSpec(
                    iconRes = R.drawable.ic_apps,
                    title = "Pin to Dock",
                    subtitle = null,
                    tintPrimary = false
                ) {
                    sheet.dismiss()
                    onAddToDock(entry)
                }
            }
            if (onConfigureSwipeDown != null) {
                actions += ActionSpec(
                    iconRes = R.drawable.ic_tune,
                    title = if (hasSwipeDownShortcut) "Edit Swipe-Down Shortcut" else "Assign Swipe-Down Shortcut",
                    subtitle = if (hasSwipeDownShortcut) "Quick launch on icon swipe-down" else "Trigger an app or Orbit action",
                    tintPrimary = false,
                    showChevron = true
                ) {
                    sheet.dismiss()
                    onConfigureSwipeDown(entry)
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
            actions += ActionSpec(
                iconRes = R.drawable.ic_visibility_off,
                title = "Hide from Drawer",
                subtitle = null,
                tintPrimary = false
            ) {
                sheet.dismiss()
                onHideApp(entry)
            }
            actions += ActionSpec(
                iconRes = R.drawable.ic_share,
                title = "Share App",
                subtitle = "Share Play Store link",
                tintPrimary = false
            ) {
                sheet.dismiss()
                ShareHelper.shareApp(context, entry.label, entry.key.packageName)
            }
            actions += ActionSpec(
                iconRes = R.drawable.ic_info,
                title = "App Info",
                subtitle = null,
                tintPrimary = false
            ) {
                sheet.dismiss()
                appLauncher.openAppInfo(entry)
            }
            actions += ActionSpec(
                iconRes = R.drawable.ic_delete,
                title = "Uninstall",
                subtitle = null,
                tintPrimary = false
            ) {
                sheet.dismiss()
                appLauncher.uninstall(entry)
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

            loadAppShortcutsAsync(context, entry) { shortcuts ->
                if (!sheet.isShowing || shortcuts.isEmpty()) return@loadAppShortcutsAsync
                val valid = shortcuts.filter {
                    !(it.shortLabel ?: it.longLabel)?.toString().isNullOrBlank()
                }
                if (valid.isEmpty()) return@loadAppShortcutsAsync
                shortcutsContainer.removeAllViews()
                valid.forEachIndexed { idx, sc ->
                    val label = (sc.shortLabel ?: sc.longLabel)?.toString().orEmpty()
                    shortcutsContainer.addView(
                        OrbitUi.sheetActionRow(
                            context = context,
                            palette = palette,
                            iconRes = R.drawable.ic_sparkle,
                            title = label,
                            subtitle = "App shortcut",
                            pos = OrbitUi.SegmentPos.forIndex(idx, valid.size),
                            tintPrimary = true,
                            bottomMarginDp = if (idx < valid.lastIndex) 2 else 0
                        ) {
                            sheet.dismiss()
                            appLauncher.launchShortcut(sc)
                        }
                    )
                }
                shortcutsContainer.visibility = View.VISIBLE
            }
        }
        dialog.show()
    }

    private data class ActionSpec(
        val iconRes: Int,
        val title: String,
        val subtitle: String?,
        val tintPrimary: Boolean,
        val showChevron: Boolean = false,
        val onClick: () -> Unit
    )

    private fun showGroupWithFolderSheet(
        context: Context,
        palette: OrbitPalette,
        entry: AppEntry,
        homeFolders: List<WorkspaceItem.Folder>,
        onAddToExistingFolder: ((AppEntry, WorkspaceItem.Folder) -> Unit)?,
        onCreateFolderWithApp: ((AppEntry) -> Unit)?
    ) {
        val total = homeFolders.size + if (onCreateFolderWithApp != null) 1 else 0
        if (total == 0) return
        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = "Group ${entry.label}",
            subtitle = "Add to an existing folder or start a new one"
        ) { sheet, col ->
            var idx = 0
            for (folder in homeFolders) {
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = R.drawable.ic_folder,
                        title = folder.title,
                        subtitle = "${folder.apps.size} apps",
                        pos = OrbitUi.SegmentPos.forIndex(idx, total),
                        bottomMarginDp = if (idx < total - 1) 2 else 0
                    ) {
                        sheet.dismiss()
                        onAddToExistingFolder?.invoke(entry, folder)
                    }
                )
                idx++
            }
            if (onCreateFolderWithApp != null) {
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = R.drawable.ic_add,
                        title = "Create New Folder",
                        subtitle = "Pick more apps to group with ${entry.label}",
                        pos = OrbitUi.SegmentPos.forIndex(idx, total),
                        tintPrimary = true,
                        bottomMarginDp = 0
                    ) {
                        sheet.dismiss()
                        onCreateFolderWithApp(entry)
                    }
                )
            }
        }.show()
    }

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
            subtitle = "Select destination home screen"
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

    private fun stripButton(
        context: Context,
        palette: OrbitPalette,
        label: String,
        accent: Boolean = false,
        onClick: () -> Unit
    ): TextView {
        val d = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * d).roundToInt()
        return TextView(context).apply {
            text = label
            textSize = 12.5f
            maxLines = 1
            gravity = Gravity.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            background = OrbitUi.rippleCard(
                fillColor = if (accent) palette.primaryContainer else palette.surfaceContainerHighest,
                radiusPx = dp(16).toFloat(),
                palette = palette
            )
            setTextColor(if (accent) palette.onPrimaryContainer else palette.onSurface)
            setOnClickListener { onClick() }
        }
    }

    private fun stripLp(context: Context): LinearLayout.LayoutParams {
        val margin = (3 * context.resources.displayMetrics.density).roundToInt()
        return LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = margin
            marginEnd = margin
        }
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
