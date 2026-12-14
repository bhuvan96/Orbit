package com.orbit.launcher

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.lifecycle.lifecycleScope
import com.google.android.material.materialswitch.MaterialSwitch
import com.orbit.launcher.apps.IconRenderStyle
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.SwipeDownAction
import com.orbit.launcher.screenshot.ScreenshotHelper
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.workspace.AppPickerSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Material 3 Expressive Settings Hub with clean categorized sub-pages,
 * smooth in-place navigation, interactive Focus & Mindful Pause picker,
 * and portable .orbit.json backup/restore.
 */
class SettingsActivity : AppCompatActivity() {

    private enum class SettingsPage(val title: String) {
        HUB("Orbit Settings"),
        APPEARANCE("Icons & Appearance"),
        HOME_LAYOUT("Home & Layout"),
        GESTURES("Gestures & Shortcuts"),
        SMARTSPACE("Smartspace & Feed"),
        FOCUS_MINDFUL("Focus & Mindful Pause"),
        PERMISSIONS("Permissions & Privacy"),
        BACKUP("Backup & Hidden Apps")
    }

    private lateinit var graph: AppGraph
    private lateinit var rootScroll: ScrollView
    private lateinit var contentCol: LinearLayout
    private lateinit var ui: SettingsComponents
    private lateinit var palette: OrbitPalette
    private var currentPage: SettingsPage = SettingsPage.HUB

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        graph.smartspace.refreshPermissions()
        graph.screenshotWatcher.start()
        rebuildUi()
    }

    private val roleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        rebuildUi()
    }

    private val exportBackupLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val payload = graph.store.exportBackupJson()
                    contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(payload.toByteArray(Charsets.UTF_8))
                    } ?: error("Cannot write output stream")
                }
            }
            if (result.isSuccess) {
                Toast.makeText(this@SettingsActivity, "Orbit backup exported", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this@SettingsActivity, "Export failed", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val parsed = withContext(Dispatchers.IO) {
                val raw = SettingsSystemHelper.readBoundedUtf8(
                    this@SettingsActivity,
                    uri,
                    OrbitBackupManager.MAX_BACKUP_BYTES
                ) ?: return@withContext null
                OrbitBackupManager.decodeBackup(raw)
            }
            if (parsed == null) {
                Toast.makeText(this@SettingsActivity, "Invalid or oversized Orbit backup file", Toast.LENGTH_SHORT).show()
                return@launch
            }
            graph.store.restoreFromBackup(parsed)
            Toast.makeText(this@SettingsActivity, "Orbit backup restored", Toast.LENGTH_SHORT).show()
            rebuildUi()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        graph = (application as OrbitApp).graph

        rootScroll = ScrollView(this).apply {
            overScrollMode = android.view.View.OVER_SCROLL_NEVER
        }
        contentCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(18), dp(28))
        }
        ui = SettingsComponents(this, contentCol) { palette }
        rootScroll.addView(
            contentCol,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )
        setContentView(rootScroll)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackProgressed(backEvent: BackEventCompat) {
                if (currentPage != SettingsPage.HUB) {
                    val p = backEvent.progress.coerceIn(0f, 1f)
                    val dir = if (backEvent.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
                    contentCol.translationX = dir * dp(28) * p
                    contentCol.alpha = 1f - 0.16f * p
                }
            }

            override fun handleOnBackCancelled() {
                if (currentPage != SettingsPage.HUB) {
                    SpringPhysics.animate(contentCol, DynamicAnimation.TRANSLATION_X, 0f)
                    SpringPhysics.animate(contentCol, DynamicAnimation.ALPHA, 1f)
                }
            }

            override fun handleOnBackPressed() {
                contentCol.translationX = 0f
                contentCol.alpha = 1f
                if (currentPage != SettingsPage.HUB) {
                    navigateTo(SettingsPage.HUB)
                } else {
                    finish()
                }
            }
        })

        ViewCompat.setOnApplyWindowInsetsListener(rootScroll) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            contentCol.setPadding(dp(18), bars.top + dp(12), dp(18), bars.bottom + dp(24))
            insets
        }
        ViewCompat.requestApplyInsets(rootScroll)
    }

    override fun onResume() {
        super.onResume()
        graph.smartspace.refreshPermissions()
        rebuildUi()
    }

    private fun navigateTo(page: SettingsPage) {
        if (currentPage == page) return
        val forward = page != SettingsPage.HUB
        currentPage = page
        rootScroll.scrollTo(0, 0)
        rebuildUi()
        contentCol.alpha = 0f
        contentCol.translationX = dp(if (forward) 18 else -18).toFloat()
        SpringPhysics.animate(contentCol, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(
            contentCol,
            DynamicAnimation.TRANSLATION_X,
            0f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
    }

    private fun rebuildUi() {
        palette = OrbitTheme.resolve(this)
        rootScroll.setBackgroundColor(palette.surface)
        val prefs = graph.store.prefs.value
        val pageCount = graph.store.layout.value.effectivePages().size
        contentCol.removeAllViews()

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(14))
        }
        val backBtn = ImageView(this).apply {
            setImageDrawable(ContextCompat.getDrawable(this@SettingsActivity, R.drawable.ic_arrow_back))
            setColorFilter(palette.onSurface)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = OrbitUi.rippleCard(palette.surfaceContainerHigh, dp(20).toFloat(), palette)
            setOnClickListener {
                if (currentPage != SettingsPage.HUB) navigateTo(SettingsPage.HUB) else finish()
            }
        }
        val header = TextView(this).apply {
            text = currentPage.title
            textSize = 23f
            setTextColor(palette.onSurface)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        topBar.addView(backBtn, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
        topBar.addView(header, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        contentCol.addView(topBar)

        when (currentPage) {
            SettingsPage.HUB -> renderHub(prefs, pageCount)
            SettingsPage.APPEARANCE -> renderAppearancePage(prefs)
            SettingsPage.HOME_LAYOUT -> renderHomeLayoutPage(prefs, pageCount)
            SettingsPage.GESTURES -> renderGesturesPage(prefs)
            SettingsPage.SMARTSPACE -> renderSmartspacePage(prefs)
            SettingsPage.FOCUS_MINDFUL -> renderFocusPage(prefs)
            SettingsPage.PERMISSIONS -> renderPermissionsPage()
            SettingsPage.BACKUP -> renderBackupPage(prefs)
        }
    }

    private fun renderHub(prefs: OrbitPrefs, pageCount: Int) {
        if (!SettingsSystemHelper.isDefaultHome(this)) {
            ui.addActionRow(
                iconRes = R.drawable.ic_apps,
                title = "Set Orbit as Default Home",
                subtitle = "Required for Home button & seamless gestures",
                chipText = "Set Default",
                chipAccent = true,
                pos = OrbitUi.SegmentPos.SINGLE
            ) {
                requestDefaultHome()
            }
        }

        val grantedCount = SettingsSystemHelper.countGrantedPermissions(this)
        val themeSummary = when {
            prefs.themedIcons && prefs.autoMonochrome -> "Universal themed"
            prefs.themedIcons -> "Themed icons"
            else -> "Full color"
        }
        val categories = listOf(
            HubCategory(
                page = SettingsPage.APPEARANCE,
                iconRes = R.drawable.ic_wallpaper,
                title = "Icons & Appearance",
                subtitle = "${SettingsSystemHelper.iconShapeLabel(prefs.iconShape)} • $themeSummary • ${if (prefs.blurEnabled) "Frosted blur" else "Solid"}"
            ),
            HubCategory(
                page = SettingsPage.HOME_LAYOUT,
                iconRes = R.drawable.ic_apps,
                title = "Home & Layout",
                subtitle = "${prefs.gridColumns}×${prefs.gridRows} grid • $pageCount screens • ${if (prefs.showHomeLabels) "Labels on" else "Icon-only"}"
            ),
            HubCategory(
                page = SettingsPage.GESTURES,
                iconRes = R.drawable.ic_tune,
                title = "Gestures & Shortcuts",
                subtitle = "Swipe down: ${if (prefs.swipeDownAction == SwipeDownAction.NOTIFICATION_SHADE) "Notifications" else "Search"} • Double-tap lock"
            ),
            HubCategory(
                page = SettingsPage.SMARTSPACE,
                iconRes = R.drawable.ic_sparkle,
                title = "Smartspace & Feed",
                subtitle = "Calendar, Media, OTP, Screenshots & Feed page"
            ),
            HubCategory(
                page = SettingsPage.FOCUS_MINDFUL,
                iconRes = R.drawable.ic_shield,
                title = "Focus & Mindful Pause",
                subtitle = "Mode: ${FocusModeFilter.label(prefs.focusMode)} • ${prefs.mindfulPackages.size} Mindful apps"
            ),
            HubCategory(
                page = SettingsPage.PERMISSIONS,
                iconRes = R.drawable.ic_lock,
                title = "Permissions & Privacy",
                subtitle = "$grantedCount/7 active • Zero internet & location"
            ),
            HubCategory(
                page = SettingsPage.BACKUP,
                iconRes = R.drawable.ic_share,
                title = "Backup & Hidden Apps",
                subtitle = "Export/Restore .orbit.json • ${prefs.hiddenApps.size} hidden"
            )
        )

        categories.forEachIndexed { idx, cat ->
            ui.addHubRow(
                iconRes = cat.iconRes,
                title = cat.title,
                subtitle = cat.subtitle,
                pos = OrbitUi.SegmentPos.forIndex(idx, categories.size)
            ) {
                navigateTo(cat.page)
            }
        }
    }

    private fun renderAppearancePage(prefs: OrbitPrefs) {
        ui.addIconShapePicker(prefs.iconShape, OrbitUi.SegmentPos.TOP) { shape ->
            graph.store.updatePrefs { it.copy(iconShape = shape) }
            syncIconPipelineStyle()
        }

        var themedSwitchRef: MaterialSwitch? = null
        var autoMonoSwitchRef: MaterialSwitch? = null
        var syncingSwitches = false

        themedSwitchRef = ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = "Material You Themed Icons",
            subtitle = "Tint icons with your live wallpaper palette across Home, Dock & Drawer",
            checked = prefs.themedIcons,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            if (syncingSwitches) return@addSwitch
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            graph.store.updatePrefs { it.copy(themedIcons = on) }
            syncIconPipelineStyle()
            autoMonoSwitchRef?.alpha = if (on) 1f else 0.55f
        }

        autoMonoSwitchRef = ui.addSwitch(
            iconRes = R.drawable.ic_apps,
            title = "Universal Auto-Monochrome",
            subtitle = "Extract crisp monochrome glyphs for apps without native themed icons",
            checked = prefs.autoMonochrome,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            if (syncingSwitches) return@addSwitch
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            val enableThemed = on && !graph.store.prefs.value.themedIcons
            graph.store.updatePrefs {
                it.copy(
                    autoMonochrome = on,
                    themedIcons = if (enableThemed) true else it.themedIcons
                )
            }
            if (enableThemed) {
                syncingSwitches = true
                themedSwitchRef?.isChecked = true
                syncingSwitches = false
                autoMonoSwitchRef?.alpha = 1f
            }
            syncIconPipelineStyle()
        }
        autoMonoSwitchRef.alpha = if (prefs.themedIcons) 1f else 0.55f

        ui.addSwitch(
            iconRes = R.drawable.ic_tune,
            title = "Show Home App Labels",
            subtitle = "Turn off for a clean Android 17 minimalist icon-only Home grid",
            checked = prefs.showHomeLabels,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            graph.store.updatePrefs { it.copy(showHomeLabels = on) }
        }

        ui.addDockSearchActionPicker(prefs.dockSearchAction, OrbitUi.SegmentPos.MIDDLE) { action ->
            graph.store.updatePrefs { it.copy(dockSearchAction = action) }
        }

        ui.addSwitch(
            iconRes = R.drawable.ic_wallpaper,
            title = "Wallpaper Parallax & Depth",
            subtitle = "Continuous wallpaper glide across screens & zoom-out depth behind overlays",
            checked = prefs.wallpaperParallaxEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            graph.store.updatePrefs { it.copy(wallpaperParallaxEnabled = on) }
        }

        ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = "Frosted Glass & Blur Effects",
            subtitle = "Android 17 translucent surfaces & hardware blur behind Search, Drawer & Sheets",
            checked = prefs.blurEnabled,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) { on ->
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            graph.store.updatePrefs { it.copy(blurEnabled = on) }
        }
    }

    private fun renderHomeLayoutPage(prefs: OrbitPrefs, pageCount: Int) {
        ui.addGridSizeSelector(prefs.gridColumns, prefs.gridRows, OrbitUi.SegmentPos.TOP) { c, r ->
            graph.store.updatePrefs { it.copy(gridColumns = c, gridRows = r) }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_widgets,
            title = "Home Screens ($pageCount)",
            subtitle = "Long-press Home background to add or manage pages",
            chipText = if (pageCount > 1) "$pageCount pages" else "1 page",
            chipAccent = pageCount > 1,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            Toast.makeText(this, "Long-press empty Home screen › Add Screen or swipe icons to edge", Toast.LENGTH_SHORT).show()
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_search,
            title = "Bottom Search Pill",
            subtitle = "Show Pixel Search & Google bar inside the Dock",
            checked = prefs.showDockSearchPill,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(showDockSearchPill = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_apps,
            title = "Recent App in Dock",
            subtitle = "Auto-suggest most recently used app in bottom-right slot",
            checked = prefs.showRecentDockApp,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(showRecentDockApp = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_headphones,
            title = "Context-Aware Audio Dock",
            subtitle = "Surface your music app in Dock when Bluetooth audio connects",
            checked = prefs.smartAudioDockEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(smartAudioDockEnabled = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_tune,
            title = "Haptic Feedback",
            subtitle = "Crisp Pixel vibration feedback on gestures and actions",
            checked = prefs.hapticsEnabled,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) { on ->
            graph.store.updatePrefs { it.copy(hapticsEnabled = on) }
        }
    }

    private fun renderGesturesPage(prefs: OrbitPrefs) {
        ui.addSwitch(
            iconRes = R.drawable.ic_search,
            title = "Swipe Down for Notifications",
            subtitle = "Off = open Orbit Search • On = pull down Pixel shade",
            checked = prefs.swipeDownAction == SwipeDownAction.NOTIFICATION_SHADE,
            pos = OrbitUi.SegmentPos.TOP
        ) { notif ->
            graph.store.updatePrefs {
                it.copy(swipeDownAction = if (notif) SwipeDownAction.NOTIFICATION_SHADE else SwipeDownAction.COMMAND_PALETTE)
            }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_lock,
            title = "Double-Tap Home to Lock",
            subtitle = "Biometric-safe screen lock via Orbit Accessibility Service",
            checked = prefs.doubleTapLock,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(doubleTapLock = on) }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = "Per-Icon Swipe-Down & Cover Folders",
            subtitle = "Long-press any app › Assign Swipe-Down Shortcut, or open a folder › Cover",
            chipText = "Tip",
            chipAccent = false,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) {
            Toast.makeText(this, "Long-press an app icon on Home to set its swipe-down action", Toast.LENGTH_SHORT).show()
        }
    }

    private fun renderSmartspacePage(prefs: OrbitPrefs) {
        ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = "Dashboard Feed Page",
            subtitle = "Swipe left from Home for Media, Agenda, Notes & Battery",
            checked = prefs.showFeedPage,
            pos = OrbitUi.SegmentPos.TOP
        ) { on ->
            graph.store.updatePrefs { it.copy(showFeedPage = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_calendar,
            title = "Calendar Smartspace",
            subtitle = "Upcoming meetings with instant Meet / Teams / Zoom Join",
            checked = prefs.smartspaceShowCalendar,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowCalendar = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_headphones,
            title = "Media & Now Playing",
            subtitle = "Active playback controls + Pixel ambient song detection",
            checked = prefs.smartspaceShowMedia,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowMedia = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = "OTP & Notification Smartspace",
            subtitle = "1-tap verification code copy + unread badges",
            checked = prefs.smartspaceShowNotifications,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowNotifications = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_battery,
            title = "Bluetooth Accessory Battery",
            subtitle = "Earbuds & watch battery level when connected",
            checked = prefs.smartspaceShowBluetooth,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowBluetooth = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_wallpaper,
            title = "Screenshot Quick Actions",
            subtitle = "Show Copy and Copy & Delete notification actions",
            checked = prefs.screenshotActionsEnabled,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) { on ->
            graph.store.updatePrefs { it.copy(screenshotActionsEnabled = on) }
        }
    }

    private fun renderFocusPage(prefs: OrbitPrefs) {
        ui.addFocusModeCard(prefs.focusMode, OrbitUi.SegmentPos.TOP) { mode ->
            graph.store.updatePrefs { it.copy(focusMode = mode) }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_shield,
            title = "Mindful Pause Apps (${prefs.mindfulPackages.size})",
            subtitle = "Show a 2-second breathing check-in & timed unlock (5m / 15m) before opening",
            chipText = "Choose",
            chipAccent = true,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            val allApps = graph.catalog.snapshot.value.apps
            val preselected = allApps.filter { it.key.packageName in prefs.mindfulPackages }.mapTo(LinkedHashSet()) { it.key }
            AppPickerSheet.show(
                context = this,
                title = "Mindful Pause Apps",
                actionLabel = "Save",
                apps = allApps,
                iconPipeline = graph.iconPipeline,
                showTitleInput = false,
                preselectedKeys = preselected,
                allowEmptyConfirm = true
            ) { _, picked ->
                val pkgs = picked.mapTo(HashSet()) { it.packageName }
                graph.store.updatePrefs { it.copy(mindfulPackages = pkgs) }
                rebuildUi()
            }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_headphones,
            title = "Context-Aware Audio Dock",
            subtitle = "Auto-surface music app in Dock when Bluetooth audio connects",
            checked = prefs.smartAudioDockEnabled,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) { on ->
            graph.store.updatePrefs { it.copy(smartAudioDockEnabled = on) }
        }
    }

    private fun renderPermissionsPage() {
        val isHome = SettingsSystemHelper.isDefaultHome(this)
        ui.addActionRow(
            iconRes = R.drawable.ic_apps,
            title = "Default Home Launcher",
            subtitle = if (isHome) "Orbit is your active Home app" else "Required for Home button & app shortcuts",
            chipText = if (isHome) "Active" else "Set Default",
            chipAccent = !isHome,
            pos = OrbitUi.SegmentPos.TOP
        ) {
            requestDefaultHome()
        }

        val notifOn = OrbitNotificationListener.isEnabled(this)
        ui.addActionRow(
            iconRes = R.drawable.ic_sparkle,
            title = "Notification Access",
            subtitle = "Powers 1-tap OTP copy, media controls & unread dots",
            chipText = if (notifOn) "Granted" else "Enable",
            chipAccent = !notifOn,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        val calGranted = SettingsSystemHelper.hasPermission(this, Manifest.permission.READ_CALENDAR)
        ui.addActionRow(
            iconRes = R.drawable.ic_calendar,
            title = "Calendar Access",
            subtitle = "Reads local calendar instances for upcoming meetings",
            chipText = if (calGranted) "Granted" else "Allow",
            chipAccent = !calGranted,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            permissionLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR))
        }

        val contactsGranted = SettingsSystemHelper.hasPermission(this, Manifest.permission.READ_CONTACTS)
        ui.addActionRow(
            iconRes = R.drawable.ic_phone,
            title = "Contacts Access",
            subtitle = "Enables instant people search in Command Palette",
            chipText = if (contactsGranted) "Granted" else "Allow",
            chipAccent = !contactsGranted,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            permissionLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS))
        }

        val btGranted = SettingsSystemHelper.hasPermission(this, Manifest.permission.BLUETOOTH_CONNECT) &&
            SettingsSystemHelper.hasPermission(this, Manifest.permission.BLUETOOTH_SCAN)
        ui.addActionRow(
            iconRes = R.drawable.ic_bluetooth,
            title = "Bluetooth Devices",
            subtitle = "Enables 1-tap audio output switching & watch battery",
            chipText = if (btGranted) "Granted" else "Allow",
            chipAccent = !btGranted,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN
                )
            )
        }

        val accOn = OrbitAccessibilityService.isEnabled(this)
        ui.addActionRow(
            iconRes = R.drawable.ic_lock,
            title = "Accessibility Screen Lock",
            subtitle = "Strictly locks screen on double-tap (reads zero content)",
            chipText = if (accOn) "Active" else "Enable",
            chipAccent = !accOn,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        val screenshotGranted = ScreenshotHelper.hasScreenshotPermissions(this)
        ui.addActionRow(
            iconRes = R.drawable.ic_wallpaper,
            title = "Screenshot Actions",
            subtitle = if (screenshotGranted) {
                "Enabled — shows Copy & Copy & Delete when capturing"
            } else {
                "Tap Allow (choose 'Allow all' for photos) to detect screenshots"
            },
            chipText = if (screenshotGranted) "Granted" else "Allow",
            chipAccent = !screenshotGranted,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.POST_NOTIFICATIONS
                )
            )
        }

        val silentDeleteOn = ScreenshotHelper.hasSilentDeleteAccess(this)
        ui.addActionRow(
            iconRes = R.drawable.ic_delete,
            title = "Silent Screenshot Delete",
            subtitle = if (silentDeleteOn) {
                "Copy & Delete removes screenshots immediately in 1 tap"
            } else {
                "Allow media management to delete screenshots without prompting"
            },
            chipText = if (silentDeleteOn) "Granted" else "Enable",
            chipAccent = !silentDeleteOn,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) {
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_REQUEST_MANAGE_MEDIA,
                        Uri.parse("package:$packageName")
                    )
                )
            }.onFailure {
                Toast.makeText(this, "Open Apps › Special app access › Media management", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun renderBackupPage(prefs: OrbitPrefs) {
        ui.addActionRow(
            iconRes = R.drawable.ic_share,
            title = "Export Orbit Backup",
            subtitle = "Save pages, slots, folders, shortcuts, aliases & notes to .orbit.json",
            chipText = "Export",
            chipAccent = true,
            pos = OrbitUi.SegmentPos.TOP
        ) {
            exportBackupLauncher.launch("orbit-backup.orbit.json")
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = "Restore Orbit Backup",
            subtitle = "Load saved layout, preferences & notes from a backup file",
            chipText = "Import",
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            importBackupLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_visibility_off,
            title = "Hidden Apps (${prefs.hiddenApps.size})",
            subtitle = "Tap to unhide all hidden drawer apps",
            chipText = if (prefs.hiddenApps.isEmpty()) "None" else "Restore",
            chipAccent = prefs.hiddenApps.isNotEmpty(),
            pos = OrbitUi.SegmentPos.BOTTOM
        ) {
            if (prefs.hiddenApps.isNotEmpty()) {
                graph.store.updatePrefs { it.copy(hiddenApps = emptySet()) }
                Toast.makeText(this, "Hidden apps restored", Toast.LENGTH_SHORT).show()
                rebuildUi()
            } else {
                Toast.makeText(this, "No apps are currently hidden", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun syncIconPipelineStyle() {
        graph.iconPipeline.updateStyle(IconRenderStyle.from(graph.store.prefs.value, palette))
    }

    private fun requestDefaultHome() {
        val roleIntent = SettingsSystemHelper.createDefaultHomeRoleIntent(this)
        if (roleIntent != null) {
            roleLauncher.launch(roleIntent)
        } else {
            runCatching { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    private data class HubCategory(
        val page: SettingsPage,
        val iconRes: Int,
        val title: String,
        val subtitle: String
    )
}
