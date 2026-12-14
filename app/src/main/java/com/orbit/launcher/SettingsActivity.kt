package com.orbit.launcher

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.materialswitch.MaterialSwitch
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.SwipeDownAction
import com.orbit.launcher.screenshot.ScreenshotHelper
import com.orbit.launcher.smartspace.OrbitNotificationListener
import kotlin.math.roundToInt

/**
 * Material 3 Expressive Settings screen with segmented group cards, tonal icon badges,
 * live Grid Size selector, and privacy-first permission indicators.
 */
class SettingsActivity : AppCompatActivity() {

    private lateinit var graph: AppGraph
    private lateinit var rootScroll: ScrollView
    private lateinit var contentCol: LinearLayout
    private lateinit var palette: OrbitPalette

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
        runCatching {
            val payload = graph.store.exportBackupJson()
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(payload.toByteArray(Charsets.UTF_8))
            } ?: error("Cannot write output stream")
        }.onSuccess {
            Toast.makeText(this, "Orbit backup exported", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "Export failed", Toast.LENGTH_SHORT).show()
        }
    }

    private val importBackupLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val raw = runCatching {
            contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()
        val parsed = raw?.let { OrbitBackupManager.decodeBackup(it) }
        if (parsed == null) {
            Toast.makeText(this, "Invalid Orbit backup file", Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        graph.store.restoreFromBackup(parsed)
        Toast.makeText(this, "Orbit backup restored", Toast.LENGTH_SHORT).show()
        rebuildUi()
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
            setPadding(0, dp(4), 0, dp(10))
        }
        val backBtn = ImageView(this).apply {
            setImageDrawable(ContextCompat.getDrawable(this@SettingsActivity, R.drawable.ic_arrow_back))
            setColorFilter(palette.onSurface)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = OrbitUi.rippleCard(palette.surfaceContainerHigh, dp(20).toFloat(), palette)
            setOnClickListener { finish() }
        }
        val header = TextView(this).apply {
            text = "Orbit Settings"
            textSize = 24f
            setTextColor(palette.onSurface)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        topBar.addView(backBtn, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
        topBar.addView(header, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        contentCol.addView(topBar)

        // Privacy Hero Pill
        val shieldPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(palette.primaryContainer)
            }
        }
        val shieldIcon = ImageView(this).apply {
            setImageDrawable(ContextCompat.getDrawable(this@SettingsActivity, R.drawable.ic_shield))
            setColorFilter(palette.onPrimaryContainer)
        }
        val subheader = TextView(this).apply {
            text = "Offline by Design • Zero Internet Permission"
            textSize = 13f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(palette.onPrimaryContainer)
        }
        shieldPill.addView(shieldIcon, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(8) })
        shieldPill.addView(subheader)
        contentCol.addView(
            shieldPill,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        )

        // 1. Look & Layout
        addSectionHeader("Look & Layout")
        val lookItems = ArrayList<() -> Unit>()
        lookItems += {
            addGridSizeSelector(prefs.gridColumns, prefs.gridRows, OrbitUi.SegmentPos.TOP)
        }
        lookItems += {
            addActionRow(
                iconRes = R.drawable.ic_add,
                title = "Home Screens ($pageCount)",
                subtitle = "Add extra screens for apps and widgets (max 8)",
                chipText = if (pageCount >= com.orbit.launcher.core.OrbitLayout.MAX_HOME_PAGES) "Max" else "Add Screen",
                pos = OrbitUi.SegmentPos.MIDDLE
            ) {
                if (pageCount < com.orbit.launcher.core.OrbitLayout.MAX_HOME_PAGES) {
                    graph.store.updateLayout { it.addHomePage("page_${java.util.UUID.randomUUID()}") }
                    Toast.makeText(this, "Added Screen ${pageCount + 1}", Toast.LENGTH_SHORT).show()
                    rebuildUi()
                } else {
                    Toast.makeText(this, "Maximum 8 screens reached", Toast.LENGTH_SHORT).show()
                }
            }
        }
        lookItems += {
            addSwitch(
                iconRes = R.drawable.ic_sparkle,
                title = "Hardware Blur Overlays",
                subtitle = "RenderEffect blur only while overlays are open",
                checked = prefs.blurEnabled,
                pos = OrbitUi.SegmentPos.MIDDLE
            ) { on -> graph.store.updatePrefs { it.copy(blurEnabled = on) } }
        }
        lookItems += {
            addSwitch(
                iconRes = R.drawable.ic_widgets,
                title = "Left Dashboard Feed",
                subtitle = "Media, Play Media To, agenda, notes & battery",
                checked = prefs.showFeedPage,
                pos = OrbitUi.SegmentPos.MIDDLE
            ) { on -> graph.store.updatePrefs { it.copy(showFeedPage = on) } }
        }
        lookItems += {
            addSwitch(
                iconRes = R.drawable.ic_search,
                title = "Bottom Search Bar",
                subtitle = "Thumb-zone Google & Orbit Command Pill",
                checked = prefs.showDockSearchPill,
                pos = OrbitUi.SegmentPos.MIDDLE
            ) { on -> graph.store.updatePrefs { it.copy(showDockSearchPill = on) } }
        }
        lookItems += {
            addSwitch(
                iconRes = R.drawable.ic_apps,
                title = "Recent App in Dock",
                subtitle = "Show most recently used app in bottom-right tile",
                checked = prefs.showRecentDockApp,
                pos = OrbitUi.SegmentPos.BOTTOM
            ) { on -> graph.store.updatePrefs { it.copy(showRecentDockApp = on) } }
        }
        lookItems.forEach { it() }

        // 2. Smartspace & Gestures
        addSectionHeader("Smartspace & Gestures")
        addActionRow(
            iconRes = R.drawable.ic_tune,
            title = "Swipe Down on Home",
            subtitle = if (prefs.swipeDownAction == SwipeDownAction.COMMAND_PALETTE) {
                "Open Command Palette (tap to switch to Shade)"
            } else {
                "Expand Notification Shade (tap to switch to Search)"
            },
            chipText = "Switch",
            pos = OrbitUi.SegmentPos.TOP
        ) {
            val next = if (prefs.swipeDownAction == SwipeDownAction.COMMAND_PALETTE) {
                SwipeDownAction.NOTIFICATION_SHADE
            } else {
                SwipeDownAction.COMMAND_PALETTE
            }
            graph.store.updatePrefs { it.copy(swipeDownAction = next) }
            rebuildUi()
        }
        addSwitch(
            iconRes = R.drawable.ic_lock,
            title = "Double-Tap to Lock Screen",
            subtitle = "Biometric-safe lock via Orbit Accessibility Service",
            checked = prefs.doubleTapLock,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on -> graph.store.updatePrefs { it.copy(doubleTapLock = on) } }
        addSwitch(
            iconRes = R.drawable.ic_calendar,
            title = "Calendar & Meeting Smartspace",
            subtitle = "Next meeting + 1-tap Join Meet/Zoom chip",
            checked = prefs.smartspaceShowCalendar,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on -> graph.store.updatePrefs { it.copy(smartspaceShowCalendar = on) } }
        addSwitch(
            iconRes = R.drawable.ic_play,
            title = "Media & Now Playing",
            subtitle = "Active playback controls + Pixel ambient song",
            checked = prefs.smartspaceShowMedia,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on -> graph.store.updatePrefs { it.copy(smartspaceShowMedia = on) } }
        addSwitch(
            iconRes = R.drawable.ic_copy,
            title = "OTP & Notification Smartspace",
            subtitle = "1-tap verification code copy + unread badges",
            checked = prefs.smartspaceShowNotifications,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on -> graph.store.updatePrefs { it.copy(smartspaceShowNotifications = on) } }
        addSwitch(
            iconRes = R.drawable.ic_bluetooth,
            title = "Bluetooth Accessory Battery",
            subtitle = "Earbuds & watch battery level when connected",
            checked = prefs.smartspaceShowBluetooth,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on -> graph.store.updatePrefs { it.copy(smartspaceShowBluetooth = on) } }
        val hiddenEmpty = prefs.hiddenApps.isEmpty()
        addSwitch(
            iconRes = R.drawable.ic_wallpaper,
            title = "Screenshot Quick Actions",
            subtitle = "Show Copy and Copy & Delete notification actions",
            checked = prefs.screenshotActionsEnabled,
            pos = if (hiddenEmpty) OrbitUi.SegmentPos.BOTTOM else OrbitUi.SegmentPos.MIDDLE
        ) { on -> graph.store.updatePrefs { it.copy(screenshotActionsEnabled = on) } }

        if (!hiddenEmpty) {
            addActionRow(
                iconRes = R.drawable.ic_visibility_off,
                title = "Hidden Apps (${prefs.hiddenApps.size})",
                subtitle = "Tap to unhide all hidden drawer apps",
                chipText = "Restore",
                pos = OrbitUi.SegmentPos.BOTTOM
            ) {
                graph.store.updatePrefs { it.copy(hiddenApps = emptySet()) }
                Toast.makeText(this, "Hidden apps restored", Toast.LENGTH_SHORT).show()
                rebuildUi()
            }
        }

        // 3. Permissions & Privacy
        addSectionHeader("Permissions & Privacy")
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

        // 4. Backup & Focus
        addSectionHeader("Backup & Focus")
        addSwitch(
            iconRes = R.drawable.ic_headphones,
            title = "Context-Aware Audio Dock",
            subtitle = "Auto-surface your music or podcast app in Dock when Bluetooth audio connects",
            checked = prefs.smartAudioDockEnabled,
            pos = OrbitUi.SegmentPos.TOP
        ) { on ->
            graph.store.updatePrefs { it.copy(smartAudioDockEnabled = on) }
        }
        addActionRow(
            iconRes = R.drawable.ic_shield,
            title = "Mindful Pause Apps (${prefs.mindfulPackages.size})",
            subtitle = if (prefs.mindfulPackages.isEmpty()) {
                "Long-press any app › Mindful Pause to add a calming check-in"
            } else {
                "Tap to clear all Mindful Pause apps"
            },
            chipText = if (prefs.mindfulPackages.isEmpty()) "None" else "Clear",
            chipAccent = prefs.mindfulPackages.isNotEmpty(),
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            if (prefs.mindfulPackages.isNotEmpty()) {
                graph.store.updatePrefs { it.copy(mindfulPackages = emptySet()) }
                Toast.makeText(this, "Mindful Pause list cleared", Toast.LENGTH_SHORT).show()
                rebuildUi()
            } else {
                Toast.makeText(this, "Long-press an app icon to enable Mindful Pause", Toast.LENGTH_SHORT).show()
            }
        }
        addActionRow(
            iconRes = R.drawable.ic_share,
            title = "Export Orbit Backup",
            subtitle = "Save pages, slots, folders, shortcuts, aliases & notes to .orbit.json",
            chipText = "Export",
            chipAccent = true,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            exportBackupLauncher.launch("orbit-backup.orbit.json")
        }
        addActionRow(
            iconRes = R.drawable.ic_tune,
            title = "Restore Orbit Backup",
            subtitle = "Load saved layout, preferences & notes from a backup file",
            chipText = "Import",
            chipAccent = false,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) {
            importBackupLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
        }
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
        col.addView(TextView(this).apply {
            text = "Current: ${cols}×${rows} (${cols * rows} slots per screen)"
            textSize = 12.5f
            setTextColor(palette.onSurfaceVariant)
        })
        labelRow.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(labelRow)

        val options = listOf(4 to 4, 4 to 5, 5 to 4, 5 to 5)
        val segRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        options.forEachIndexed { idx, (c, r) ->
            val selected = cols == c && rows == r
            val chip = TextView(this).apply {
                text = "${c}×${r}"
                textSize = 13f
                gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = OrbitUi.rippleCard(
                    fillColor = if (selected) palette.primaryContainer else palette.surfaceContainerHighest,
                    radiusPx = dp(14).toFloat(),
                    palette = palette
                )
                setTextColor(if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant)
                setOnClickListener {
                    graph.store.updatePrefs { it.copy(gridColumns = c, gridRows = r) }
                    graph.store.updateLayout { layout ->
                        layout.rebalanceOverflow(c, r) { "page_${java.util.UUID.randomUUID()}" }
                    }
                    rebuildUi()
                }
            }
            segRow.addView(
                chip,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < options.lastIndex) marginEnd = dp(6)
                }
            )
        }
        card.addView(segRow)
        contentCol.addView(card)
    }

    private fun addSectionHeader(title: String) {
        val tv = TextView(this).apply {
            text = title
            textSize = 13.5f
            setTextColor(palette.primary)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(4), dp(14), dp(4), dp(8))
        }
        contentCol.addView(tv)
    }

    private fun addSwitch(
        iconRes: Int,
        title: String,
        subtitle: String,
        checked: Boolean,
        pos: OrbitUi.SegmentPos,
        onChange: (Boolean) -> Unit
    ) {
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
        val t = TextView(this).apply {
            text = title
            textSize = 15f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(palette.onSurface)
        }
        val s = TextView(this).apply {
            text = subtitle
            textSize = 12.5f
            setTextColor(palette.onSurfaceVariant)
        }
        col.addView(t)
        col.addView(s)

        val sw = MaterialSwitch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
        }
        row.setOnClickListener { sw.toggle() }
        row.addView(iconBadge(iconRes), LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(12) })
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(10)
        })
        row.addView(sw)
        contentCol.addView(row)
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
        val t = TextView(this).apply {
            text = title
            textSize = 15f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(palette.onSurface)
        }
        val s = TextView(this).apply {
            text = subtitle
            textSize = 12.5f
            setTextColor(palette.onSurfaceVariant)
        }
        col.addView(t)
        col.addView(s)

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
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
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
}
