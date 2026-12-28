package com.orbit.launcher.apps

import com.orbit.launcher.R
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.net.Uri
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import android.view.View
import android.widget.Toast
import com.orbit.launcher.core.OrbitLog
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.core.WorkspaceItem

/**
 * Centralized launch helper with ActivityOptions clip-reveal animations and launch count tracking.
 */
class AppLauncher(
    private val context: Context,
    private val store: OrbitStore,
    private val isAudioConnectedProvider: () -> Boolean = { false }
) {
    private val launcherApps = context.getSystemService(LauncherApps::class.java)
    private val userManager = context.getSystemService(UserManager::class.java)

    fun launch(entry: AppEntry, sourceView: View? = null) {
        val options = sourceView?.let {
            ActivityOptions.makeClipRevealAnimation(it, 0, 0, it.width, it.height).toBundle()
        } ?: PlatformCapabilities.createBalSenderOptionsBundle()
        val launched = OrbitLog.runLogged(TAG, "launch") {
            val user = entry.user ?: Process.myUserHandle()
            launcherApps?.startMainActivity(entry.componentName, user, null, options)
            true
        }.getOrDefault(false)

        if (launched) {
            store.recordLaunch(entry.key, audioConnected = isAudioConnectedProvider())
        } else {
            Toast.makeText(context, "Unable to open ${entry.label}", Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Launches or resumes [entry] from a `TYPE_APPLICATION_OVERLAY` context (Edge Flick / Cmd+Tab),
     * opting into sender-side Background Activity Launch (BAL) options on Android 14–16+.
     */
    fun launchFromOverlay(entry: AppEntry): Boolean {
        val balOptions = PlatformCapabilities.createBalSenderOptionsBundle()
        val myUser = Process.myUserHandle()
        val user = entry.user ?: myUser
        val launched = if (user == myUser) {
            val mainIntent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                component = entry.componentName
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
            val directOk = OrbitLog.runLogged(TAG, "launchFromOverlay.startActivity") {
                context.startActivity(mainIntent, balOptions)
                true
            }.getOrDefault(false)
            if (directOk) {
                true
            } else {
                OrbitLog.runLogged(TAG, "launchFromOverlay.launcherApps") {
                    val la = launcherApps ?: return@runLogged false
                    la.startMainActivity(entry.componentName, user, null, balOptions)
                    true
                }.getOrDefault(false)
            }
        } else {
            OrbitLog.runLogged(TAG, "launchFromOverlay.crossProfile") {
                val la = launcherApps ?: return@runLogged false
                la.startMainActivity(entry.componentName, user, null, balOptions)
                true
            }.getOrDefault(false)
        }
        if (launched) {
            store.recordLaunch(entry.key, audioConnected = isAudioConnectedProvider())
        }
        return launched
    }

    fun recordLaunch(entry: AppEntry) {
        store.recordLaunch(entry.key, audioConnected = isAudioConnectedProvider())
    }

    fun launchPackageShortcut(
        packageName: String,
        shortcutId: String,
        sourceView: View? = null
    ): Boolean {
        val pkg = packageName.trim()
        val id = shortcutId.trim()
        if (pkg.isEmpty() || id.isEmpty()) return false
        val la = launcherApps ?: return false
        val options = sourceView?.let {
            ActivityOptions.makeClipRevealAnimation(it, 0, 0, it.width, it.height).toBundle()
        }
        return OrbitLog.runLogged(TAG, "launchPackageShortcut") {
            la.startShortcut(pkg, id, null, options, Process.myUserHandle())
            true
        }.getOrDefault(false)
    }

    fun launchShortcut(shortcut: ShortcutInfo, sourceView: View? = null) {
        val options = sourceView?.let {
            ActivityOptions.makeClipRevealAnimation(it, 0, 0, it.width, it.height).toBundle()
        }
        OrbitLog.runLogged(TAG, "launchShortcut") {
            launcherApps?.startShortcut(shortcut, null, options)
        }.onFailure {
            Toast.makeText(context, R.string.common_unable_to_open_shortcut, Toast.LENGTH_SHORT).show()
        }
    }

    fun resolveUserHandle(userSerial: Long): UserHandle {
        if (userSerial <= 0L) return Process.myUserHandle()
        return runCatching {
            userManager?.getUserForSerialNumber(userSerial)
        }.getOrNull() ?: Process.myUserHandle()
    }

    fun userSerialFor(user: UserHandle?): Long {
        val target = user ?: Process.myUserHandle()
        return runCatching {
            userManager?.getSerialNumberForUser(target)
        }.getOrNull() ?: 0L
    }

    fun launchPinnedShortcut(shortcut: WorkspaceItem.Shortcut, sourceView: View? = null): Boolean {
        val la = launcherApps ?: return false
        val options = sourceView?.let {
            ActivityOptions.makeClipRevealAnimation(it, 0, 0, it.width, it.height).toBundle()
        }
        val user = resolveUserHandle(shortcut.userSerial)
        val started = OrbitLog.runLogged(TAG, "launchPinnedShortcut") {
            la.startShortcut(shortcut.packageName, shortcut.shortcutId, null, options, user)
            true
        }.getOrDefault(false)
        if (!started) {
            Toast.makeText(context, "Shortcut \"${shortcut.label}\" is unavailable", Toast.LENGTH_SHORT).show()
        }
        return started
    }

    /**
     * Registers [shortcut] as pinned with Android's LauncherApps when Orbit holds shortcut host permission,
     * preserving any already-pinned shortcut IDs for that package.
     */
    fun pinDynamicShortcut(shortcut: ShortcutInfo): Boolean {
        val la = launcherApps ?: return false
        if (!runCatching { la.hasShortcutHostPermission() }.getOrDefault(false)) return false
        return OrbitLog.runLogged(TAG, "pinDynamicShortcut") {
            val existing = la.getShortcuts(
                LauncherApps.ShortcutQuery()
                    .setPackage(shortcut.`package`)
                    .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED),
                shortcut.userHandle
            ).orEmpty().map { it.id }
            val merged = (existing + shortcut.id).distinct()
            la.pinShortcuts(shortcut.`package`, merged, shortcut.userHandle)
            true
        }.getOrDefault(false)
    }

    fun openAppInfo(entry: AppEntry) {
        OrbitLog.runLogged(TAG, "openAppInfo") {
            val user = entry.user ?: Process.myUserHandle()
            launcherApps?.startAppDetailsActivity(entry.componentName, user, null, null)
        }.onFailure {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", entry.key.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            safeStartIntent(intent)
        }
    }

    fun uninstall(entry: AppEntry) {
        val intent = Intent(Intent.ACTION_DELETE).apply {
            data = Uri.fromParts("package", entry.key.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        safeStartIntent(intent)
    }

    fun safeStartIntent(intent: Intent): Boolean {
        return OrbitLog.runLogged(TAG, "safeStartIntent") {
            if (intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK == 0) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent, PlatformCapabilities.createBalSenderOptionsBundle())
            true
        }.getOrDefault(false)
    }

    private companion object {
        const val TAG = "AppLauncher"
    }
}
