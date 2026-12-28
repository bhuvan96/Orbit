package com.orbit.launcher

import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ApplicationProvider
import androidx.viewpager2.widget.ViewPager2
import com.orbit.launcher.core.HomePage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomeIntentReturnPolicyTest {

    @After
    fun tearDown() {
        val app = ApplicationProvider.getApplicationContext<OrbitApp>()
        app.graph.lastActiveHomePageId = null
    }

    @Test
    fun threeButtonHomeReturnFromAppStaysThenSecondHomeReturnsToPrimary() {
        val policy = HomeIntentReturnPolicy()
        policy.onStart()
        policy.onResume()
        policy.onWindowFocusChanged(true, nowUptimeMs = 1_000L)

        // User launches an app on page 2 -> launcher stops.
        policy.onStop()

        // 3-button Home returns with FLAG_ACTIVITY_BROUGHT_TO_FRONT.
        policy.onStart()
        assertEquals(
            HomeIntentNavigationAction.STAY_ON_CURRENT_PAGE,
            policy.onMainIntent(
                broughtToFront = true,
                dismissedOverlayOrEdit = false,
                nowUptimeMs = 5_000L
            )
        )
        policy.onResume()
        policy.onWindowFocusChanged(true, nowUptimeMs = 5_050L)

        // Immediate second Home press while already on Home returns to primary page.
        assertEquals(
            HomeIntentNavigationAction.RETURN_TO_PRIMARY_PAGE,
            policy.onMainIntent(
                broughtToFront = false,
                dismissedOverlayOrEdit = false,
                nowUptimeMs = 5_200L
            )
        )
    }

    @Test
    fun mainIntentBeforeStartAfterStopStaysOnCurrentPage() {
        val policy = HomeIntentReturnPolicy()
        policy.onStart()
        policy.onResume()
        policy.onStop()

        assertEquals(
            HomeIntentNavigationAction.STAY_ON_CURRENT_PAGE,
            policy.onMainIntent(
                broughtToFront = false,
                dismissedOverlayOrEdit = false,
                nowUptimeMs = 2_000L
            )
        )
        policy.onStart()
        policy.onResume()
        policy.onWindowFocusChanged(true, nowUptimeMs = 2_100L)

        assertEquals(
            HomeIntentNavigationAction.RETURN_TO_PRIMARY_PAGE,
            policy.onMainIntent(
                broughtToFront = false,
                dismissedOverlayOrEdit = false,
                nowUptimeMs = 2_200L
            )
        )
    }

    @Test
    fun gestureNavReturnBeforeFocusIncludingSlowDragStaysThenNextHomeReturns() {
        val policy = HomeIntentReturnPolicy()
        policy.onStart()
        policy.onResume()
        policy.onWindowFocusChanged(true, nowUptimeMs = 1_000L)
        policy.onStop()

        // RecentsAnimation brings launcher to started/resumed state while user drags for 2 seconds.
        policy.onStart()
        policy.onResume()
        assertEquals(
            HomeIntentNavigationAction.STAY_ON_CURRENT_PAGE,
            policy.onMainIntent(
                broughtToFront = false,
                dismissedOverlayOrEdit = false,
                nowUptimeMs = 3_500L
            )
        )

        // Focus settles afterwards; next Home swipe returns to primary page.
        policy.onWindowFocusChanged(true, nowUptimeMs = 3_600L)
        assertEquals(
            HomeIntentNavigationAction.RETURN_TO_PRIMARY_PAGE,
            policy.onMainIntent(
                broughtToFront = false,
                dismissedOverlayOrEdit = false,
                nowUptimeMs = 3_700L
            )
        )
    }

    @Test
    fun gestureNavReturnWithinFocusSettleWindowStaysThenNextHomeReturns() {
        val policy = HomeIntentReturnPolicy()
        policy.onStart()
        policy.onResume()
        policy.onStop()

        policy.onStart()
        policy.onResume()
        policy.onWindowFocusChanged(true, nowUptimeMs = 10_000L)

        // 100ms after focus gained (within 650ms settle window).
        assertEquals(
            HomeIntentNavigationAction.STAY_ON_CURRENT_PAGE,
            policy.onMainIntent(
                broughtToFront = false,
                dismissedOverlayOrEdit = false,
                nowUptimeMs = 10_100L
            )
        )
        // Next Home press returns to primary page.
        assertEquals(
            HomeIntentNavigationAction.RETURN_TO_PRIMARY_PAGE,
            policy.onMainIntent(
                broughtToFront = false,
                dismissedOverlayOrEdit = false,
                nowUptimeMs = 10_200L
            )
        )
    }

    @Test
    fun backButtonReturnThenSettleOrWorkspaceInteractionAllowsHomeToPrimary() {
        val settlePolicy = HomeIntentReturnPolicy()
        settlePolicy.onStart()
        settlePolicy.onResume()
        settlePolicy.onStop()

        // User returns via Back button (no ACTION_MAIN intent), waits > 650ms after focus.
        settlePolicy.onStart()
        settlePolicy.onResume()
        settlePolicy.onWindowFocusChanged(true, nowUptimeMs = 20_000L)
        assertEquals(
            HomeIntentNavigationAction.RETURN_TO_PRIMARY_PAGE,
            settlePolicy.onMainIntent(
                broughtToFront = false,
                dismissedOverlayOrEdit = false,
                nowUptimeMs = 20_700L
            )
        )

        val interactPolicy = HomeIntentReturnPolicy()
        interactPolicy.onStart()
        interactPolicy.onResume()
        interactPolicy.onStop()
        interactPolicy.onStart()
        interactPolicy.onResume()
        interactPolicy.onWindowFocusChanged(true, nowUptimeMs = 30_000L)
        interactPolicy.onUserWorkspaceInteraction()
        assertEquals(
            HomeIntentNavigationAction.RETURN_TO_PRIMARY_PAGE,
            interactPolicy.onMainIntent(
                broughtToFront = false,
                dismissedOverlayOrEdit = false,
                nowUptimeMs = 30_050L
            )
        )
    }

    @Test
    fun translucentExternalActivityWithBroughtToFrontStaysOnCurrentPage() {
        val policy = HomeIntentReturnPolicy()
        policy.onStart()
        policy.onResume()
        policy.onWindowFocusChanged(true, nowUptimeMs = 1_000L)

        // No onStop() for translucent activity, but system delivers FLAG_ACTIVITY_BROUGHT_TO_FRONT.
        assertEquals(
            HomeIntentNavigationAction.STAY_ON_CURRENT_PAGE,
            policy.onMainIntent(
                broughtToFront = true,
                dismissedOverlayOrEdit = false,
                nowUptimeMs = 1_500L
            )
        )
    }

    @Test
    fun alreadyOnHomeWithFocusFlickerReturnsToPrimaryOnFirstSwipe() {
        val policy = HomeIntentReturnPolicy()
        policy.onStart()
        policy.onResume()
        policy.onWindowFocusChanged(true, nowUptimeMs = 1_000L)
        // Brief window focus flicker during gesture nav swipe without stopping activity.
        policy.onWindowFocusChanged(false, nowUptimeMs = 1_400L)

        assertEquals(
            HomeIntentNavigationAction.RETURN_TO_PRIMARY_PAGE,
            policy.onMainIntent(
                broughtToFront = false,
                dismissedOverlayOrEdit = false,
                nowUptimeMs = 1_450L
            )
        )
    }

    @Test
    fun dismissingOverlayOrEditModeStaysOnPageThenSecondHomeReturnsToPrimary() {
        val policy = HomeIntentReturnPolicy()
        policy.onStart()
        policy.onResume()
        policy.onWindowFocusChanged(true, nowUptimeMs = 1_000L)

        assertEquals(
            HomeIntentNavigationAction.STAY_ON_CURRENT_PAGE,
            policy.onMainIntent(
                broughtToFront = false,
                dismissedOverlayOrEdit = true,
                nowUptimeMs = 1_500L
            )
        )
        assertEquals(
            HomeIntentNavigationAction.RETURN_TO_PRIMARY_PAGE,
            policy.onMainIntent(
                broughtToFront = false,
                dismissedOverlayOrEdit = false,
                nowUptimeMs = 1_700L
            )
        )
    }

    @Test
    fun launcherActivityPreservesSecondaryPageAcrossAppReturnsAndProcessWarmRecreation() {
        val app = ApplicationProvider.getApplicationContext<OrbitApp>()
        runBlocking { app.graph.store.awaitLoaded() }
        app.graph.lastActiveHomePageId = null
        app.graph.store.updatePrefs { it.copy(onboardingCompleted = true) }
        app.graph.store.updateLayout(pruneEmpty = false) { layout ->
            layout.withPages(
                listOf(
                    HomePage(id = "page_0"),
                    HomePage(id = "page_1"),
                    HomePage(id = "page_2")
                )
            ).setPrimaryHomePage(0)
        }
        assertEquals(3, app.graph.store.layout.value.effectivePages().size)
        val homeStart = if (app.graph.store.prefs.value.showFeedPage) 1 else 0

        val controller = Robolectric.buildActivity(LauncherActivity::class.java).setup()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val activity = controller.get()
        val pager = findViewPager2(activity.window.decorView)
        assertNotNull("Expected LauncherActivity ViewPager2 in view tree", pager)
        pager!!

        // Switch to Home Screen 2 (index 1).
        pager.setCurrentItem(homeStart + 1, false)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(homeStart + 1, pager.currentItem)
        assertEquals("page_1", app.graph.lastActiveHomePageId)

        // Simulate launching an app on Home Screen 2 and returning via 3-button Home.
        controller.pause().stop()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        controller.restart()
        controller.newIntent(
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_BROUGHT_TO_FRONT)
        )
        controller.resume()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(homeStart + 1, pager.currentItem)

        // Simulate launching an app on Home Screen 2 and returning via Gesture Nav (no BROUGHT_TO_FRONT).
        controller.pause().stop()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        controller.restart().resume()
        controller.newIntent(
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(homeStart + 1, pager.currentItem)

        // Pressing Home while already settled on Home Screen 2 returns to Home Screen 1.
        controller.newIntent(
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(homeStart + 0, pager.currentItem)

        // Switch to Home Screen 3 (index 2), destroy & recreate LauncherActivity in same process.
        pager.setCurrentItem(homeStart + 2, false)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals("page_2", app.graph.lastActiveHomePageId)
        controller.pause().stop().destroy()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val recreatedController = Robolectric.buildActivity(LauncherActivity::class.java).setup()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val recreatedPager = findViewPager2(recreatedController.get().window.decorView)
        assertNotNull(recreatedPager)
        assertEquals(homeStart + 2, recreatedPager!!.currentItem)
        recreatedController.pause().stop().destroy()
    }

    private fun findViewPager2(view: View): ViewPager2? {
        if (view is ViewPager2) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findViewPager2(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }
}
