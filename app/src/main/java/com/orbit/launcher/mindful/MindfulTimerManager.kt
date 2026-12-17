package com.orbit.launcher.mindful

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.orbit.launcher.LauncherActivity
import com.orbit.launcher.OrbitAccessibilityService
import com.orbit.launcher.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class MindfulTimerSession(
    val packageName: String,
    val appLabel: String,
    val durationMinutes: Int,
    val startedAtMs: Long,
    val expiresAtMs: Long
) {
    fun remainingMs(nowMs: Long): Long = (expiresAtMs - nowMs).coerceAtLeast(0L)
}

data class MindfulExpiredAlert(
    val packageName: String,
    val appLabel: String,
    val durationMinutes: Int,
    val expiredAtMs: Long
)

object MindfulTimerPolicy {
    /**
     * When Orbit Accessibility is active and knows the foreground package, only alert if the user
     * is still inside the timed app. If Accessibility is off (foreground unknown), always alert so
     * the Heads-Up Notification reliably fires.
     */
    fun shouldTriggerAlert(
        sessionPackage: String,
        foregroundPackage: String?,
        accessibilityEnabled: Boolean
    ): Boolean {
        if (!accessibilityEnabled || foregroundPackage.isNullOrBlank()) return true
        return foregroundPackage == sessionPackage
    }
}

/**
 * Manages real scheduled Mindful Pause grace timers ("Open 5m" / "Open 15m"):
 * - Schedules an AlarmManager wakeup + in-process handler timer (zero extra permissions).
 * - Exposes active session StateFlow for live Smartspace countdown.
 * - On expiration, posts a High-Priority Heads-Up Notification (Go Home / +5m) and optionally
 *   auto-returns Home with a Mindful "Time's Up" sheet when enabled in Settings.
 */
