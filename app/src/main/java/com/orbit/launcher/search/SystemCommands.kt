package com.orbit.launcher.search

import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import com.orbit.launcher.OrbitAccessibilityService
import com.orbit.launcher.SettingsActivity
import com.orbit.launcher.smartspace.AudioOutputController
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class SystemCommandSpec(
    val id: String,
    val title: String,
    val subtitle: String,
    val keywords: List<String>
)

object SystemCommands {

    private val torchStateByCamera = ConcurrentHashMap<String, Boolean>()
    private val torchCallbackRegistered = AtomicBoolean(false)
    private val wordSplitRegex = Regex("[^a-z0-9]+")

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            torchStateByCamera[cameraId] = enabled
        }

        override fun onTorchModeUnavailable(cameraId: String) {
            torchStateByCamera[cameraId] = false
        }
    }

    fun ensureTorchObserver(context: Context) {
        if (!torchCallbackRegistered.compareAndSet(false, true)) return
        val appCtx = context.applicationContext ?: context
        val cm = appCtx.getSystemService(CameraManager::class.java)
        if (cm == null) {
            torchCallbackRegistered.set(false)
            return
        }
        runCatching {
            cm.registerTorchCallback(torchCallback, Handler(Looper.getMainLooper()))
        }.onFailure {
            torchCallbackRegistered.set(false)
        }
    }

    private fun matchesPrefixOrWordStart(text: String, q: String): Boolean {
        val lower = text.lowercase()
        if (lower.startsWith(q)) return true
        return lower.split(wordSplitRegex).any { it.startsWith(q) }
    }

    private val commands = listOf(
        SystemCommandSpec("flashlight", "Toggle Flashlight", "Instant torch on/off", listOf("flashlight", "torch", "light")),
        SystemCommandSpec("wifi", "Wi-Fi Settings", "System internet & networks", listOf("wifi", "wi-fi", "internet", "network")),
        SystemCommandSpec("bluetooth", "Bluetooth Settings", "Pair & manage devices", listOf("bt", "bluetooth", "earbuds", "audio")),
        SystemCommandSpec("audio_output", "Play Media To", "Switch between Phone, Bluetooth speakers & Watch", listOf("audio", "output", "speaker", "music", "cast", "play", "watch", "home", "headphones", "switch")),
        SystemCommandSpec("dnd", "Do Not Disturb", "Notifications & focus modes", listOf("dnd", "do not disturb", "silent", "focus")),
        SystemCommandSpec("battery", "Battery & Usage", "Phone battery stats & saver", listOf("battery", "power", "saver", "charge")),
        SystemCommandSpec("display", "Display & Brightness", "Refresh rate, colors, dark theme", listOf("display", "brightness", "screen", "dark")),
        SystemCommandSpec("dns", "Private DNS & Network", "DNS & advanced connectivity", listOf("dns", "private dns", "vpn", "hotspot")),
        SystemCommandSpec("sound", "Sound & Vibration", "Volume, haptics & ringtones", listOf("sound", "volume", "vibration", "audio")),
        SystemCommandSpec("storage", "Storage", "Manage device storage", listOf("storage", "space", "disk")),
        SystemCommandSpec("apps", "Apps & Defaults", "Permissions & default apps", listOf("apps", "defaults", "permissions")),
        SystemCommandSpec("wallpaper", "Wallpaper & Style", "Material You colors & wallpaper", listOf("wallpaper", "style", "monet", "theme")),
        SystemCommandSpec("lock", "Lock Screen", "Accessibility biometric-safe lock", listOf("lock", "sleep", "screen off")),
        SystemCommandSpec("expand_shade", "Notification Shade", "Pull down system notifications", listOf("shade", "notifications", "pull down")),
        SystemCommandSpec("quick_settings", "Quick Settings", "Expand system Quick Settings tiles", listOf("quick settings", "qs", "tiles")),
        SystemCommandSpec("recents", "Recent Apps", "Open system app switcher", listOf("recents", "overview", "switcher")),
        SystemCommandSpec("screenshot", "Take Screenshot", "Capture screen via Orbit Accessibility", listOf("screenshot", "capture", "snap")),
        SystemCommandSpec("focus_all", "Focus Mode: All", "Show all app badges & personal/work notifications", listOf("focus", "mode", "all")),
        SystemCommandSpec("focus_work", "Focus Mode: Work", "Suppress mindful/distracting app badges", listOf("focus", "mode", "work")),
        SystemCommandSpec("focus_personal", "Focus Mode: Personal", "Hide work profile badges", listOf("focus", "mode", "personal")),
        SystemCommandSpec("focus_evening", "Focus Mode: Evening", "Hide work badges for calm evening focus", listOf("focus", "mode", "evening", "night")),
        SystemCommandSpec("open_backup", "Backup & Restore", "Export or restore .orbit.json layout", listOf("backup", "restore", "export", "import")),
        SystemCommandSpec("orbit_settings", "Orbit Settings", "Customize Orbit Cockpit & permissions", listOf("orbit", "settings", "launcher", "customize"))
    )

    fun match(query: String): List<SearchResult.SystemCommand> {
        val q = query.trim().lowercase()
        if (q.length < 2) return emptyList()
        val accAvailable = com.orbit.launcher.core.OrbitCapabilities.canUseAccessibility
        return commands.asSequence()
            .filter { spec ->
                accAvailable || spec.id !in ACCESSIBILITY_COMMAND_IDS
            }
            .filter { spec ->
                matchesPrefixOrWordStart(spec.title, q) ||
                    spec.keywords.any { matchesPrefixOrWordStart(it, q) }
            }
            .take(3)
            .map { SearchResult.SystemCommand("cmd_${it.id}", it.title, it.subtitle, it.id) }
            .toList()
    }

    fun execute(context: Context, commandId: String) {
        when (commandId) {
            "flashlight" -> toggleFlashlight(context)
            "lock" -> {
                if (!com.orbit.launcher.core.OrbitCapabilities.canUseAccessibility ||
                    !OrbitAccessibilityService.lockScreen()
                ) {
                    promptAccessibility(context, "Enable Orbit Accessibility to lock screen")
                }
            }
            "expand_shade" -> {
                if (!com.orbit.launcher.core.OrbitCapabilities.canUseAccessibility ||
                    !OrbitAccessibilityService.expandNotifications()
                ) {
                    promptAccessibility(context, "Enable Orbit Accessibility to expand notifications")
                }
            }
            "quick_settings" -> {
                if (!com.orbit.launcher.core.OrbitCapabilities.canUseAccessibility ||
                    !OrbitAccessibilityService.expandQuickSettings()
                ) {
                    promptAccessibility(context, "Enable Orbit Accessibility to open Quick Settings")
                }
            }
            "recents" -> {
                if (!com.orbit.launcher.core.OrbitCapabilities.canUseAccessibility ||
                    !OrbitAccessibilityService.openRecents()
                ) {
                    promptAccessibility(context, "Enable Orbit Accessibility to open Recents")
                }
            }
            "screenshot" -> {
                if (!com.orbit.launcher.core.OrbitCapabilities.canUseAccessibility ||
                    !OrbitAccessibilityService.takeScreenshot()
                ) {
                    promptAccessibility(context, "Enable Orbit Accessibility to take screenshots")
                }
            }
            "open_backup" -> {
                context.startActivity(
                    Intent(context, SettingsActivity::class.java)
                        .putExtra(SettingsActivity.EXTRA_INITIAL_PAGE, "backup")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            "orbit_settings" -> {
                context.startActivity(Intent(context, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            "wifi" -> launchSettings(context, Settings.ACTION_WIFI_SETTINGS)
            "bluetooth" -> launchSettings(context, Settings.ACTION_BLUETOOTH_SETTINGS)
            "audio_output" -> AudioOutputController.openSystemOutputSwitcher(context)
            "dnd" -> launchSettings(context, Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
            "battery" -> launchSettings(context, Intent.ACTION_POWER_USAGE_SUMMARY)
            "display" -> launchSettings(context, Settings.ACTION_DISPLAY_SETTINGS)
            "dns" -> launchSettings(context, Settings.ACTION_WIRELESS_SETTINGS)
            "sound" -> launchSettings(context, Settings.ACTION_SOUND_SETTINGS)
            "storage" -> launchSettings(context, Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
            "apps" -> launchSettings(context, Settings.ACTION_APPLICATION_SETTINGS)
            "wallpaper" -> launchSettings(context, Intent.ACTION_SET_WALLPAPER)
        }
    }

    private val ACCESSIBILITY_COMMAND_IDS = setOf("lock", "expand_shade", "quick_settings", "recents", "screenshot")

    private fun promptAccessibility(context: Context, message: String) {
        if (!com.orbit.launcher.core.OrbitCapabilities.canUseAccessibility) {
            Toast.makeText(context, "Unavailable in this edition", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        launchSettings(context, Settings.ACTION_ACCESSIBILITY_SETTINGS)
    }

    private fun toggleFlashlight(context: Context) {
        ensureTorchObserver(context)
        val cm = context.getSystemService(CameraManager::class.java) ?: return
        runCatching {
            val backCamera = cm.cameraIdList.firstOrNull { id ->
                val chars = cm.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: cm.cameraIdList.firstOrNull() ?: return
            val nextState = !(torchStateByCamera[backCamera] ?: false)
            cm.setTorchMode(backCamera, nextState)
            torchStateByCamera[backCamera] = nextState
            Toast.makeText(context, if (nextState) "Flashlight on" else "Flashlight off", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(context, "Flashlight unavailable", Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchSettings(context: Context, action: String) {
        runCatching {
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
}
