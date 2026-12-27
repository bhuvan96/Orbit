package com.orbit.launcher

import android.app.Application
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.orbit.launcher.core.BackupCrypto
import com.orbit.launcher.core.BackupPopupWidgetSpec
import com.orbit.launcher.core.DockSearchAction
import com.orbit.launcher.core.DockSearchProvider
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.PopupWidgetBinding
import com.orbit.launcher.core.WidgetProviderBackup
import com.orbit.launcher.onboarding.OnboardingActivity
import com.orbit.launcher.onboarding.OnboardingSessionState
import com.orbit.launcher.settings.StarterPresetId
import com.orbit.launcher.widgets.WidgetBackupRestorer
import com.orbit.launcher.widgets.WidgetStackView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OnboardingAndWidgetBackupTest {

    @Before
    fun setUp() {
        OnboardingSessionState.resetAllForTests()
    }

    @After
    fun tearDown() {
        OnboardingSessionState.resetAllForTests()
    }

    @Test
    fun onboardingSessionStatePreservesStepAcrossDefaultHomeBounceAndWindowExpiry() {
        OnboardingSessionState.beginFresh(
            defaultProvider = DockSearchProvider.ORBIT_PALETTE,
            defaultAction = DockSearchAction.LENS,
            fromSettings = false
        )
        OnboardingSessionState.stepIndex = 2
        OnboardingSessionState.selectedPreset = StarterPresetId.FOCUS_CALM
        OnboardingSessionState.markAwaitingDefaultHomeReturn(nowMs = 1_000L)

        // Narrow window after RoleManager reports grant
        OnboardingSessionState.narrowDefaultHomeReturnWindow(windowMs = 2_500L, nowMs = 5_000L)
        assertTrue(OnboardingSessionState.consumeDefaultHomeReturnPending(nowMs = 6_000L))
        // Single-shot consume clears pending flag
        assertFalse(OnboardingSessionState.consumeDefaultHomeReturnPending(nowMs = 6_100L))
        assertEquals(2, OnboardingSessionState.stepIndex)
        assertEquals(StarterPresetId.FOCUS_CALM, OnboardingSessionState.selectedPreset)

        // Expired window returns false
        OnboardingSessionState.markAwaitingDefaultHomeReturn(nowMs = 10_000L)
        OnboardingSessionState.narrowDefaultHomeReturnWindow(windowMs = 2_000L, nowMs = 10_500L)
        assertFalse(OnboardingSessionState.consumeDefaultHomeReturnPending(nowMs = 15_000L))

        // Reset clears wizard state
        OnboardingSessionState.reset()
        assertFalse(OnboardingSessionState.inProgress)
        assertEquals(0, OnboardingSessionState.stepIndex)
    }

    @Test
    fun onboardingActivityPreservesStep3AcrossRecreateAndNewIntentButResetsOnFreshStart() {
        val controller = Robolectric.buildActivity(OnboardingActivity::class.java).setup()
        val activity = controller.get()
        assertEquals(0, activity.currentStepIndexForTests())

        // Advance Step 1 -> Step 2 -> Step 3
        val nextText = activity.getString(R.string.onboarding_next)
        findVisibleTextView(activity.window.decorView, nextText)!!.performClick()
        assertEquals(1, activity.currentStepIndexForTests())
        findVisibleTextView(activity.window.decorView, nextText)!!.performClick()
        assertEquals(2, activity.currentStepIndexForTests())

        // Save instance state and recreate without EXTRA_FRESH_START (simulates HOME transition)
        val saved = Bundle()
        controller.saveInstanceState(saved).pause().stop().destroy()

        val recreatedController = Robolectric.buildActivity(OnboardingActivity::class.java)
            .create(saved)
            .start()
            .resume()
        val recreated = recreatedController.get()
        assertEquals(2, recreated.currentStepIndexForTests())

        // newIntent without EXTRA_FRESH_START keeps Step 3
        recreatedController.newIntent(Intent(recreated, OnboardingActivity::class.java))
        assertEquals(2, recreated.currentStepIndexForTests())

        // newIntent with EXTRA_FRESH_START resets to Step 1
        recreatedController.newIntent(
            Intent(recreated, OnboardingActivity::class.java).apply {
                putExtra(OnboardingActivity.EXTRA_FRESH_START, true)
                putExtra(OnboardingActivity.EXTRA_FROM_SETTINGS, true)
            }
        )
        assertEquals(0, recreated.currentStepIndexForTests())
    }

    @Test
    fun finishOnboardingWithRestoredBackupPreservesImportedPrefsInsteadOfPreset() {
        val app = ApplicationProvider.getApplicationContext<OrbitApp>()
        app.graph.store.updatePrefs {
            it.copy(gridColumns = 5, gridRows = 4, themedIcons = true, onboardingCompleted = false)
        }
        OnboardingSessionState.beginFresh(
            defaultProvider = DockSearchProvider.GOOGLE,
            defaultAction = DockSearchAction.ASSISTANT,
            fromSettings = true
        )
        OnboardingSessionState.stepIndex = 2
        OnboardingSessionState.selectedPreset = StarterPresetId.COMPACT_ONE_HAND
        OnboardingSessionState.useRestoredBackup = true
        OnboardingSessionState.restoredBackupSummary = "2 screens • 8 items"

        val activity = Robolectric.buildActivity(OnboardingActivity::class.java).setup().get()
        assertEquals(2, activity.currentStepIndexForTests())
        assertTrue(activity.currentUseRestoredBackupForTests())

        val finishBtn = findVisibleTextView(activity.window.decorView, activity.getString(R.string.onboarding_finish))
        assertNotNull(finishBtn)
        finishBtn!!.performClick()

        val finalPrefs = app.graph.store.prefs.value
        assertTrue(finalPrefs.onboardingCompleted)
        assertEquals(5, finalPrefs.gridColumns)
        assertTrue(finalPrefs.themedIcons)
        assertEquals(DockSearchProvider.GOOGLE, finalPrefs.dockSearchProvider)
        assertEquals(DockSearchAction.ASSISTANT, finalPrefs.dockSearchAction)
    }

    @Test
    fun portableWidgetExportAndDecodePreservesProvidersStripsRawIdsAndProtectsPages() {
        val clock = WidgetProviderBackup("com.google.android.deskclock/com.android.alarmclock.AnalogAppWidgetProvider", "Clock", "com.google.android.deskclock")
        val weather = WidgetProviderBackup("com.example.weather/.ForecastWidget", "Weather", "com.example.weather")
        val popupSpec = WidgetProviderBackup("com.example.notes/.QuickNoteWidget", "Notes", "com.example.notes")
        val feedSpec = WidgetProviderBackup("com.example.calendar/.AgendaWidget", "Agenda", "com.example.calendar")

        val resolver: (Int) -> WidgetProviderBackup? = { id ->
            when (id) {
                10 -> clock
                11 -> weather
                20 -> popupSpec
                30 -> feedSpec
                else -> null
            }
        }

        val layout = OrbitLayout(
            pages = listOf(
                HomePage(
                    id = "page_0",
                    items = listOf(
                        com.orbit.launcher.core.WorkspaceItem.App(
                            id = "app_1",
                            key = com.orbit.launcher.core.AppKey("com.example.mail", "com.example.mail.Main", 0L),
                            slot = 0
                        )
                    )
                ),
                HomePage(
                    id = "page_widgets_only",
                    items = emptyList(),
                    widgets = listOf(
                        HomeWidgetItem(
                            id = "stack_1",
                            widgetIds = listOf(10, 11),
                            activeIndex = 1,
                            col = 0,
                            row = 1,
                            colSpan = 4,
                            rowSpan = 2,
                            smartRotateEnabled = false,
                            pendingRestoreProviders = emptyList()
                        )
                    )
                )
            ),
            popupWidgets = mapOf(
                "com.example.notes/.Main@0" to PopupWidgetBinding(
                    appStorageKey = "com.example.notes/.Main@0",
                    appWidgetId = 20,
                    providerComponent = popupSpec.providerComponent,
                    heightDp = 240
                )
            ),
            feedWidgetId = 30
        )

        val plainJson = OrbitBackupManager.encodeBackup(
            prefs = OrbitPrefs(gridColumns = 4, gridRows = 4),
            layout = layout,
            notes = emptyList(),
            widgetProviderResolver = resolver
        )
        val restored = OrbitBackupManager.decodeBackup(plainJson)
        assertNotNull(restored)
        assertTrue(OrbitBackupManager.collectBoundAppWidgetIds(restored!!.layout).isEmpty())
        assertTrue(restored.layout.popupWidgets.isEmpty())
        assertEquals(0, restored.layout.feedWidgetId)

        val widgetPage = restored.layout.effectivePages()[1]
        assertFalse("Widget-only page must not be treated as empty after backup restore", widgetPage.isEmpty)
        assertEquals(2, restored.layout.pruneEmptyPages().effectivePages().size)

        val restoredItem = widgetPage.widgets.single()
        assertTrue(restoredItem.widgetIds.isEmpty())
        assertEquals(1, restoredItem.activeIndex)
        assertEquals(0, restoredItem.col)
        assertEquals(1, restoredItem.row)
        assertEquals(4, restoredItem.colSpan)
        assertEquals(2, restoredItem.rowSpan)
        assertFalse(restoredItem.smartRotateEnabled)
        assertEquals(listOf(clock, weather), restoredItem.pendingRestoreProviders)
        assertEquals(listOf(BackupPopupWidgetSpec("com.example.notes/.Main@0", popupSpec.providerComponent, "Notes", 240)), restored.layout.pendingPopupWidgets)
        assertEquals(feedSpec, restored.layout.pendingFeedWidget)

        // Encrypted backup round-trip also preserves portable widget descriptors
        val pass = "orbit-test-pass".toCharArray()
        val encrypted = OrbitBackupManager.encodeEncryptedBackup(
            prefs = OrbitPrefs(gridColumns = 4, gridRows = 4),
            layout = layout,
            notes = emptyList(),
            passphrase = pass,
            iterations = BackupCrypto.MIN_ITERATIONS,
            widgetProviderResolver = resolver
        )
        val decEnc = OrbitBackupManager.decodeEncryptedBackup(encrypted, pass)
        assertNotNull(decEnc)
        assertEquals(listOf(clock, weather), decEnc!!.layout.effectivePages()[1].widgets.single().pendingRestoreProviders)
        assertEquals(feedSpec, decEnc.layout.pendingFeedWidget)
    }

    @Test
    fun decodeBackupRejectsMalformedProviderComponentsAndApplyRestoredPopsSingleMatch() {
        val raw = """
            {
              "version": 1,
              "exportedAtMs": 1700000000000,
              "prefs": { "gridColumns": 4, "gridRows": 4 },
              "layout": {
                "pages": [{
                  "id": "p0",
                  "widgets": [
                    {
                      "id": "bad_only",
                      "pendingRestoreProviders": [
                        { "providerComponent": "missing-slash" },
                        { "providerComponent": "../evil/Widget" },
                        { "providerComponent": "a/b/c" }
                      ]
                    },
                    {
                      "id": "dup_stack",
                      "pendingRestoreProviders": [
                        { "providerComponent": "com.clock/.Widget", "label": "Clock" },
                        { "providerComponent": "com.clock/com.clock.Widget", "label": "Clock" }
                      ]
                    }
                  ]
                }],
                "pendingFeedWidget": { "providerComponent": "bad component with space" }
              }
            }
        """.trimIndent()

        val decoded = OrbitBackupManager.decodeBackup(raw)
        assertNotNull(decoded)
        val page = decoded!!.layout.effectivePages().single()
        assertEquals(1, page.widgets.size)
        assertEquals("dup_stack", page.widgets.single().id)
        assertNull(decoded.layout.pendingFeedWidget)

        // Applying one restored widget pops only the first matching entry
        val afterOne = page.applyRestoredWidgetToItem(
            widgetItemId = "dup_stack",
            newAppWidgetId = 55,
            restoredProviderComponent = "com.clock/com.clock.Widget",
            cols = 4,
            rows = 4
        )
        val itemAfterOne = afterOne.widgets.single()
        assertEquals(listOf(55), itemAfterOne.widgetIds)
        assertEquals(1, itemAfterOne.pendingRestoreProviders.size)

        // Removing the sole bound widget ID keeps pending placeholder intact
        val (afterRemoveBound, popped) = afterOne.removeWidgetFromItem("dup_stack", 0, 4, 4)
        assertEquals(55, popped)
        assertEquals(1, afterRemoveBound.widgets.size)
        assertTrue(afterRemoveBound.widgets.single().widgetIds.isEmpty())
        assertEquals(1, afterRemoveBound.widgets.single().pendingRestoreProviders.size)
    }

    @Test
    fun widgetStackViewRendersPendingRestorePlaceholderAndHidesItOnBindConfig() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val view = WidgetStackView(app)
        var clicked = false
        view.onRestorePendingWidget = { clicked = true }

        view.bindPendingRestore(
            title = "Calendar",
            subtitle = "Tap to restore",
            iconDrawable = null,
            isErrorState = false
        )
        assertEquals(View.VISIBLE, view.visibility)
        val titleView = findVisibleTextView(view, "Calendar")
        assertNotNull(titleView)
        val subtitleView = findVisibleTextView(view, "Tap to restore")
        assertNotNull(subtitleView)
        (titleView!!.parent.parent as View).performClick()
        assertTrue(clicked)

        // Binding empty live config hides the placeholder
        view.bindConfig(com.orbit.launcher.core.WidgetStackConfig(widgetIds = emptyList()))
        assertEquals(View.GONE, view.visibility)
    }

    @Test
    fun decodeBackupMigratesLegacyPopupWidgetsDropsMalformedAndPrefersPending() {
        val legacyJson = """
            {
              "version": 1,
              "exportedAtMs": 1700000000000,
              "prefs": { "gridColumns": 4, "gridRows": 4 },
              "layout": {
                "popupWidgets": {
                  "com.example.notes/.Main@0": {
                    "appStorageKey": "com.example.notes/.Main@0",
                    "appWidgetId": 42,
                    "providerComponent": "com.example.notes/.LegacyWidget",
                    "heightDp": 260
                  },
                  "com.example.dup/.Main@0": {
                    "appStorageKey": "com.example.dup/.Main@0",
                    "appWidgetId": 43,
                    "providerComponent": "com.example.dup/.OldWidget",
                    "heightDp": 180
                  },
                  "com.example.bad/.Main@0": {
                    "appStorageKey": "com.example.bad/.Main@0",
                    "appWidgetId": 44,
                    "providerComponent": "comp",
                    "heightDp": 220
                  },
                  "com.example.mapkey/.Main@0": {
                    "appStorageKey": "",
                    "appWidgetId": 45,
                    "providerComponent": "com.example.mapkey/.MapKeyWidget",
                    "heightDp": 500
                  }
                },
                "pendingPopupWidgets": [
                  {
                    "appStorageKey": "com.example.dup/.Main@0",
                    "providerComponent": "com.example.dup/.PreferredWidget",
                    "label": "Dup",
                    "heightDp": 300
                  }
                ]
              }
            }
        """.trimIndent()

        val decoded = OrbitBackupManager.decodeBackup(legacyJson)
        assertNotNull(decoded)
        val layout = decoded!!.layout
        assertTrue(layout.popupWidgets.isEmpty())
        assertTrue(OrbitBackupManager.collectBoundAppWidgetIds(layout).isEmpty())
        assertEquals(
            listOf(
                BackupPopupWidgetSpec("com.example.dup/.Main@0", "com.example.dup/.PreferredWidget", "Dup", 300),
                BackupPopupWidgetSpec("com.example.notes/.Main@0", "com.example.notes/.LegacyWidget", "", 260),
                BackupPopupWidgetSpec("com.example.mapkey/.Main@0", "com.example.mapkey/.MapKeyWidget", "", 420)
            ),
            layout.pendingPopupWidgets
        )
    }

    @Test
    fun popupLookupHelpersAndTotalRestorableAndPopupCommitWork() {
        val pendingSpec = BackupPopupWidgetSpec(
            appStorageKey = "com.example.notes/.Main@0",
            providerComponent = "com.example.notes/.QuickNoteWidget",
            label = "Notes",
            heightDp = 285
        )
        val liveBinding = PopupWidgetBinding(
            appStorageKey = "com.example.clock/.Main@0",
            appWidgetId = 12,
            providerComponent = "com.example.clock/.ClockWidget",
            heightDp = 200
        )
        val layout = OrbitLayout(
            popupWidgets = mapOf(liveBinding.appStorageKey to liveBinding),
            pendingPopupWidgets = listOf(pendingSpec)
        )

        assertTrue(layout.hasPopupWidgetOrPending("com.example.notes/.Main@0"))
        assertTrue(layout.hasPopupWidgetOrPending("com.example.clock/.Main@0"))
        assertFalse(layout.hasPopupWidgetOrPending("com.example.other/.Main@0"))
        assertEquals(pendingSpec, layout.pendingPopupWidgetFor("com.example.notes/.Main@0"))
        assertNull(layout.pendingPopupWidgetFor("com.example.clock/.Main@0"))

        val summary = WidgetBackupRestorer.PendingWidgetSummary(
            totalPending = 5,
            installableNeedingBind = 2,
            installableNeedingConfig = 1,
            missingAppCount = 2
        )
        assertEquals(3, summary.totalRestorable)

        val info = AppWidgetProviderInfo().apply {
            provider = ComponentName("com.example.notes", "com.example.notes.QuickNoteWidget")
        }
        val candidate = WidgetBackupRestorer.FirstBindCandidate(
            kind = WidgetBackupRestorer.FirstBindCandidate.Kind.POPUP,
            pageId = null,
            widgetItemId = null,
            appStorageKey = pendingSpec.appStorageKey,
            backup = WidgetProviderBackup(pendingSpec.providerComponent, pendingSpec.label, "com.example.notes"),
            info = info
        )
        val afterCommit = WidgetBackupRestorer.commitSingleRestoredWidget(
            layout = layout,
            candidate = candidate,
            widgetId = 99,
            cols = 4,
            gridRows = 4
        )
        assertTrue(afterCommit.pendingPopupWidgets.isEmpty())
        assertEquals(
            PopupWidgetBinding(
                appStorageKey = pendingSpec.appStorageKey,
                appWidgetId = 99,
                providerComponent = "com.example.notes/com.example.notes.QuickNoteWidget",
                heightDp = 285
            ),
            afterCommit.popupWidgets[pendingSpec.appStorageKey]
        )
        assertEquals(liveBinding, afterCommit.popupWidgets[liveBinding.appStorageKey])
    }

    private fun findVisibleTextView(root: View, target: String): TextView? {
        if (root.visibility != View.VISIBLE) return null
        if (root is TextView && root.text?.toString() == target) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findVisibleTextView(root.getChildAt(i), target)
                if (found != null) return found
            }
        }
        return null
    }
}
