package com.orbit.launcher.core

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Build

/**
 * Safely launches notification PendingIntents on Android 14–17 (where background activity
 * starts require explicit opt-in) and falls back to launching the source app package if
 * the PendingIntent is null, canceled, or blocked.
 */
object PendingIntentHelper {

    fun sendOrLaunchPackage(
        context: Context,
        pendingIntent: PendingIntent?,
        packageName: String?
    ): Boolean {
        if (pendingIntent != null) {
            val sent = runCatching {
                val options = ActivityOptions.makeBasic()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    options.setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                    )
                }
                pendingIntent.send(context, 0, null, null, null, null, options.toBundle())
                true
            }.getOrDefault(false)
            if (sent) return true
        }

        val pkg = packageName?.takeIf { it.isNotBlank() } ?: return false
        val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching {
                context.startActivity(launchIntent)
                true
            }.getOrDefault(false)
        }

        val la = context.getSystemService(LauncherApps::class.java) ?: return false
        for (profile in runCatching { la.profiles }.getOrDefault(emptyList())) {
            val activity = runCatching { la.getActivityList(pkg, profile).firstOrNull() }.getOrNull() ?: continue
            val launched = runCatching {
                la.startMainActivity(activity.componentName, profile, null, null)
                true
            }.getOrDefault(false)
            if (launched) return true
        }
        return false
    }
}
