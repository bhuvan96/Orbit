package com.orbit.launcher

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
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
import com.orbit.launcher.apps.ExpressiveIconShapes
import com.orbit.launcher.apps.IconRenderStyle
import com.orbit.launcher.core.DockSearchAction
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.IconShape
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
import java.io.ByteArrayOutputStream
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
                val raw = readBoundedUtf8(uri, OrbitBackupManager.MAX_BACKUP_BYTES) ?: return@withContext null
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

    private fun readBoundedUtf8(uri: Uri, maxBytes: Int): String? {
        return runCatching {
            contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > maxBytes) return@runCatching null
                    out.write(buf, 0, read)
                }
                out.toString(Charsets.UTF_8.name())
            }
        }.getOrNull()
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

        // Top Bar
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
        if (!isDefaultHome()) {
            addActionRow(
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

        val grantedCount = countGrantedPermissions()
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
                subtitle = "${iconShapeLabel(prefs.iconShape)} • $themeSummary • ${if (prefs.blurEnabled) "Frosted blur" else "Solid"}"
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
            addHubRow(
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
        addIconShapePicker(prefs.iconShape, OrbitUi.SegmentPos.TOP)

        var themedSwitchRef: MaterialSwitch? = null
        var autoMonoSwitchRef: MaterialSwitch? = null
        var syncingSwitches = false

        themedSwitchRef = addSwitch(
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

        autoMonoSwitchRef = addSwitch(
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

        addSwitch(
            iconRes = R.drawable.ic_tune,
            title = "Show Home App Labels",
            subtitle = "Turn off for a clean Android 17 minimalist icon-only Home grid",
            checked = prefs.showHomeLabels,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            graph.store.updatePrefs { it.copy(showHomeLabels = on) }
        }

        addDockSearchActionPicker(prefs.dockSearchAction, OrbitUi.SegmentPos.MIDDLE)

        addSwitch(
            iconRes = R.drawable.ic_wallpaper,
            title = "Wallpaper Parallax & Depth",
            subtitle = "Continuous wallpaper glide across screens & zoom-out depth behind overlays",
            checked = prefs.wallpaperParallaxEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            graph.store.updatePrefs { it.copy(wallpaperParallaxEnabled = on) }
        }

        addSwitch(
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
        addGridSizeSelector(prefs.gridColumns, prefs.gridRows, OrbitUi.SegmentPos.TOP)
        addActionRow(
            iconRes = R.drawable.ic_widgets,
            title = "Home Screens ($pageCount)",
            subtitle = "Long-press Home background to add or manage pages",
            chipText = if (pageCount > 1) "$pageCount pages" else "1 page",
            chipAccent = pageCount > 1,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            Toast.makeText(this, "Long-press empty Home screen › Add Screen or swipe icons to edge", Toast.LENGTH_SHORT).show()
        }
        addSwitch(
            iconRes = R.drawable.ic_search,
            title = "Bottom Search Pill",
            subtitle = "Show Pixel Search & Google bar inside the Dock",
            checked = prefs.showDockSearchPill,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(showDockSearchPill = on) }
        }
        addSwitch(
            iconRes = R.drawable.ic_apps,
            title = "Recent App in Dock",
            subtitle = "Auto-suggest most recently used app in bottom-right slot",
            checked = prefs.showRecentDockApp,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(showRecentDockApp = on) }
        }
        addSwitch(
            iconRes = R.drawable.ic_headphones,
            title = "Context-Aware Audio Dock",
            subtitle = "Surface your music app in Dock when Bluetooth audio connects",
            checked = prefs.smartAudioDockEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(smartAudioDockEnabled = on) }
        }
        addSwitch(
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
        addSwitch(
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
        addSwitch(
            iconRes = R.drawable.ic_lock,
            title = "Double-Tap Home to Lock",
            subtitle = "Biometric-safe screen lock via Orbit Accessibility Service",
            checked = prefs.doubleTapLock,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(doubleTapLock = on) }
        }
        addActionRow(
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
        addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = "Dashboard Feed Page",
            subtitle = "Swipe left from Home for Media, Agenda, Notes & Battery",
            checked = prefs.showFeedPage,
            pos = OrbitUi.SegmentPos.TOP
        ) { on ->
            graph.store.updatePrefs { it.copy(showFeedPage = on) }
        }
        addSwitch(
            iconRes = R.drawable.ic_calendar,
            title = "Calendar Smartspace",
            subtitle = "Upcoming meetings with instant Meet / Teams / Zoom Join",
            checked = prefs.smartspaceShowCalendar,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowCalendar = on) }
        }
        addSwitch(
            iconRes = R.drawable.ic_headphones,
            title = "Media & Now Playing",
            subtitle = "Active playback controls + Pixel ambient song detection",
            checked = prefs.smartspaceShowMedia,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowMedia = on) }
        }
        addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = "OTP & Notification Smartspace",
            subtitle = "1-tap verification code copy + unread badges",
            checked = prefs.smartspaceShowNotifications,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowNotifications = on) }
        }
        addSwitch(
            iconRes = R.drawable.ic_battery,
            title = "Bluetooth Accessory Battery",
            subtitle = "Earbuds & watch battery level when connected",
            checked = prefs.smartspaceShowBluetooth,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowBluetooth = on) }
        }
        addSwitch(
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
        addFocusModeCard(prefs.focusMode, OrbitUi.SegmentPos.TOP)
        addActionRow(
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
        addSwitch(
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
        val isHome = isDefaultHome()
        addActionRow(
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
        addActionRow(
            iconRes = R.drawable.ic_sparkle,
            title = "Notification Access",
            subtitle = "Powers 1-tap OTP copy, media controls & unread dots",
            chipText = if (notifOn) "Granted" else "Enable",
            chipAccent = !notifOn,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        val calGranted = hasPerm(Manifest.permission.READ_CALENDAR)
        addActionRow(
            iconRes = R.drawable.ic_calendar,
            title = "Calendar Access",
            subtitle = "Reads local calendar instances for upcoming meetings",
            chipText = if (calGranted) "Granted" else "Allow",
            chipAccent = !calGranted,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            permissionLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR))
        }

        val contactsGranted = hasPerm(Manifest.permission.READ_CONTACTS)
        addActionRow(
            iconRes = R.drawable.ic_phone,
            title = "Contacts Access",
            subtitle = "Enables instant people search in Command Palette",
            chipText = if (contactsGranted) "Granted" else "Allow",
            chipAccent = !contactsGranted,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            permissionLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS))
        }

        val btGranted = hasPerm(Manifest.permission.BLUETOOTH_CONNECT) &&
            hasPerm(Manifest.permission.BLUETOOTH_SCAN)
        addActionRow(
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
        addActionRow(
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
        addActionRow(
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
        addActionRow(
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
        addActionRow(
            iconRes = R.drawable.ic_share,
            title = "Export Orbit Backup",
            subtitle = "Save pages, slots, folders, shortcuts, aliases & notes to .orbit.json",
            chipText = "Export",
            chipAccent = true,
            pos = OrbitUi.SegmentPos.TOP
        ) {
            exportBackupLauncher.launch("orbit-backup.orbit.json")
        }
        addActionRow(
            iconRes = R.drawable.ic_tune,
            title = "Restore Orbit Backup",
            subtitle = "Load saved layout, preferences & notes from a backup file",
            chipText = "Import",
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            importBackupLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
        }
        addActionRow(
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

    private fun countGrantedPermissions(): Int {
        var count = 0
        if (isDefaultHome()) count++
        if (OrbitNotificationListener.isEnabled(this)) count++
        if (hasPerm(Manifest.permission.READ_CALENDAR)) count++
        if (hasPerm(Manifest.permission.READ_CONTACTS)) count++
        if (hasPerm(Manifest.permission.BLUETOOTH_CONNECT) && hasPerm(Manifest.permission.BLUETOOTH_SCAN)) count++
        if (OrbitAccessibilityService.isEnabled(this)) count++
        if (ScreenshotHelper.hasScreenshotPermissions(this)) count++
        return count
    }

    private fun addFocusModeCard(active: FocusMode, pos: OrbitUi.SegmentPos) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            background = OrbitUi.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = dp(22).toFloat(),
                smallPx = dp(6).toFloat(),
                palette = palette
            )
            layoutParams = rowLp(pos)
        }
        val labelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        labelRow.addView(iconBadge(R.drawable.ic_sparkle), LinearLayout.LayoutParams(dp(38), dp(38)).apply {
            marginEnd = dp(12)
        })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            text = "Active Focus Mode"
            textSize = 15f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        val descView = TextView(this).apply {
            text = FocusModeFilter.description(active)
            textSize = 12.5f
            setTextColor(palette.onSurfaceVariant)
        }
        col.addView(descView)
        labelRow.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(labelRow)

        val segRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        val modes = FocusMode.values()
        var currentActive = active
        val chips = ArrayList<Pair<FocusMode, TextView>>(modes.size)

        fun syncFocusChips(selectedMode: FocusMode) {
            currentActive = selectedMode
            descView.text = FocusModeFilter.description(selectedMode)
            for ((m, chipView) in chips) {
                val selected = m == selectedMode
                chipView.background = OrbitUi.rippleCard(
                    fillColor = if (selected) palette.primaryContainer else palette.surfaceContainerHighest,
                    radiusPx = dp(14).toFloat(),
                    palette = palette
                )
                chipView.setTextColor(if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant)
            }
        }

        modes.forEachIndexed { idx, mode ->
            val chip = TextView(this).apply {
                text = FocusModeFilter.label(mode)
                textSize = 12.5f
                gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(dp(8), dp(8), dp(8), dp(8))
                setOnClickListener {
                    if (currentActive == mode) return@setOnClickListener
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    graph.store.updatePrefs { it.copy(focusMode = mode) }
                    syncFocusChips(mode)
                }
            }
            chips += mode to chip
            segRow.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx < modes.lastIndex) marginEnd = dp(6)
            })
        }
        syncFocusChips(active)
        card.addView(segRow)
        contentCol.addView(card)
    }

    private fun addHubRow(
        iconRes: Int,
        title: String,
        subtitle: String,
        pos: OrbitUi.SegmentPos,
        onClick: () -> Unit
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = OrbitUi.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = dp(22).toFloat(),
                smallPx = dp(6).toFloat(),
                palette = palette
            )
            layoutParams = rowLp(pos)
            setOnClickListener { onClick() }
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            text = title
            textSize = 15.5f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        col.addView(TextView(this).apply {
            text = subtitle
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(palette.onSurfaceVariant)
        })
        val chevron = ImageView(this).apply {
            setImageDrawable(ContextCompat.getDrawable(this@SettingsActivity, R.drawable.ic_chevron_right))
            setColorFilter(palette.onSurfaceVariant)
        }
        row.addView(iconBadge(iconRes), LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(8)
        })
        row.addView(chevron, LinearLayout.LayoutParams(dp(20), dp(20)))
        contentCol.addView(row)
    }

    private fun addGridSizeSelector(cols: Int, rows: Int, pos: OrbitUi.SegmentPos) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = OrbitUi.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = dp(22).toFloat(),
                smallPx = dp(6).toFloat(),
                palette = palette
            )
            layoutParams = rowLp(pos)
        }
        val labelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        labelRow.addView(iconBadge(R.drawable.ic_apps), LinearLayout.LayoutParams(dp(38), dp(38)).apply {
            marginEnd = dp(12)
        })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            text = "Home Grid Size"
            textSize = 15f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        val summaryView = TextView(this).apply {
            text = "Current: ${cols}×${rows} (${cols * rows} slots per screen)"
            textSize = 12.5f
            setTextColor(palette.onSurfaceVariant)
        }
        col.addView(summaryView)
        labelRow.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(labelRow)

        val options = listOf(4 to 4, 4 to 5, 5 to 4, 5 to 5)
        val segRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        var activePair = cols to rows
        val chips = ArrayList<Pair<Pair<Int, Int>, TextView>>(options.size)

        fun syncGridChips(selectedPair: Pair<Int, Int>) {
            activePair = selectedPair
            val (c, r) = selectedPair
            summaryView.text = "Current: ${c}×${r} (${c * r} slots per screen)"
            for ((opt, chipView) in chips) {
                val selected = opt == selectedPair
                chipView.background = OrbitUi.rippleCard(
                    fillColor = if (selected) palette.primaryContainer else palette.surfaceContainerHighest,
                    radiusPx = dp(14).toFloat(),
                    palette = palette
                )
                chipView.setTextColor(if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant)
            }
        }

        options.forEachIndexed { idx, opt ->
            val (c, r) = opt
            val chip = TextView(this).apply {
                text = "${c}×${r}"
                textSize = 13f
                gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                setOnClickListener {
                    if (activePair == opt) return@setOnClickListener
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    graph.store.updatePrefs { it.copy(gridColumns = c, gridRows = r) }
                    syncGridChips(opt)
                }
            }
            chips += opt to chip
            segRow.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx < options.lastIndex) marginEnd = dp(6)
            })
        }
        syncGridChips(activePair)
        card.addView(segRow)
        contentCol.addView(card)
    }

    private fun addIconShapePicker(active: IconShape, pos: OrbitUi.SegmentPos) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            background = OrbitUi.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = dp(22).toFloat(),
                smallPx = dp(6).toFloat(),
                palette = palette
            )
            layoutParams = rowLp(pos)
        }
        val labelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        labelRow.addView(iconBadge(R.drawable.ic_apps), LinearLayout.LayoutParams(dp(38), dp(38)).apply {
            marginEnd = dp(12)
        })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            text = "Material 3 Expressive Icon Shape"
            textSize = 15f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        val summaryView = TextView(this).apply {
            text = "Selected: ${iconShapeLabel(active)}"
            textSize = 12.5f
            setTextColor(palette.onSurfaceVariant)
        }
        col.addView(summaryView)
        labelRow.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(labelRow)

        val shapes = IconShape.values()
        var currentActive = active
        val tileRefs = ArrayList<Triple<IconShape, LinearLayout, Pair<ImageView, TextView>>>(shapes.size)

        fun syncShapeTiles(selectedShape: IconShape) {
            currentActive = selectedShape
            summaryView.text = "Selected: ${iconShapeLabel(selectedShape)}"
            for ((shape, container, views) in tileRefs) {
                val (previewView, titleView) = views
                val selected = shape == selectedShape
                container.background = OrbitUi.rippleCard(
                    fillColor = if (selected) palette.primaryContainer else palette.surfaceContainerHighest,
                    radiusPx = dp(16).toFloat(),
                    palette = palette,
                    strokeColor = if (selected) palette.primary else 0,
                    strokePx = if (selected) dp(1) else 0
                )
                previewView.setImageDrawable(
                    ExpressiveIconShapes.previewDrawable(
                        shape = shape,
                        fillColor = if (selected) palette.primary else ((0x38 shl 24) or (palette.primary and 0x00FFFFFF)),
                        strokeColor = if (selected) palette.onPrimaryContainer else palette.outlineVariant,
                        strokeWidthPx = dp(1).toFloat()
                    )
                )
                titleView.setTextColor(if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant)
            }
        }

        // 2 rows of 3 expressive shapes
        for (rowStart in shapes.indices step 3) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, 0)
            }
            for (c in 0 until 3) {
                val idx = rowStart + c
                if (idx >= shapes.size) break
                val shape = shapes[idx]
                val preview = ImageView(this)
                val label = TextView(this).apply {
                    text = iconShapeLabel(shape)
                    textSize = 11.5f
                    maxLines = 1
                    gravity = Gravity.CENTER
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                }
                val tile = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(10), dp(8), dp(8))
                    addView(preview, LinearLayout.LayoutParams(dp(30), dp(30)).apply { bottomMargin = dp(6) })
                    addView(label)
                    setOnClickListener {
                        if (currentActive == shape) return@setOnClickListener
                        OrbitUi.haptic(this, HapticPreset.TAP)
                        scaleX = 0.93f
                        scaleY = 0.93f
                        SpringPhysics.releaseBounce(this)
                        graph.store.updatePrefs { it.copy(iconShape = shape) }
                        syncIconPipelineStyle()
                        syncShapeTiles(shape)
                    }
                }
                tileRefs += Triple(shape, tile, preview to label)
                row.addView(tile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (c < 2) marginEnd = dp(8)
                })
            }
            card.addView(row)
        }
        syncShapeTiles(active)
        contentCol.addView(card)
    }

    private fun addDockSearchActionPicker(active: DockSearchAction, pos: OrbitUi.SegmentPos) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            background = OrbitUi.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = dp(22).toFloat(),
                smallPx = dp(6).toFloat(),
                palette = palette
            )
            layoutParams = rowLp(pos)
        }
        val labelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        labelRow.addView(iconBadge(R.drawable.ic_search), LinearLayout.LayoutParams(dp(38), dp(38)).apply {
            marginEnd = dp(12)
        })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            text = "Dock Search Shortcut Chip"
            textSize = 15f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        val summaryView = TextView(this).apply {
            text = "Quick action inside Dock search bar: ${dockActionLabel(active)}"
            textSize = 12.5f
            setTextColor(palette.onSurfaceVariant)
        }
        col.addView(summaryView)
        labelRow.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(labelRow)

        val actions = DockSearchAction.values()
        var currentActive = active
        val chipRefs = ArrayList<Triple<DockSearchAction, LinearLayout, Pair<ImageView, TextView>>>(actions.size)

        fun syncActionChips(selectedAction: DockSearchAction) {
            currentActive = selectedAction
            summaryView.text = "Quick action inside Dock search bar: ${dockActionLabel(selectedAction)}"
            for ((act, container, views) in chipRefs) {
                val (iv, tv) = views
                val selected = act == selectedAction
                container.background = OrbitUi.rippleCard(
                    fillColor = if (selected) palette.primaryContainer else palette.surfaceContainerHighest,
                    radiusPx = dp(14).toFloat(),
                    palette = palette
                )
                val fg = if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant
                iv.setColorFilter(fg)
                tv.setTextColor(fg)
            }
        }

        for (rowStart in actions.indices step 3) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, 0)
            }
            for (c in 0 until 3) {
                val idx = rowStart + c
                if (idx >= actions.size) break
                val action = actions[idx]
                val iv = ImageView(this).apply {
                    setImageDrawable(ContextCompat.getDrawable(this@SettingsActivity, dockActionIconRes(action)))
                }
                val tv = TextView(this).apply {
                    text = dockActionLabel(action)
                    textSize = 11.5f
                    maxLines = 1
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                }
                val chip = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(9), dp(8), dp(9))
                    addView(iv, LinearLayout.LayoutParams(dp(15), dp(15)).apply { marginEnd = dp(5) })
                    addView(tv)
                    setOnClickListener {
                        if (currentActive == action) return@setOnClickListener
                        OrbitUi.haptic(this, HapticPreset.TAP)
                        graph.store.updatePrefs { it.copy(dockSearchAction = action) }
                        syncActionChips(action)
                    }
                }
                chipRefs += Triple(action, chip, iv to tv)
                row.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (c < 2) marginEnd = dp(6)
                })
            }
            card.addView(row)
        }
        syncActionChips(active)
        contentCol.addView(card)
    }

    private fun syncIconPipelineStyle() {
        graph.iconPipeline.updateStyle(IconRenderStyle.from(graph.store.prefs.value, palette))
    }

    private fun iconShapeLabel(shape: IconShape): String = when (shape) {
        IconShape.SQUIRCLE -> "Squircle"
        IconShape.CIRCLE -> "Circle"
        IconShape.COOKIE_4 -> "4-Cookie"
        IconShape.COOKIE_7 -> "7-Cookie"
        IconShape.ARCH -> "Arch"
        IconShape.CLOVER -> "Clover"
    }

    private fun dockActionLabel(action: DockSearchAction): String = when (action) {
        DockSearchAction.LENS -> "Lens"
        DockSearchAction.VOICE -> "Voice"
        DockSearchAction.SONG_SEARCH -> "Song"
        DockSearchAction.TRANSLATE -> "Translate"
        DockSearchAction.FLASHLIGHT -> "Light"
        DockSearchAction.QUICK_NOTE -> "Note"
    }

    private fun dockActionIconRes(action: DockSearchAction): Int = when (action) {
        DockSearchAction.LENS -> R.drawable.ic_lens
        DockSearchAction.VOICE -> R.drawable.ic_mic
        DockSearchAction.SONG_SEARCH -> R.drawable.ic_music_note
        DockSearchAction.TRANSLATE -> R.drawable.ic_translate
        DockSearchAction.FLASHLIGHT -> R.drawable.ic_flashlight
        DockSearchAction.QUICK_NOTE -> R.drawable.ic_note
    }

    private fun addSwitch(
        iconRes: Int,
        title: String,
        subtitle: String,
        checked: Boolean,
        pos: OrbitUi.SegmentPos,
        onChange: (Boolean) -> Unit
    ): MaterialSwitch {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = OrbitUi.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = dp(22).toFloat(),
                smallPx = dp(6).toFloat(),
                palette = palette
            )
            layoutParams = rowLp(pos)
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            text = title
            textSize = 15f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        col.addView(TextView(this).apply {
            text = subtitle
            textSize = 12.5f
            setTextColor(palette.onSurfaceVariant)
        })

        val sw = MaterialSwitch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
        }
        row.setOnClickListener { sw.toggle() }
        row.addView(iconBadge(iconRes), LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(12) })
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(10)
        })
        row.addView(sw)
        contentCol.addView(row)
        return sw
    }

    private fun addActionRow(
        iconRes: Int,
        title: String,
        subtitle: String,
        chipText: String,
        chipAccent: Boolean = true,
        pos: OrbitUi.SegmentPos,
        onClick: () -> Unit
    ) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = OrbitUi.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = dp(22).toFloat(),
                smallPx = dp(6).toFloat(),
                palette = palette
            )
            layoutParams = rowLp(pos)
            setOnClickListener { onClick() }
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(this).apply {
            text = title
            textSize = 15f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        col.addView(TextView(this).apply {
            text = subtitle
            textSize = 12.5f
            setTextColor(palette.onSurfaceVariant)
        })

        val chip = TextView(this).apply {
            text = chipText
            textSize = 12.5f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(if (chipAccent) palette.primaryContainer else palette.surfaceContainerHighest)
            }
            setTextColor(if (chipAccent) palette.onPrimaryContainer else palette.onSurfaceVariant)
        }
        row.addView(iconBadge(iconRes), LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(12) })
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(10)
        })
        row.addView(chip)
        contentCol.addView(row)
    }

    private fun iconBadge(iconRes: Int): FrameLayout {
        val badge = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(palette.surfaceContainerHighest)
            }
        }
        val icon = ImageView(this).apply {
            setImageDrawable(ContextCompat.getDrawable(this@SettingsActivity, iconRes))
            setColorFilter(palette.primary)
        }
        badge.addView(icon, FrameLayout.LayoutParams(dp(19), dp(19), Gravity.CENTER))
        return badge
    }

    private fun isDefaultHome(): Boolean {
        val rm = getSystemService(RoleManager::class.java)
        return rm?.isRoleHeld(RoleManager.ROLE_HOME) == true
    }

    private fun requestDefaultHome() {
        val rm = getSystemService(RoleManager::class.java)
        if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME) && !rm.isRoleHeld(RoleManager.ROLE_HOME)) {
            roleLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_HOME))
        } else {
            runCatching { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
        }
    }

    private fun hasPerm(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun rowLp(pos: OrbitUi.SegmentPos) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply {
        bottomMargin = if (pos == OrbitUi.SegmentPos.BOTTOM || pos == OrbitUi.SegmentPos.SINGLE) dp(8) else dp(2)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    private data class HubCategory(
        val page: SettingsPage,
        val iconRes: Int,
        val title: String,
        val subtitle: String
    )
}
