package com.orbit.launcher.apps

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.net.Uri
import android.os.Process
import android.provider.Settings
import android.view.View
import android.widget.Toast
import com.orbit.launcher.core.OrbitStore

/**
 * Centralized launch helper with ActivityOptions clip-reveal animations and launch count tracking.
 */
class AppLauncher(
    private val context: Context,
    private val store: OrbitStore
) {
    private val launcherApps = context.getSystemService(LauncherApps::class.java)

    fun launch(entry: AppEntry, sourceView: View? = null) {
        val options = sourceView?.let {
            ActivityOptions.makeClipRevealAnimation(it, 0, 0, it.width, it.height).toBundle()
        }
        val launched = runCatching {
            val user = entry.user ?: Process.myUserHandle()
            launcherApps?.startMainActivity(entry.componentName, user, null, options)
            true
        }.getOrDefault(false)

        if (launched) {
            store.recordLaunch(entry.key)
        } else {
            Toast.makeText(context, "Unable to open ${entry.label}", Toast.LENGTH_SHORT).show()
        }
    }

    fun recordLaunch(entry: AppEntry) {
        store.recordLaunch(entry.key)
    }

    fun launchShortcut(shortcut: ShortcutInfo, sourceView: View? = null) {
        val options = sourceView?.let {
            ActivityOptions.makeClipRevealAnimation(it, 0, 0, it.width, it.height).toBundle()
        }
        runCatching {
            launcherApps?.startShortcut(shortcut, null, options)
        }.onFailure {
            Toast.makeText(context, "Unable to open shortcut", Toast.LENGTH_SHORT).show()
        }
    }

    fun openAppInfo(entry: AppEntry) {
        runCatching {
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
        return runCatching {
            if (intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK == 0) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
