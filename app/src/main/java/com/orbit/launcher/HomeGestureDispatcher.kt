package com.orbit.launcher

import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.HomeGestureAction
import com.orbit.launcher.core.HomeGestureResolver
import com.orbit.launcher.core.HomeGestureSlot
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.search.GoogleSearchHelper
import com.orbit.launcher.search.SystemCommands

/**
 * Unified dispatcher mapping any configured [HomeGestureSlot] to its resolved [HomeGestureAction].
 */
internal class HomeGestureDispatcher(
    private val context: Context,
    private val prefsProvider: () -> OrbitPrefs,
    private val onOpenDrawer: () -> Unit,
    private val onOpenCommandPalette: () -> Unit,
    private val onToggleEditMode: () -> Unit,
    private val onCycleFocusMode: () -> Unit,
    private val onOpenSettings: () -> Unit,
    private val onOpenAudioOutput: () -> Unit,
    private val onOpenPrivateVault: () -> Unit = {},
    private val onOpenAppByKey: (AppKey) -> Boolean
) {

    fun dispatch(slot: HomeGestureSlot) {
        val prefs = prefsProvider()
        val action = HomeGestureResolver.resolve(prefs, slot)
        when (action) {
            HomeGestureAction.NONE -> Unit
            HomeGestureAction.APP_DRAWER -> onOpenDrawer()
            HomeGestureAction.COMMAND_PALETTE -> onOpenCommandPalette()
            HomeGestureAction.NOTIFICATION_SHADE -> {
                val expandedByReflect = runCatching {
                    val sbs = context.getSystemService("statusbar")
                    val cls = Class.forName("android.app.StatusBarManager")
                    cls.getMethod("expandNotificationsPanel").invoke(sbs)
                    true
                }.getOrDefault(false)
                if (!expandedByReflect &&
                    (!com.orbit.launcher.core.OrbitCapabilities.canUseAccessibility ||
                        !OrbitAccessibilityService.expandNotifications())
                ) {
                    promptAccessibility("Enable Orbit Accessibility to pull down notifications")
                }
            }
            HomeGestureAction.QUICK_SETTINGS -> {
                if (!com.orbit.launcher.core.OrbitCapabilities.canUseAccessibility ||
                    !OrbitAccessibilityService.expandQuickSettings()
                ) {
                    promptAccessibility("Enable Orbit Accessibility to open Quick Settings")
                }
            }
            HomeGestureAction.LOCK_SCREEN -> {
                if (!com.orbit.launcher.core.OrbitCapabilities.canUseAccessibility ||
                    !OrbitAccessibilityService.lockScreen()
                ) {
                    promptAccessibility("Enable Orbit Accessibility to lock screen")
                }
            }
            HomeGestureAction.RECENT_APPS -> {
                if (!com.orbit.launcher.core.OrbitCapabilities.canUseAccessibility ||
                    !OrbitAccessibilityService.openRecents()
                ) {
                    promptAccessibility("Enable Orbit Accessibility to open Recents")
                }
            }
            HomeGestureAction.TAKE_SCREENSHOT -> {
                if (!com.orbit.launcher.core.OrbitCapabilities.canUseAccessibility ||
                    !OrbitAccessibilityService.takeScreenshot()
                ) {
                    promptAccessibility("Enable Orbit Accessibility to take screenshots")
                }
            }
            HomeGestureAction.TOGGLE_FLASHLIGHT -> SystemCommands.execute(context, "flashlight")
            HomeGestureAction.AUDIO_OUTPUT -> onOpenAudioOutput()
            HomeGestureAction.VOICE_SEARCH -> GoogleSearchHelper.openVoiceSearch(context)
            HomeGestureAction.GOOGLE_LENS -> GoogleSearchHelper.openGoogleLens(context)
            HomeGestureAction.EDIT_MODE -> onToggleEditMode()
            HomeGestureAction.CYCLE_FOCUS_MODE -> onCycleFocusMode()
            HomeGestureAction.ORBIT_SETTINGS -> onOpenSettings()
            HomeGestureAction.OPEN_PRIVATE_VAULT -> onOpenPrivateVault()
            HomeGestureAction.OPEN_APP -> {
                val targetKey = HomeGestureResolver.appTargetKey(prefs, slot)
                if (targetKey == null || !onOpenAppByKey(targetKey)) {
                    Toast.makeText(
                        context,
                        "Assign an app to ${slot.displayName} in Orbit Settings",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun promptAccessibility(message: String) {
        if (!com.orbit.launcher.core.OrbitCapabilities.canUseAccessibility) {
            Toast.makeText(context, "Gesture requires full edition accessibility support", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
