package com.orbit.launcher

import android.content.Intent
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.apps.IconRenderStyle
import com.orbit.launcher.core.AccentPaletteMode
import com.orbit.launcher.core.BlurCapabilityTier
import com.orbit.launcher.core.BlurStyle
import com.orbit.launcher.core.DockSearchAction
import com.orbit.launcher.core.DockSearchProvider
import com.orbit.launcher.core.HapticIntensity
import com.orbit.launcher.core.OrbitCapabilities
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.WallpaperLabelContrast
import com.orbit.launcher.settings.SettingCapability
import com.orbit.launcher.settings.SettingsCategory
import com.orbit.launcher.settings.SettingsDeviceHealthSheet
import com.orbit.launcher.settings.SettingsRegistry
import com.orbit.launcher.settings.SettingsUniversalPickersSheet
import com.orbit.launcher.workspace.DockView
import com.orbit.launcher.workspace.HomeCellGrid
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import kotlin.math.roundToInt

/**
 * Real Android UI, Activity, Bottom Sheet, and View layout tests across Compact (360dp),
 * Standard (412dp), and Ultra (440dp) phones, multiple OEMs, and both Full & Play editions.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MultiDeviceUiAndSettingsRobolectricTest {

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

    @Test
    fun settingsActivity_rendersAllPagesAndMatchesEveryRegistryTagInBothEditions() {
        val screenConfigs = listOf(
            Triple("Samsung Compact", "samsung", "w360dp-h700dp-notnight-xxhdpi"),
            Triple("Xiaomi Standard", "Xiaomi", "w393dp-h873dp-night-xxhdpi"),
            Triple("OnePlus Ultra", "OnePlus", "w440dp-h960dp-night-xxhdpi")
        )

        for ((label, oem, qual) in screenConfigs) {
            ReflectionHelpers.setStaticField(Build::class.java, "MANUFACTURER", oem)
            ReflectionHelpers.setStaticField(Build::class.java, "BRAND", oem)
            RuntimeEnvironment.setQualifiers(qual)

            for (sideload in listOf(false, true)) {
                OrbitCapabilities.overrideForTests(sideloadEnabled = sideload)
                val itemsByCategory = SettingsRegistry.allItems
                    .filter { it.capability.isAvailable() }
                    .groupBy { it.category }

                for ((category, items) in itemsByCategory) {
                    val intent = Intent(RuntimeEnvironment.getApplication(), SettingsActivity::class.java).apply {
                        putExtra(SettingsActivity.EXTRA_INITIAL_PAGE, category.routeKey)
                    }
                    val controller = Robolectric.buildActivity(SettingsActivity::class.java, intent).setup()
                    val activity = controller.get()
                    val root = activity.findViewById<ViewGroup>(android.R.id.content)
                    assertNotNull("$label ($category): content root missing", root)

                    // Verify every searchable SettingsRegistry item has an actual tagged view in its page!
                    for (item in items) {
                        val taggedView = root.findViewWithTag<View>(item.id)
                        assertNotNull(
                            "$label [sideload=$sideload]: SettingsRegistry item '${item.id}' missing view tag on page ${category.routeKey}",
                            taggedView
                        )
                    }

                    controller.pause().stop().destroy()
                }
            }
        }
    }

    @Test
    fun settingsActivity_allUniversalBottomSheetsAndDeviceHealthSheetInflateAcrossOems() {
        val oems = listOf(
            "samsung" to "w440dp-h960dp-night-xxhdpi",
            "Xiaomi" to "w360dp-h780dp-notnight-xhdpi",
            "OnePlus" to "w412dp-h919dp-night-xxhdpi",
            "vivo" to "w412dp-h915dp-notnight-xxhdpi",
            "Nothing" to "w412dp-h915dp-night-xxhdpi",
            "motorola" to "w384dp-h854dp-notnight-xxhdpi"
        )

        for ((oem, qual) in oems) {
            ReflectionHelpers.setStaticField(Build::class.java, "MANUFACTURER", oem)
            ReflectionHelpers.setStaticField(Build::class.java, "BRAND", oem)
            RuntimeEnvironment.setQualifiers(qual)

            val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
            val activity = controller.get()
            val palette = OrbitTheme.resolve(activity)

            // 1. Device Compatibility & Battery Health Sheet
            SettingsDeviceHealthSheet.show(
                context = activity,
                palette = palette,
                onRequestDefaultHome = {},
                onOpenPipGuide = {}
            )
            val healthDialog = ShadowDialog.getLatestDialog()
            assertNotNull("$oem: Device Health dialog did not show", healthDialog)
            assertTrue("$oem: Device Health dialog must be showing", healthDialog.isShowing)
            healthDialog.dismiss()

            // 2. Accent Palette Sheet
            SettingsUniversalPickersSheet.showAccentPaletteSheet(activity, palette, AccentPaletteMode.COBALT) {}
            ShadowDialog.getLatestDialog().let { dlg ->
                assertTrue("$oem: Accent sheet must show", dlg.isShowing)
                dlg.dismiss()
            }

            // 3. Label Contrast Sheet
            SettingsUniversalPickersSheet.showLabelContrastSheet(activity, palette, WallpaperLabelContrast.AUTO) {}
            ShadowDialog.getLatestDialog().let { dlg ->
                assertTrue("$oem: Contrast sheet must show", dlg.isShowing)
                dlg.dismiss()
            }

            // 4. Blur Style Sheet
            SettingsUniversalPickersSheet.showBlurStyleSheet(
                activity,
                palette,
                BlurStyle.AUTO,
                BlurCapabilityTier.FROSTED_SCRIM_ONLY
            ) {}
            ShadowDialog.getLatestDialog().let { dlg ->
                assertTrue("$oem: Blur Style sheet must show", dlg.isShowing)
                dlg.dismiss()
            }

            // 5. Haptic Intensity Sheet
            SettingsUniversalPickersSheet.showHapticIntensitySheet(activity, palette, HapticIntensity.LIGHT) {}
            ShadowDialog.getLatestDialog().let { dlg ->
                assertTrue("$oem: Haptic Intensity sheet must show", dlg.isShowing)
                dlg.dismiss()
            }

            // 6. Dock Search Provider Sheet
            SettingsUniversalPickersSheet.showDockSearchProviderSheet(activity, palette, DockSearchProvider.DUCKDUCKGO) {}
            ShadowDialog.getLatestDialog().let { dlg ->
                assertTrue("$oem: Dock Search Provider sheet must show", dlg.isShowing)
                dlg.dismiss()
            }

            // 7. Weather App Picker Sheet
            SettingsUniversalPickersSheet.showWeatherAppPickerSheet(activity, palette, "") {}
            ShadowDialog.getLatestDialog().let { dlg ->
                assertTrue("$oem: Weather App Picker sheet must show", dlg.isShowing)
                dlg.dismiss()
            }

            // 8. PiP Guide Sheet
            SettingsPipGuideSheet.show(activity, palette) {}
            ShadowDialog.getLatestDialog().let { dlg ->
                assertTrue("$oem: PiP Guide sheet must show", dlg.isShowing)
                dlg.dismiss()
            }

            controller.pause().stop().destroy()
        }
    }

    @Test
    fun dockViewAndHomeCellGrid_measureAndLayoutCleanlyAcrossCompactStandardAndUltraPhones() {
        val viewports = listOf(
            Triple("Compact 360x700", "w360dp-h700dp-notnight-xhdpi", 4 to 5),
            Triple("Standard 412x915", "w412dp-h915dp-night-xxhdpi", 4 to 4),
            Triple("Ultra 440x960", "w440dp-h960dp-night-xxxhdpi", 5 to 5)
        )

        for ((label, qual, grid) in viewports) {
            RuntimeEnvironment.setQualifiers(qual)
            val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
            val dm = activity.resources.displayMetrics
            val wPx = dm.widthPixels
            val hPx = dm.heightPixels
            val density = dm.density

            // Test DockView across all DockSearchProviders and DockSearchActions
            val dock = DockView(activity)
            val catalog = AppCatalog(activity)
            val palette = OrbitTheme.resolve(activity)
            val pipeline = IconPipeline(activity).apply {
                updateStyle(IconRenderStyle.from(OrbitPrefs(), palette))
            }

            val sampleDockLayout = OrbitLayout(
                dock = listOf(
                    com.orbit.launcher.core.WorkspaceItem.App(
                        id = "dock-1",
                        key = com.orbit.launcher.core.AppKey("com.example.dialer", "com.example.dialer.Main")
                    ),
                    com.orbit.launcher.core.WorkspaceItem.App(
                        id = "dock-2",
                        key = com.orbit.launcher.core.AppKey("com.example.messages", "com.example.messages.Main")
                    ),
                    com.orbit.launcher.core.WorkspaceItem.App(
                        id = "dock-3",
                        key = com.orbit.launcher.core.AppKey("com.example.browser", "com.example.browser.Main")
                    ),
                    com.orbit.launcher.core.WorkspaceItem.App(
                        id = "dock-4",
                        key = com.orbit.launcher.core.AppKey("com.example.camera", "com.example.camera.Main")
                    )
                )
            )

            for (provider in DockSearchProvider.values()) {
                for (action in listOf(DockSearchAction.LENS, DockSearchAction.ASSISTANT, DockSearchAction.VOICE, DockSearchAction.QUICK_NOTE)) {
                    val prefs = OrbitPrefs(
                        gridColumns = grid.first,
                        gridRows = grid.second,
                        dockSearchProvider = provider,
                        dockSearchAction = action,
                        showDockSearchPill = true
                    )
                    dock.applyPalette(palette)
                    dock.render(
                        layout = sampleDockLayout,
                        catalog = catalog,
                        iconPipeline = pipeline,
                        prefs = prefs,
                        badges = emptyMap()
                    )
                    dock.measure(
                        View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.AT_MOST)
                    )
                    dock.layout(0, 0, dock.measuredWidth, dock.measuredHeight)
                    assertTrue("$label $provider $action: DockView width must match viewport", dock.measuredWidth == wPx)
                    val minH = (60 * density).roundToInt()
                    val maxH = (240 * density).roundToInt()
                    assertTrue(
                        "$label $provider $action: DockView height (${dock.measuredHeight}px) must be in $minH..$maxH",
                        dock.measuredHeight in minH..maxH
                    )
                }
            }

            // Test HomeCellGrid measurement & layout
            val cellGrid = HomeCellGrid(activity)
            val gridH = (hPx * 0.62f).roundToInt()
            cellGrid.columns = grid.first
            cellGrid.rows = grid.second
            cellGrid.cellHeightPx = gridH / grid.second
            cellGrid.iconSizePx = (52f * density).roundToInt()
            cellGrid.widgetTopInsetPx = (6f * density).roundToInt()
            cellGrid.widgetMinHorizInsetPx = (6f * density).roundToInt()
            cellGrid.measure(
                View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(gridH, View.MeasureSpec.EXACTLY)
            )
            cellGrid.layout(0, 0, wPx, gridH)
            assertEquals("$label: HomeCellGrid width", wPx, cellGrid.measuredWidth)
            assertTrue("$label: HomeCellGrid height positive", cellGrid.measuredHeight > 0)
        }
    }

    @Test
    fun launcherActivity_bootsResumesAndDestroysCleanlyAcrossMultipleOemPhones() {
        val bootMatrix = listOf(
            Triple("Samsung S24 Ultra", "samsung", "w440dp-h960dp-night-xxhdpi"),
            Triple("Xiaomi 14", "Xiaomi", "w393dp-h873dp-notnight-xxhdpi"),
            Triple("Compact Sony 360dp", "Sony", "w360dp-h800dp-night-xhdpi"),
            Triple("Pixel 9 Pro", "Google", "w412dp-h915dp-night-xxhdpi")
        )

        for ((label, oem, qual) in bootMatrix) {
            ReflectionHelpers.setStaticField(Build::class.java, "MANUFACTURER", oem)
            ReflectionHelpers.setStaticField(Build::class.java, "BRAND", oem)
            RuntimeEnvironment.setQualifiers(qual)

            val controller = Robolectric.buildActivity(LauncherActivity::class.java).setup()
            val activity = controller.get()
            assertNotNull("$label: LauncherActivity failed to start", activity)
            val content = activity.findViewById<ViewGroup>(android.R.id.content)
            assertNotNull("$label: LauncherActivity content root missing", content)
            assertTrue("$label: LauncherActivity root should have child views", content.childCount > 0)

            // Exercise pause -> resume -> stop -> destroy cycle cleanly
            controller.pause().resume().pause().stop().destroy()
        }
    }
}