class MindfulTimerManager(
    context: Context,
    private val autoReturnHomeProvider: () -> Boolean
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _activeSession = MutableStateFlow<MindfulTimerSession?>(loadPersistedSession())
    val activeSession: StateFlow<MindfulTimerSession?> = _activeSession.asStateFlow()

    private val _pendingExpiredAlert = MutableStateFlow<MindfulExpiredAlert?>(null)
    val pendingExpiredAlert: StateFlow<MindfulExpiredAlert?> = _pendingExpiredAlert.asStateFlow()

    private var inProcessExpiryRunnable: Runnable? = null

    init {
        val existing = _activeSession.value
        val now = System.currentTimeMillis()
        if (existing != null) {
            if (existing.expiresAtMs <= now) {
                clearPersistedSession()
                _activeSession.value = null
            } else {
                scheduleInProcessBackup(existing)
            }
        }
    }

    fun hasActiveGraceFor(packageName: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val cur = _activeSession.value ?: return false
        return cur.packageName == packageName && cur.expiresAtMs > nowMs
    }

    fun startSession(
        packageName: String,
        appLabel: String,
        durationMinutes: Int,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (durationMinutes <= 0) return
        cancelScheduledAlarm()
        cancelNotification()

        val durationMs = durationMinutes * 60_000L
        val session = MindfulTimerSession(
            packageName = packageName,
            appLabel = appLabel.ifBlank { packageName },
            durationMinutes = durationMinutes,
            startedAtMs = nowMs,
            expiresAtMs = nowMs + durationMs
        )
        _activeSession.value = session
        _pendingExpiredAlert.value = null
        persistSession(session)
        scheduleAlarm(session, durationMs)
        scheduleInProcessBackup(session)
    }

    fun cancelSession(packageName: String? = null) {
        val cur = _activeSession.value
        if (packageName != null && cur != null && cur.packageName != packageName) return
        cancelScheduledAlarm()
        cancelInProcessBackup()
        cancelNotification()
        clearPersistedSession()
        _activeSession.value = null
    }

    fun consumeExpiredAlert(): MindfulExpiredAlert? {
        val alert = _pendingExpiredAlert.value
        _pendingExpiredAlert.value = null
        return alert
    }

    fun onAlarmFired(packageName: String, appLabel: String, durationMinutes: Int) {
        cancelInProcessBackup()
        val cur = _activeSession.value
        // Ignore stale alarms if user already cancelled or extended to a later expiry
        val now = System.currentTimeMillis()
        if (cur != null && cur.packageName == packageName && cur.expiresAtMs > now + 2_000L) {
            return
        }
        // If session was already cancelled/cleared before firing, don't fire a phantom alert
        if (cur == null && prefs.getString(KEY_PKG, null) != packageName) {
            return
        }

        clearPersistedSession()
        _activeSession.value = null

        val accEnabled = OrbitAccessibilityService.isEnabled(appContext)
        val fgPkg = OrbitAccessibilityService.currentForegroundPackage()
        if (!MindfulTimerPolicy.shouldTriggerAlert(packageName, fgPkg, accEnabled)) {
            return
        }

        postExpiredHeadsUpNotification(packageName, appLabel, durationMinutes)

        if (autoReturnHomeProvider() && accEnabled) {
            _pendingExpiredAlert.value = MindfulExpiredAlert(
                packageName = packageName,
                appLabel = appLabel,
                durationMinutes = durationMinutes,
                expiredAtMs = now
            )
            mainHandler.post {
                val wentHome = OrbitAccessibilityService.goHome()
                if (!wentHome) {
                    launchHomeIntent()
                }
            }
        }
    }

    fun navigateHome() {
        cancelNotification()
        mainHandler.post {
            if (!OrbitAccessibilityService.goHome()) {
                launchHomeIntent()
            }
        }
    }

    private fun launchHomeIntent() {
        runCatching {
            val home = Intent(appContext, LauncherActivity::class.java).apply {
                action = Intent.ACTION_MAIN
                addCategory(Intent.CATEGORY_HOME)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            appContext.startActivity(home)
        }
    }

    private fun scheduleAlarm(session: MindfulTimerSession, delayMs: Long) {
        val am = appContext.getSystemService(AlarmManager::class.java) ?: return
        val pi = buildAlarmPendingIntent(session.packageName, session.appLabel, session.durationMinutes)
        val triggerAtElapsed = SystemClock.elapsedRealtime() + delayMs
        runCatching {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAtElapsed, pi)
        }
    }

    private fun scheduleInProcessBackup(session: MindfulTimerSession) {
        cancelInProcessBackup()
        val delayMs = (session.expiresAtMs - System.currentTimeMillis()).coerceAtLeast(250L)
        val runnable = Runnable {
            onAlarmFired(session.packageName, session.appLabel, session.durationMinutes)
        }
        inProcessExpiryRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun cancelInProcessBackup() {
        inProcessExpiryRunnable?.let { mainHandler.removeCallbacks(it) }
        inProcessExpiryRunnable = null
    }

    private fun cancelScheduledAlarm() {
        val am = appContext.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            appContext,
            REQ_EXPIRED_ALARM,
            Intent(appContext, MindfulTimerReceiver::class.java).apply {
                action = MindfulTimerReceiver.ACTION_MINDFUL_EXPIRED
            },
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) {
            runCatching { am.cancel(pi) }
            pi.cancel()
        }
    }

    private fun buildAlarmPendingIntent(
        packageName: String,
        appLabel: String,
        durationMinutes: Int
    ): PendingIntent {
        val intent = Intent(appContext, MindfulTimerReceiver::class.java).apply {
            action = MindfulTimerReceiver.ACTION_MINDFUL_EXPIRED
            putExtra(EXTRA_PACKAGE, packageName)
            putExtra(EXTRA_LABEL, appLabel)
            putExtra(EXTRA_MINUTES, durationMinutes)
        }
        return PendingIntent.getBroadcast(
            appContext,
            REQ_EXPIRED_ALARM,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun postExpiredHeadsUpNotification(
        packageName: String,
        appLabel: String,
        durationMinutes: Int
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
        ensureNotificationChannel(nm)

        val goHomeIntent = Intent(appContext, MindfulTimerReceiver::class.java).apply {
            action = MindfulTimerReceiver.ACTION_MINDFUL_GO_HOME
            putExtra(EXTRA_PACKAGE, packageName)
        }
        val goHomePi = PendingIntent.getBroadcast(
            appContext,
            REQ_GO_HOME,
            goHomeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val extendIntent = Intent(appContext, MindfulTimerReceiver::class.java).apply {
            action = MindfulTimerReceiver.ACTION_MINDFUL_EXTEND_5M
            putExtra(EXTRA_PACKAGE, packageName)
            putExtra(EXTRA_LABEL, appLabel)
        }
        val extendPi = PendingIntent.getBroadcast(
            appContext,
            REQ_EXTEND_5M,
            extendIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val contentIntent = Intent(appContext, LauncherActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_HOME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val contentPi = PendingIntent.getActivity(
            appContext,
            REQ_CONTENT_HOME,
            contentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_timer)
            .setContentTitle("${durationMinutes} min up in $appLabel")
            .setContentText("Take a breath — ready to head back to Orbit?")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setDefaults(NotificationCompat.DEFAULT_VIBRATE or NotificationCompat.DEFAULT_SOUND)
            .setContentIntent(contentPi)
            .addAction(0, "Go Home", goHomePi)
            .addAction(0, "+5 min", extendPi)
            .build()

        runCatching { nm.notify(NOTIFICATION_ID, notification) }
    }

    fun cancelNotification() {
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.cancel(NOTIFICATION_ID) }
    }

    private fun ensureNotificationChannel(nm: NotificationManager) {
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Mindful Pause Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Heads-up reminders when your Mindful Pause timer finishes"
            enableVibration(true)
        }
        nm.createNotificationChannel(channel)
    }

    private fun persistSession(session: MindfulTimerSession) {
        prefs.edit()
            .putString(KEY_PKG, session.packageName)
            .putString(KEY_LABEL, session.appLabel)
            .putInt(KEY_MINUTES, session.durationMinutes)
            .putLong(KEY_STARTED, session.startedAtMs)
            .putLong(KEY_EXPIRES, session.expiresAtMs)
            .apply()
    }

    private fun clearPersistedSession() {
        prefs.edit().clear().apply()
    }

    private fun loadPersistedSession(): MindfulTimerSession? {
        val pkg = prefs.getString(KEY_PKG, null) ?: return null
        val label = prefs.getString(KEY_LABEL, pkg) ?: pkg
        val mins = prefs.getInt(KEY_MINUTES, 0)
        val started = prefs.getLong(KEY_STARTED, 0L)
        val expires = prefs.getLong(KEY_EXPIRES, 0L)
        if (mins <= 0 || expires <= 0L) return null
        return MindfulTimerSession(pkg, label, mins, started, expires)
    }

    companion object {
        private const val PREFS_NAME = "orbit_mindful_timer"
        private const val KEY_PKG = "pkg"
        private const val KEY_LABEL = "label"
        private const val KEY_MINUTES = "mins"
        private const val KEY_STARTED = "started"
        private const val KEY_EXPIRES = "expires"

        const val CHANNEL_ID = "orbit_mindful_alerts"
        const val NOTIFICATION_ID = 4801
        private const val REQ_EXPIRED_ALARM = 4810
        private const val REQ_GO_HOME = 4811
        private const val REQ_EXTEND_5M = 4812
        private const val REQ_CONTENT_HOME = 4813

        const val EXTRA_PACKAGE = "extra_pkg"
        const val EXTRA_LABEL = "extra_label"
        const val EXTRA_MINUTES = "extra_minutes"
    }
}
