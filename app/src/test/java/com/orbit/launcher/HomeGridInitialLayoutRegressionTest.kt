package com.orbit.launcher

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.SmartspacePosition
import com.orbit.launcher.smartspace.SmartCheckInKind
import com.orbit.launcher.smartspace.SmartCheckInPrompt
import com.orbit.launcher.smartspace.SmartspaceCard
import com.orbit.launcher.ui.dp
import com.orbit.launcher.workspace.HomeCockpitView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomeGridInitialLayoutRegressionTest {

    private val app: Application
        get() = ApplicationProvider.getApplicationContext()

    private fun measureAndLayout(view: View, widthPx: Int, heightPx: Int) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, widthPx, heightPx)
    }

    private fun twoLineCheckInPrompt() = SmartCheckInPrompt(
        id = "unread_24h",
        kind = SmartCheckInKind.STALE_PARKED_CAR,
        confidence = 95,
        promptText = "Unread from example_sender (24h)\n— open?",
        yesContentDesc = "Yes, open",
        noContentDesc = "No, dismiss",
        parkedAtMs = 1_000L
    )

    private fun sampleNotificationCards(): List<SmartspaceCard> = listOf(
        SmartspaceCard.LiveNotificationCard(
            key = "n1",
            packageName = "com.example.mail",
            appLabel = "Outlook",
            title = "Team Sync",
            text = "Shared slides for today",
            extraCount = 4
        ),
        SmartspaceCard.LiveNotificationCard(
            key = "n2",
            packageName = "com.example.chat",
            appLabel = "Chat",
            title = "Alex",
            text = "Ready for lunch?"
        ),
        SmartspaceCard.LiveNotificationCard(
            key = "n3",
            packageName = "com.example.cal",
            appLabel = "Calendar",
            title = "Standup",
            text = "Starts in 10 minutes"
        )
    )

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun smartspaceExpansionDefersCheckInReparentingAndKeepsGridFlush() {
        val density = app.resources.displayMetrics.density
        val widthPx = (412 * density).toInt()
        val heightPx = (915 * density).toInt()
        val topInset = app.dp(52)
        val bottomInset = app.dp(24)
        val bottomReserved = app.dp(256)

        val homeView = HomeCockpitView(app, isPrimaryPage = true)
        val page = HomePage(id = "home_1", items = emptyList())
        val layout = OrbitLayout(pages = listOf(page))
        val prefs = OrbitPrefs(gridColumns = 4, gridRows = 4, smartspacePosition = SmartspacePosition.TOP)

        homeView.applySystemInsets(topInset, bottomReserved, bottomInset, bottomInset + app.dp(152))
        homeView.renderPage(page, layout, AppCatalog(app), IconPipeline(app), prefs, emptyMap())
        homeView.submitSmartspace(emptyList())
        homeView.submitSmartCheckIn(twoLineCheckInPrompt())

        measureAndLayout(homeView, widthPx, heightPx)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        measureAndLayout(homeView, widthPx, heightPx)

        assertTrue(
            "SmartCheckIn strip should start inline inside contentCol when Smartspace is date-only",
            homeView.contentColChildIndexOfCheckInForTests() >= 0
        )

        // Expand Smartspace with 3 notification cards (pill + dots row).
        homeView.submitSmartspace(sampleNotificationCards())
        measureAndLayout(homeView, widthPx, heightPx)

        // Mid-layout reparenting must never occur synchronously during layout pass.
        assertTrue(
            "SmartCheckIn strip must not be removed from contentCol synchronously during layout",
            homeView.contentColChildIndexOfCheckInForTests() >= 0
        )

        // Drain deferred post-layout resync and run the subsequent layout pass.
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        measureAndLayout(homeView, widthPx, heightPx)

        val (gridTop, gridBottom) = homeView.unifiedGridBoundsInHostForTests()
        val expectedBottom = heightPx - bottomReserved
        assertTrue(
            "unifiedGrid bottom ($gridBottom) should sit flush with height - bottomReserved ($expectedBottom)",
            kotlin.math.abs(gridBottom - expectedBottom) <= 2
        )

        val (_, checkInBottom) = homeView.smartCheckInBoundsInHostForTests()
        assertTrue(
            "unifiedGrid top ($gridTop) must not collide under SmartCheckIn strip bottom ($checkInBottom)",
            gridTop >= checkInBottom - app.dp(4)
        )
        assertTrue(
            "contentCol spacer should remain non-negative",
            homeView.spacerHeightForTests() >= 0
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun smartspaceExpansionResizesFiveRowGridCellHeightWithoutOverflow() {
        val density = app.resources.displayMetrics.density
        val widthPx = (412 * density).toInt()
        val heightPx = (915 * density).toInt()
        val topInset = app.dp(52)
        val bottomInset = app.dp(24)
        val bottomReserved = app.dp(256)

        val homeView = HomeCockpitView(app, isPrimaryPage = true)
        val page = HomePage(id = "home_5r", items = emptyList())
        val layout = OrbitLayout(pages = listOf(page))
        val prefs = OrbitPrefs(gridColumns = 4, gridRows = 5, smartspacePosition = SmartspacePosition.TOP)

        homeView.applySystemInsets(topInset, bottomReserved, bottomInset, bottomInset + app.dp(152))
        homeView.renderPage(page, layout, AppCatalog(app), IconPipeline(app), prefs, emptyMap())
        homeView.submitSmartspace(emptyList())

        measureAndLayout(homeView, widthPx, heightPx)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        measureAndLayout(homeView, widthPx, heightPx)
        val initialCellH = homeView.unifiedGridCellHeightForTests()

        homeView.submitSmartspace(sampleNotificationCards())
        measureAndLayout(homeView, widthPx, heightPx)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        measureAndLayout(homeView, widthPx, heightPx)

        val expandedCellH = homeView.unifiedGridCellHeightForTests()
        val (_, gridBottom) = homeView.unifiedGridBoundsInHostForTests()
        val expectedBottom = heightPx - bottomReserved

        assertTrue(
            "5-row grid cell height should shrink after Smartspace expands (initial=$initialCellH, expanded=$expandedCellH)",
            expandedCellH < initialCellH
        )
        assertTrue(
            "5-row grid bottom ($gridBottom) must not overflow past height - bottomReserved ($expectedBottom)",
            gridBottom <= expectedBottom + 2
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun firstApplySystemInsetsMatchingDefaultsStillAppliesPadding() {
        val homeView = HomeCockpitView(app, isPrimaryPage = true)
        homeView.applySystemInsets(0, app.dp(184), 0, 0)
        assertEquals(app.dp(184), homeView.contentColPaddingBottomForTests())
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun detachCancelsPendingPostLayoutResyncCleanly() {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        val root = FrameLayout(activity)
        activity.setContentView(root)

        val homeView = HomeCockpitView(activity, isPrimaryPage = true)
        root.addView(
            homeView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        val density = activity.resources.displayMetrics.density
        val widthPx = (412 * density).toInt()
        val heightPx = (915 * density).toInt()
        val page = HomePage(id = "home_detach", items = emptyList())
        val layout = OrbitLayout(pages = listOf(page))
        val prefs = OrbitPrefs(gridColumns = 4, gridRows = 4, smartspacePosition = SmartspacePosition.TOP)

        homeView.applySystemInsets(activity.dp(48), activity.dp(240), activity.dp(24), activity.dp(176))
        homeView.renderPage(page, layout, AppCatalog(activity), IconPipeline(activity), prefs, emptyMap())
        measureAndLayout(root, widthPx, heightPx)

        // Trigger a Smartspace height change to schedule the deferred post-layout resync.
        homeView.submitSmartspace(sampleNotificationCards())
        measureAndLayout(root, widthPx, heightPx)
        assertTrue(homeView.isPostLayoutResyncPendingForTests())

        // Detach before the looper drains; pending resync must be canceled cleanly.
        root.removeView(homeView)
        assertFalse(homeView.isPostLayoutResyncPendingForTests())
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }
}
