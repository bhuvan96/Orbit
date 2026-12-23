package com.orbit.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.CatalogSnapshot
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.apps.IconRenderStyle
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AccentPaletteMode
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.DockSearchAction
import com.orbit.launcher.core.DockSearchProvider
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitCapabilities
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.PhoneMetrics
import com.orbit.launcher.core.PhoneMetricsEngine
import com.orbit.launcher.core.WallpaperContrastEstimator
import com.orbit.launcher.core.WallpaperLabelContrast
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.edge.EdgeFlickHandleView
import com.orbit.launcher.edge.EdgeSide
import com.orbit.launcher.search.UniversalAppRouter
import com.orbit.launcher.settings.SettingsDeviceHealthSheet
import com.orbit.launcher.settings.SettingsPresetsEngine
import com.orbit.launcher.settings.StarterPresetId
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.workspace.AppDrawerSheet
import com.orbit.launcher.workspace.DockView
import com.orbit.launcher.workspace.HomeCockpitView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Deep stress-testing across accessibility font scaling (1.3x / 1.5x), RTL Arabic locales,
 * ultra-compact 320dp budget phones, WCAG AA color contrast for all curated accent palettes,
 * cross-device backup/restore forward compatibility, OEM dual-app/work-profile drawer tabs,
 * notification listener rebind debouncing, and dynamic Edge Handle gesture exclusion updates.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class MultiDeviceStressAndEdgeCasesRobolectricTest {

    private var origManufacturer: String = ""
    private var origBrand: String = ""

    @Before
    fun setUp() {
        origManufacturer = Build.MANUFACTURER
        origBrand = Build.BRAND
        OrbitCapabilities.resetForTests()
        OrbitTheme.configure(AccentPaletteMode.SYSTEM_DYNAMIC, WallpaperLabelContrast.AUTO)
    }

    @After
    fun tearDown() {
        ReflectionHelpers.setStaticField(Build::class.java, "MANUFACTURER", origManufacturer)
        ReflectionHelpers.setStaticField(Build::class.java, "BRAND", origBrand)
        OrbitCapabilities.resetForTests()
        OrbitTheme.configure(AccentPaletteMode.SYSTEM_DYNAMIC, WallpaperLabelContrast.AUTO)
    }

    private fun contrastRatio(fgArgb: Int, bgArgb: Int): Double {
        val l1 = WallpaperContrastEstimator.relativeLuminance(fgArgb)
        val l2 = WallpaperContrastEstimator.relativeLuminance(bgArgb)
        val bright = max(l1, l2)
        val dark = min(l1, l2)
        return (bright + 0.05) / (dark + 0.05)
    }

    @Test
    fun allCuratedAccentPalettes_meetWcagAaContrastInBothLightAndDarkModes() {
        val modes = listOf(
            "Light" to "w412dp-h915dp-notnight-xxhdpi",
            "Dark" to "w412dp-h915dp-night-xxhdpi"
        )
        for ((modeLabel, qual) in modes) {
            RuntimeEnvironment.setQualifiers(qual)
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            for (accent in AccentPaletteMode.values()) {
                OrbitTheme.configure(accent, WallpaperLabelContrast.AUTO)
                val p = OrbitTheme.resolve(ctx)

                val primaryRatio = contrastRatio(p.onPrimary, p.primary)
                val containerRatio = contrastRatio(p.onPrimaryContainer, p.primaryContainer)
                val surfaceRatio = contrastRatio(p.onSurface, p.surface)

                assertTrue(
                    "$modeLabel $accent: onPrimary/primary contrast ${"%.2f".format(primaryRatio)} must be >= 4.5:1",
                    primaryRatio >= 4.5
                )
                assertTrue(
                    "$modeLabel $accent: onPrimaryContainer/primaryContainer contrast ${"%.2f".format(containerRatio)} must be >= 4.5:1",
                    containerRatio >= 4.5
                )
                assertTrue(
                    "$modeLabel $accent: onSurface/surface contrast ${"%.2f".format(surfaceRatio)} must be >= 4.5:1",
                    surfaceRatio >= 4.5
                )
            }
        }
    }

    @Test
    fun accessibilityLargeFont_rtlArabic_andUltraCompact320dp_layoutCleanlyWithoutCrash() {
        val stressConfigs = listOf(
            Triple("Ultra-Compact 320dp Budget", "motorola", "w320dp-h640dp-notnight-xhdpi"),
            Triple("Compact 360dp Large Font 1.5x", "samsung", "w360dp-h700dp-notnight-xxhdpi"),
            Triple("RTL Arabic Xiaomi Standard", "Xiaomi", "ar-rSA-ldrtl-w393dp-h873dp-night-xxhdpi")
        )

        for ((label, oem, qual) in stressConfigs) {
            ReflectionHelpers.setStaticField(Build::class.java, "MANUFACTURER", oem)
            ReflectionHelpers.setStaticField(Build::class.java, "BRAND", oem)
            RuntimeEnvironment.setQualifiers(qual)

            if (label.contains("1.5x")) {
                val app = RuntimeEnvironment.getApplication()
                val cfg = Configuration(app.resources.configuration).apply { fontScale = 1.5f }
                @Suppress("DEPRECATION")
                app.resources.updateConfiguration(cfg, app.resources.displayMetrics)
            }

            // 1. SettingsActivity Hub + Appearance + Device Health Sheet
            val settingsController = Robolectric.buildActivity(SettingsActivity::class.java).setup()
            val settingsAct = settingsController.get()
            val palette = OrbitTheme.resolve(settingsAct)
            SettingsDeviceHealthSheet.show(settingsAct, palette, {}, {})
            val dlg = ShadowDialog.getLatestDialog()
            assertNotNull("$label: DeviceHealthSheet dialog missing", dlg)
            assertTrue("$label: DeviceHealthSheet must show", dlg.isShowing)
            dlg.dismiss()

            // 2. Measure HomeCockpitView, DockView, and AppDrawerSheet
            val dm = settingsAct.resources.displayMetrics
            val wPx = dm.widthPixels
            val hPx = dm.heightPixels
            val density = dm.density
            val catalog = AppCatalog(settingsAct)
            val pipeline = IconPipeline(settingsAct).apply {
                updateStyle(IconRenderStyle.from(OrbitPrefs(), palette))
            }

            val cockpit = HomeCockpitView(settingsAct, isPrimaryPage = true)
            cockpit.applyPalette(palette)
            cockpit.measure(
                View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY)
            )
            cockpit.layout(0, 0, wPx, hPx)
            assertEquals("$label: HomeCockpitView width", wPx, cockpit.measuredWidth)
            assertEquals("$label: HomeCockpitView height", hPx, cockpit.measuredHeight)

            val dock = DockView(settingsAct)
            dock.applyPalette(palette)
            dock.render(OrbitLayout(), catalog, pipeline, OrbitPrefs(), emptyMap())
            dock.measure(
                View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.AT_MOST)
            )
            dock.layout(0, 0, dock.measuredWidth, dock.measuredHeight)
            assertTrue("$label: DockView measured height positive", dock.measuredHeight > (48 * density).roundToInt())

            val drawer = AppDrawerSheet(settingsAct)
            drawer.attach(pipeline)
            drawer.applyTheme(palette, OrbitPrefs())
            val waPersonal = AppEntry(
                key = AppKey("com.example.wa", "com.example.wa.Main"),
                label = "WhatsApp",
                normalizedLabel = "whatsapp",
                initials = "w",
                packageTokens = listOf("example", "wa"),
                componentName = ComponentName("com.example.wa", "com.example.wa.Main"),
                profile = ProfileKind.PERSONAL
            )
            val waCloned = AppEntry(
                key = AppKey("com.example.wa", "com.example.wa.Main", 999L),
                label = "WhatsApp",
                normalizedLabel = "whatsapp",
                initials = "w",
                packageTokens = listOf("example", "wa"),
                componentName = ComponentName("com.example.wa", "com.example.wa.Main"),
                profile = ProfileKind.CLONE
            )
            val slackWork = AppEntry(
                key = AppKey("com.example.slack", "com.example.slack.Main", 10L),
                label = "Slack",
                normalizedLabel = "slack",
                initials = "s",
                packageTokens = listOf("example", "slack"),
                componentName = ComponentName("com.example.slack", "com.example.slack.Main"),
                profile = ProfileKind.WORK
            )
            val entries = listOf(waPersonal, waCloned, slackWork)
            val mockSnapshot = CatalogSnapshot(
                apps = entries,
                byKey = entries.associateBy { it.key.storageKey },
                hasWorkProfile = true,
                hasPrivateSpace = false,
                hasClonedApps = true
            )
            drawer.submitData(
                snapshot = mockSnapshot,
                layout = OrbitLayout(),
                prefs = OrbitPrefs(),
                launchCounts = emptyMap(),
                badgeCounts = emptyMap()
            )
            drawer.measure(
                View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY)
            )
            drawer.layout(0, 0, wPx, hPx)
            assertEquals("$label: AppDrawerSheet width", wPx, drawer.measuredWidth)
            assertEquals("$label: AppDrawerSheet height", hPx, drawer.measuredHeight)

            settingsController.pause().stop().destroy()

            // 3. Verify LauncherActivity survives extreme viewport/RTL/large-font boot
            val launcherController = Robolectric.buildActivity(LauncherActivity::class.java).setup()
            val root = launcherController.get().findViewById<ViewGroup>(android.R.id.content)
            assertTrue("$label: LauncherActivity content populated", root.childCount > 0)
            launcherController.pause().resume().stop().destroy()

            // Reset fontScale
            if (label.contains("1.5x")) {
                val app = RuntimeEnvironment.getApplication()
                val cfg = Configuration(app.resources.configuration).apply { fontScale = 1.0f }
                @Suppress("DEPRECATION")
                app.resources.updateConfiguration(cfg, app.resources.displayMetrics)
            }
        }
    }

    @Test
    fun extremeAspectRatios_phoneMetricsNeverProduceNegativeOrOverlappingGeometry() {
        val extremeScreens = listOf(
            // (widthDp, heightDp, navInsetDp, topCutoutDp, threeBtn, curved)
            listOf(320f, 640f, 48f, 44f, 1f, 0f), // Budget compact 3-button + tall notch
            listOf(360f, 700f, 48f, 38f, 1f, 1f), // Compact 3-button + curved edge
            listOf(360f, 840f, 24f, 32f, 0f, 0f), // Sony 21:9 tall narrow
            listOf(440f, 960f, 24f, 36f, 0f, 1f), // S24 Ultra
            listOf(480f, 1060f, 24f, 36f, 0f, 1f) // Ultra phone w/ Small Display Size
        )
        for (cfg in extremeScreens) {
            for (cols in listOf(4, 5)) {
                for (rows in listOf(4, 5)) {
                    val m = PhoneMetricsEngine.compute(
                        widthDp = cfg[0],
                        heightDp = cfg[1],
                        gridColumns = cols,
                        gridRows = rows,
                        navBarInsetDp = cfg[2],
                        topCutoutDp = cfg[3],
                        showDockSearchPill = true,
                        isThreeButtonNav = cfg[4] > 0.5f,
                        isCurvedEdgeSuspected = cfg[5] > 0.5f
                    )
                    assertTrue("iconSizeDp >= 44 on ${cfg[0]}x${cfg[1]} ${cols}x${rows}", m.iconSizeDp >= 44f)
                    assertTrue("cellWidthDp >= iconSizeDp on ${cfg[0]}x${cfg[1]} ${cols}x${rows}", m.cellWidthDp >= m.iconSizeDp)
                    assertTrue("cellHeightDp >= iconSizeDp + 14 on ${cfg[0]}x${cfg[1]} ${cols}x${rows}", m.cellHeightDp >= m.iconSizeDp + 14f)
                    assertTrue(
                        "edgeHandleMaxExclusionHeightDp <= 200dp",
                        m.edgeHandleMaxExclusionHeightDp <= PhoneMetrics.MAX_SYSTEM_GESTURE_EXCLUSION_DP
                    )
                }
            }
        }
    }

    @Test
    fun notificationListenerRebind_debounces60sAndSkipsWhenConnectedOrDisabled() {
        assertFalse(
            "Must NOT rebind when Notification Access is disabled",
            OrbitNotificationListener.shouldRequestRebind(
                isNotificationAccessEnabled = false,
                isListenerConnected = false,
                lastAttemptMs = 0L,
                nowMs = 100_000L
            )
        )
        assertFalse(
            "Must NOT rebind when listener is already connected",
            OrbitNotificationListener.shouldRequestRebind(
                isNotificationAccessEnabled = true,
                isListenerConnected = true,
                lastAttemptMs = 0L,
                nowMs = 100_000L
            )
        )
        assertTrue(
            "Should rebind on first disconnected check when enabled",
            OrbitNotificationListener.shouldRequestRebind(
                isNotificationAccessEnabled = true,
                isListenerConnected = false,
                lastAttemptMs = 0L,
                nowMs = 100_000L
            )
        )
        assertFalse(
            "Must debounce within 60 seconds of previous attempt",
            OrbitNotificationListener.shouldRequestRebind(
                isNotificationAccessEnabled = true,
                isListenerConnected = false,
                lastAttemptMs = 100_000L,
                nowMs = 159_999L
            )
        )
        assertTrue(
            "Should allow rebind again once 60 seconds have elapsed",
            OrbitNotificationListener.shouldRequestRebind(
                isNotificationAccessEnabled = true,
                isListenerConnected = false,
                lastAttemptMs = 100_000L,
                nowMs = 160_000L
            )
        )
    }

    @Test
    fun edgeHandleView_reapplies200dpGestureExclusionOnEveryResizeAndVerticalDrag() {
        RuntimeEnvironment.setQualifiers("w412dp-h915dp-night-xxhdpi")
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val density = ctx.resources.displayMetrics.density
        val maxAllowedPx = (PhoneMetrics.MAX_SYSTEM_GESTURE_EXCLUSION_DP * density).roundToInt()
        val handle = EdgeFlickHandleView(ctx, onTrigger = {})
        handle.applyVisuals(OrbitTheme.resolve(ctx), EdgeSide.RIGHT, 55, true, 4)

        val widthsAndHeights = listOf(
            (22 * density).roundToInt() to (140 * density).roundToInt(),
            (22 * density).roundToInt() to (260 * density).roundToInt(),
            (26 * density).roundToInt() to (320 * density).roundToInt()
        )
        for ((wPx, hPx) in widthsAndHeights) {
            for (yOffset in listOf(0, 250, 600)) {
                handle.measure(
                    View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY)
                )
                handle.layout(0, yOffset, wPx, yOffset + hPx)
                val rects = handle.systemGestureExclusionRects
                assertTrue("Expected exclusion rects after layout at y=$yOffset, h=$hPx", rects.isNotEmpty())
                for (r in rects) {
                    assertTrue(
                        "Exclusion rect height ${r.height()} must stay <= $maxAllowedPx px (200dp)",
                        r.height() <= maxAllowedPx
                    )
                    assertTrue("Exclusion rect must be in view-local coords 0..$hPx", r.top >= 0 && r.bottom <= hPx)
                }
            }
        }
    }

    @Test
    fun universalAppRouter_neverThrowsOnCompletelyBareDeGoogledPhone() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        // None of these should throw ActivityNotFoundException on a bare AOSP/de-Googled device
        UniversalAppRouter.openWeather(ctx, preferredPackage = "")
        UniversalAppRouter.openDefaultAssistant(ctx)
        UniversalAppRouter.resolveDefaultUtilityPackages(ctx)
        for (provider in DockSearchProvider.values()) {
            UniversalAppRouter.launchDockSearch(
                context = ctx,
                provider = provider,
                onOpenOrbitPalette = {}
            )
            UniversalAppRouter.openWebSearch(ctx, provider, "orbit launcher")
        }
        var flashCalled = false
        var noteCalled = false
        for (action in DockSearchAction.values()) {
            UniversalAppRouter.executeDockAction(
                context = ctx,
                action = action,
                onToggleFlashlight = { flashCalled = true },
                onQuickNote = { noteCalled = true },
                onFallbackPalette = {}
            )
        }
        assertTrue("FLASHLIGHT dock action must invoke callback", flashCalled)
        assertTrue("QUICK_NOTE dock action must invoke callback", noteCalled)
    }

    @Test
    fun crossDeviceBackupRestore_stripsBoundWidgetsAndHandlesLegacyAndFutureEnumFields() {
        // 1. Export backup with device-bound AppWidget IDs and restore on a different OEM phone
        val sourceLayout = OrbitLayout(
            pages = listOf(
                HomePage(
                    id = "p0",
                    widgets = listOf(
                        HomeWidgetItem(id = "w1", widgetIds = listOf(42, 99), col = 0, row = 0, colSpan = 4, rowSpan = 2)
                    )
                )
            ),
            feedWidgetId = 77
        )
        val encoded = OrbitBackupManager.encodeBackup(
            prefs = OrbitPrefs(accentPaletteMode = AccentPaletteMode.COBALT),
            layout = sourceLayout,
            notes = emptyList()
        )
        val restored = OrbitBackupManager.decodeBackup(encoded)
        assertNotNull("Valid backup must decode", restored)
        assertEquals(AccentPaletteMode.COBALT, restored!!.prefs.accentPaletteMode)
        assertTrue(
            "Restored backup must strip device-bound AppWidget IDs for cross-OEM portability",
            OrbitBackupManager.collectBoundAppWidgetIds(restored.layout).isEmpty()
        )

        // 2. Legacy backup JSON completely missing all new universal fields
        val legacyJson = """
            {
              "version": 1,
              "exportedAtMs": 1700000000000,
              "prefs": { "gridColumns": 5, "gridRows": 4 },
              "layout": {}
            }
        """.trimIndent()
        val legacyRestored = OrbitBackupManager.decodeBackup(legacyJson)
        assertNotNull("Legacy backup missing new universal fields must decode cleanly", legacyRestored)
        assertEquals(5, legacyRestored!!.prefs.gridColumns)
        assertEquals(AccentPaletteMode.SYSTEM_DYNAMIC, legacyRestored.prefs.accentPaletteMode)

        // 3. Forward-compatibility: backup with an unrecognized future enum value should gracefully coerce to default
        val futureEnumJson = """
            {
              "version": 1,
              "exportedAtMs": 1700000000000,
              "prefs": {
                "gridColumns": 4,
                "accentPaletteMode": "FUTURE_AURORA_2028",
                "blurStyle": "QUANTUM_GLASS_V9"
              },
              "layout": {}
            }
        """.trimIndent()
        val futureRestored = OrbitBackupManager.decodeBackup(futureEnumJson)
        assertNotNull("Backup with unknown future enum values must coerce to safe defaults instead of failing", futureRestored)
        assertEquals(AccentPaletteMode.SYSTEM_DYNAMIC, futureRestored!!.prefs.accentPaletteMode)
    }

    @Test
    fun starterPresets_preserveUserCuratedSetsAndRespectPermissionGates() {
        val base = OrbitPrefs(
            hiddenApps = setOf("com.secret.app/Main"),
            appAliases = mapOf("com.bank.app/Main" to "bank"),
            edgeFlickEnabled = false,
            instantPlaceCardsEnabled = false
        )

        for (preset in StarterPresetId.values()) {
            val appliedWithoutPerms = SettingsPresetsEngine.apply(
                presetId = preset,
                current = base,
                hasOverlayPermission = false,
                hasLocationPermission = false
            )
            assertEquals("Preset $preset must preserve hiddenApps", base.hiddenApps, appliedWithoutPerms.hiddenApps)
            assertEquals("Preset $preset must preserve appAliases", base.appAliases, appliedWithoutPerms.appAliases)
            assertFalse("Preset $preset must not force edgeFlickEnabled without overlay permission", appliedWithoutPerms.edgeFlickEnabled)
            assertFalse("Preset $preset must not force instantPlaceCardsEnabled without location permission", appliedWithoutPerms.instantPlaceCardsEnabled)
            assertTrue("Preset $preset gridColumns in 4..5", appliedWithoutPerms.gridColumns in 4..5)
            assertTrue("Preset $preset gridRows in 4..5", appliedWithoutPerms.gridRows in 4..5)
        }
    }

    @Test
    fun assistantPicker_replacesGoogleWithGeminiAlongsideMuseClaudeChatGpt() {
        val raw = listOf(
            com.orbit.launcher.search.InstalledAssistantApp(
                id = "com.google.android.googlequicksearchbox",
                label = "Google",
                packageName = "com.google.android.googlequicksearchbox",
                activityName = "com.google.android.apps.search.assistant.AssistActivity"
            ),
            com.orbit.launcher.search.InstalledAssistantApp(
                id = "com.muse.assistant",
                label = "Muse",
                packageName = "com.muse.assistant",
                activityName = "com.muse.assistant.AssistActivity"
            ),
            com.orbit.launcher.search.InstalledAssistantApp(
                id = "com.anthropic.claude",
                label = "Claude",
                packageName = "com.anthropic.claude",
                activityName = "com.anthropic.claude.AssistActivity"
            ),
            com.orbit.launcher.search.InstalledAssistantApp(
                id = "com.openai.chatgpt",
                label = "ChatGPT",
                packageName = "com.openai.chatgpt",
                activityName = "com.openai.chatgpt.AssistActivity"
            )
        )

        val normalized = com.orbit.launcher.search.UniversalRoutePlanner.normalizeAssistantCandidates(
            rawAssistants = raw,
            hasStandaloneGemini = true,
            orbitPackage = "com.orbit.launcher"
        )
        assertEquals(listOf("Gemini", "ChatGPT", "Claude", "Muse"), normalized.map { it.label })
        assertTrue("Gemini entry must have isGemini=true", normalized.first().isGemini)
        assertFalse("Generic Google entry must be replaced with Gemini", normalized.any { it.label == "Google" })

        // De-Googled phone without Google App or Gemini must NOT inject a fake Gemini entry
        val deGoogled = com.orbit.launcher.search.UniversalRoutePlanner.normalizeAssistantCandidates(
            rawAssistants = raw.filterNot { it.packageName == "com.google.android.googlequicksearchbox" },
            hasStandaloneGemini = false,
            orbitPackage = "com.orbit.launcher"
        )
        assertEquals(listOf("ChatGPT", "Claude", "Muse"), deGoogled.map { it.label })

        // Verify the Material 3 Assistant Picker Sheet inflates and displays cleanly
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val activity = controller.get()
        com.orbit.launcher.settings.SettingsUniversalPickersSheet.showAssistantPickerSheet(
            context = activity,
            palette = OrbitTheme.resolve(activity),
            assistants = normalized,
            currentPreferredId = "",
            onSelect = { _, _ -> }
        )
        val dlg = ShadowDialog.getLatestDialog()
        assertNotNull("Assistant picker dialog must show", dlg)
        assertTrue("Assistant picker dialog must be showing", dlg.isShowing)
        dlg.dismiss()
        controller.pause().stop().destroy()
    }
}
