package com.orbit.launcher

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.ContextCompat
import com.orbit.launcher.core.DockSearchAction
import com.orbit.launcher.core.IconShape
import com.orbit.launcher.core.OrbitCapabilities
import com.orbit.launcher.screenshot.ScreenshotHelper
import com.orbit.launcher.smartspace.OrbitNotificationListener
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * Pure JVM-testable and Android system helpers used by SettingsActivity.
 */
internal object SettingsSystemHelper {

    data class PermissionFlags(
        val defaultHome: Boolean,
        val notificationAccess: Boolean,
        val calendar: Boolean,
        val contacts: Boolean,
        val bluetooth: Boolean,
        val accessibility: Boolean,
        val screenshot: Boolean
    )

    fun countGranted(flags: PermissionFlags): Int {
        var count = 0
        if (flags.defaultHome) count++
        if (flags.notificationAccess) count++
        if (flags.calendar) count++
        if (flags.contacts) count++
        if (flags.bluetooth) count++
        if (flags.accessibility) count++
        if (flags.screenshot) count++
        return count
    }

    fun totalPermissionCount(sideloadEnabled: Boolean = OrbitCapabilities.isSideloadEdition): Int =
        if (sideloadEnabled) 7 else 5

    fun countGrantedPermissions(
        context: Context,
        sideloadEnabled: Boolean = OrbitCapabilities.isSideloadEdition
    ): Int = countGranted(
        PermissionFlags(
            defaultHome = isDefaultHome(context),
            notificationAccess = OrbitNotificationListener.isEnabled(context),
            calendar = hasPermission(context, Manifest.permission.READ_CALENDAR),
            contacts = hasPermission(context, Manifest.permission.READ_CONTACTS),
            bluetooth = hasPermission(context, Manifest.permission.BLUETOOTH_CONNECT) &&
                hasPermission(context, Manifest.permission.BLUETOOTH_SCAN),
            accessibility = sideloadEnabled && OrbitAccessibilityService.isEnabled(context),
            screenshot = sideloadEnabled && ScreenshotHelper.hasScreenshotPermissions(context)
        )
    )

    fun readBoundedUtf8(input: InputStream, maxBytes: Int): String? {
        if (maxBytes < 0) return null
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buf, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    fun readBoundedUtf8(context: Context, uri: Uri, maxBytes: Int): String? {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                readBoundedUtf8(input, maxBytes)
            }
        }.getOrNull()
    }

    fun isDefaultHome(context: Context): Boolean {
        val rm = context.getSystemService(RoleManager::class.java)
        return rm?.isRoleHeld(RoleManager.ROLE_HOME) == true
    }

    fun createDefaultHomeRoleIntent(context: Context): Intent? {
        val rm = context.getSystemService(RoleManager::class.java) ?: return null
        if (rm.isRoleAvailable(RoleManager.ROLE_HOME) && !rm.isRoleHeld(RoleManager.ROLE_HOME)) {
            return rm.createRequestRoleIntent(RoleManager.ROLE_HOME)
        }
        return null
    }

    fun hasPermission(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun iconShapeLabel(shape: IconShape): String = when (shape) {
        IconShape.SQUIRCLE -> "Squircle"
        IconShape.CIRCLE -> "Circle"
        IconShape.COOKIE_4 -> "4-Cookie"
        IconShape.COOKIE_7 -> "7-Cookie"
        IconShape.ARCH -> "Arch"
        IconShape.CLOVER -> "Clover"
    }

    fun dockActionLabel(action: DockSearchAction): String = when (action) {
        DockSearchAction.LENS -> "Visual"
        DockSearchAction.ASSISTANT -> "Assistant"
        DockSearchAction.VOICE -> "Voice"
        DockSearchAction.SONG_SEARCH -> "Song"
        DockSearchAction.TRANSLATE -> "Translate"
        DockSearchAction.FLASHLIGHT -> "Light"
        DockSearchAction.QUICK_NOTE -> "Note"
    }

    fun dockActionIconRes(action: DockSearchAction): Int = when (action) {
        DockSearchAction.LENS -> R.drawable.ic_lens
        DockSearchAction.ASSISTANT -> R.drawable.ic_gemini
        DockSearchAction.VOICE -> R.drawable.ic_mic
        DockSearchAction.SONG_SEARCH -> R.drawable.ic_music_note
        DockSearchAction.TRANSLATE -> R.drawable.ic_translate
        DockSearchAction.FLASHLIGHT -> R.drawable.ic_flashlight
        DockSearchAction.QUICK_NOTE -> R.drawable.ic_note
    }
}
