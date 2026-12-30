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
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.orbit.launcher.LauncherActivity
import com.orbit.launcher.OrbitAccessibilityService
import com.orbit.launcher.R
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.keepactive.KeepActiveRegistry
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

enum class MindfulExpiryPresentation {
    BLUR_OVERLAY,
    AUTO_RETURN_HOME,
    FALLBACK_NOTIFICATION
}

object MindfulTimerPolicy {
    /**
     * Window during which a persisted session that just expired is retained on cold-start
     * so a waking AlarmManager BroadcastReceiver can still validate and fire the alert.
     */
    const val COLD_START_EXPIRY_GRACE_MS = 5 * 60_000L

    /**
     * Short task-switch grace: leaving a Mindful app for < 60s lets you return on your remaining
     * timer; staying away >= 60s resets the session so reopening triggers a fresh Mindful Pause.
     */
    const val AWAY_RESET_GRACE_MS = 60_000L

    fun shouldRetainExpiredSessionForAlarm(
        expiresAtMs: Long,
        nowMs: Long
    ): Boolean = expiresAtMs <= nowMs && (nowMs - expiresAtMs) <= COLD_START_EXPIRY_GRACE_MS

    fun isAwayGraceExpired(
        leftAtMs: Long,
        nowMs: Long
    ): Boolean = leftAtMs > 0L && (nowMs - leftAtMs) >= AWAY_RESET_GRACE_MS

    /**
     * Determines whether an expired timer should interrupt the user:
     * - If the user is already back on Orbit Home, never interrupt.
     * - If Orbit Accessibility knows the foreground package, only interrupt if still inside the timed app.
     * - If Accessibility is off and Home is not visible, alert reliably.
     */
    fun shouldTriggerAlert(
        sessionPackage: String,
        foregroundPackage: String?,
        accessibilityEnabled: Boolean,
        homeVisible: Boolean = false
    ): Boolean {
        if (homeVisible) return false
        if (!accessibilityEnabled || foregroundPackage.isNullOrBlank()) return true
        return foregroundPackage == sessionPackage
    }

    /**
     * Prefers blurring the active timed app directly via MindfulTimeUpOverlay (zero notification clutter)
     * whenever Display Over Other Apps is granted. Falls back cleanly if not granted yet.
     */
    fun chooseExpiryPresentation(
        canDrawOverlays: Boolean,
        autoReturnHome: Boolean,
        accessibilityEnabled: Boolean
    ): MindfulExpiryPresentation = when {
        canDrawOverlays -> MindfulExpiryPresentation.BLUR_OVERLAY
        autoReturnHome && accessibilityEnabled -> MindfulExpiryPresentation.AUTO_RETURN_HOME
        else -> MindfulExpiryPresentation.FALLBACK_NOTIFICATION
    }

    /**
     * Pure policy deciding whether entering [foregroundPackage] (e.g. via deep link from Instagram
     * to Threads, notification tap, or Recents) should immediately show the blurred Mindful Pause check-in.
     */
    fun shouldInterceptForegroundApp(
        foregroundPackage: String,
        orbitPackage: String,
        mindfulPackages: Set<String>,
        activeSession: MindfulTimerSession?,
        sessionLeftAtMs: Long,
        untimedPassPackage: String?,
        untimedPassLeftAtMs: Long,
        keepActivePackage: String?,
        canDrawOverlays: Boolean,
        nowMs: Long,
        oneTimePassPackage: String? = null
    ): Boolean {
        if (!canDrawOverlays) return false
        if (foregroundPackage.isBlank() || foregroundPackage == orbitPackage) return false
        if (foregroundPackage in OrbitAccessibilityService.SYSTEM_LAUNCHER_RECENTS_PACKAGES) return false
        if (foregroundPackage !in mindfulPackages) return false
        if (foregroundPackage == keepActivePackage) return false
        if (oneTimePassPackage == foregroundPackage) return false
        if (activeSession != null &&
            activeSession.packageName == foregroundPackage &&
            activeSession.expiresAtMs > nowMs &&
            !isAwayGraceExpired(sessionLeftAtMs, nowMs)
        ) {
            return false
        }
        if (untimedPassPackage == foregroundPackage &&
            !isAwayGraceExpired(untimedPassLeftAtMs, nowMs)
        ) {
            return false
        }
        return true
    }
}

/**
 * Manages real scheduled Mindful Pause grace timers ("Open 5m" / "Open 15m"):
 * - Schedules an AlarmManager wakeup + in-process handler timer (zero background polling).
 * - Applies a 60-second away cooldown: brief task switches (<60s) resume smoothly on the remaining
 *   timer, while staying away >=60s resets the session for a fresh Mindful Pause on return.
 * - Uses event-driven foreground observation to blur Mindful apps opened via deep links
 *   (e.g. Threads from Instagram), notifications, or Recents whenever Display Over Apps is granted.
 * - On expiration, blurs the active app itself with a frosted Mindful Time-Up check-in overlay
 *   (Close & Go Home / +5m / +15m / Keep using) instead of posting a notification.
 */
class MindfulTimerManager(
    context: Context,
    private val autoReturnHomeProvider: () -> Boolean,
    private val mindfulPackagesProvider: () -> Set<String> = { emptySet() }
) {
    private val appContext = context.applicationContext
    private val prefs by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val timeUpOverlay = MindfulTimeUpOverlay(appContext)
    @Volatile private var observerRegistered = false

    private val _activeSession = MutableStateFlow<MindfulTimerSession?>(null)
    val activeSession: StateFlow<MindfulTimerSession?> = _activeSession.asStateFlow()

    private val _pendingExpiredAlert = MutableStateFlow<MindfulExpiredAlert?>(null)
    val pendingExpiredAlert: StateFlow<MindfulExpiredAlert?> = _pendingExpiredAlert.asStateFlow()

    private var inProcessExpiryRunnable: Runnable? = null
    private var awayExpiryRunnable: Runnable? = null

    @Volatile
    private var homeVisible: Boolean = false

    @Volatile
    private var sessionLeftAtMs: Long = 0L

    @Volatile
    private var untimedPassPackage: String? = null

    @Volatile
    private var untimedPassLeftAtMs: Long = 0L

    @Volatile
    private var oneTimePassPackage: String? = null

    @Volatile
    private var oneTimePassEnteredApp: Boolean = false

    private val foregroundObserver: (String) -> Unit = { fgPkg ->
        handleForegroundPackageChanged(fgPkg)
    }

    init {
        Thread({
            val existing = loadPersistedSession()
            val now = System.currentTimeMillis()
            if (existing != null) {
                when {
                    existing.expiresAtMs > now -> {
                        mainHandler.post {
                            if (_activeSession.value == null) {
                                _activeSession.value = existing
                                scheduleInProcessBackup(existing)
                                syncForegroundObserverRegistration()
                            }
                        }
                    }

                    MindfulTimerPolicy.shouldRetainExpiredSessionForAlarm(existing.expiresAtMs, now) -> {
                        // Keep persisted keys intact so a cold-start AlarmManager BroadcastReceiver
                        // invoking onAlarmFired() right after process creation can still fire the alert.
                    }

                    else -> {
                        clearPersistedSession()
                    }
                }
            }
            mainHandler.post { syncForegroundObserverRegistration() }
        }, "orbit-mindful-init").apply { isDaemon = true }.start()
    }

    fun syncForegroundObserverRegistration() {
        val needed = _activeSession.value != null ||
            untimedPassPackage != null ||
            oneTimePassPackage != null ||
            mindfulPackagesProvider().isNotEmpty()
        if (needed && !observerRegistered) {
            OrbitAccessibilityService.addForegroundObserver(foregroundObserver)
            observerRegistered = true
        } else if (!needed && observerRegistered) {
            OrbitAccessibilityService.removeForegroundObserver(foregroundObserver)
            observerRegistered = false
        }
    }

    fun setHomeVisible(visible: Boolean) {
        homeVisible = visible
        if (visible) {
            dismissTimeUpOverlay()
            val now = System.currentTimeMillis()
            val cur = _activeSession.value
            if (cur != null && sessionLeftAtMs == 0L) {
                sessionLeftAtMs = now
                scheduleAwayExpiryCheck()
            }
            if (untimedPassPackage != null && untimedPassLeftAtMs == 0L) {
                untimedPassLeftAtMs = now
            }
            if (oneTimePassPackage != null && oneTimePassEnteredApp) {
                oneTimePassPackage = null
                oneTimePassEnteredApp = false
                syncForegroundObserverRegistration()
            }
        } else {
            if (oneTimePassPackage != null) {
                oneTimePassEnteredApp = true
            }
        }
    }

    fun dismissTimeUpOverlay() {
        if (timeUpOverlay.isShowing) {
            mainHandler.post { timeUpOverlay.dismiss(immediate = true) }
        }
    }

    fun syncAutoReturnHomePreference(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_RETURN, enabled).apply()
    }

    /**
     * Grants a single-launch pass when the user explicitly selects "Just once".
     * Valid strictly until leaving [packageName] or returning to Home.
     */
    fun grantOneTimePass(packageName: String, alreadyInForeground: Boolean = false) {
        if (packageName.isBlank()) return
        if (untimedPassPackage == packageName) {
            untimedPassPackage = null
            untimedPassLeftAtMs = 0L
        }
        oneTimePassPackage = packageName
        oneTimePassEnteredApp = alreadyInForeground
        syncForegroundObserverRegistration()
    }

    internal fun isOneTimePassActiveFor(packageName: String): Boolean = oneTimePassPackage == packageName

    /**
     * Grants an untimed session pass when the user explicitly selects "Keep using".
     * Stays valid while inside [packageName] and across <60s task switches, then resets automatically.
     */
    fun grantUntimedPass(packageName: String) {
        if (packageName.isBlank()) return
        oneTimePassPackage = null
        oneTimePassEnteredApp = false
        untimedPassPackage = packageName
        untimedPassLeftAtMs = 0L
        syncForegroundObserverRegistration()
    }

    fun hasActiveGraceFor(packageName: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (oneTimePassPackage == packageName) {
            oneTimePassPackage = null
            oneTimePassEnteredApp = false
        }
        val cur = _activeSession.value
        if (cur != null && cur.packageName == packageName) {
            if (cur.expiresAtMs <= nowMs || MindfulTimerPolicy.isAwayGraceExpired(sessionLeftAtMs, nowMs)) {
                cancelSession(packageName)
            } else {
                sessionLeftAtMs = 0L
                cancelAwayExpiryCheck()
                return true
            }
        }
        if (untimedPassPackage == packageName) {
            if (MindfulTimerPolicy.isAwayGraceExpired(untimedPassLeftAtMs, nowMs)) {
                untimedPassPackage = null
                untimedPassLeftAtMs = 0L
            } else {
                untimedPassLeftAtMs = 0L
                return true
            }
        }
        return false
    }

    fun startSession(
        packageName: String,
        appLabel: String,
        durationMinutes: Int,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (durationMinutes <= 0) return
        cancelScheduledAlarm()
        cancelAwayExpiryCheck()
        cancelNotification()
        dismissTimeUpOverlay()
        sessionLeftAtMs = 0L
        untimedPassPackage = null
        untimedPassLeftAtMs = 0L
        oneTimePassPackage = null
        oneTimePassEnteredApp = false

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
        syncForegroundObserverRegistration()
        persistSession(session, autoReturnHomeProvider())
        scheduleAlarm(session, durationMs)
        scheduleInProcessBackup(session)
    }

    fun cancelSession(packageName: String? = null) {
        if (packageName == null || oneTimePassPackage == packageName) {
            oneTimePassPackage = null
            oneTimePassEnteredApp = false
        }
        val cur = _activeSession.value
        if (packageName != null && cur != null && cur.packageName != packageName) return
        cancelScheduledAlarm()
        cancelInProcessBackup()
        cancelAwayExpiryCheck()
        cancelNotification()
        dismissTimeUpOverlay()
        clearPersistedSession()
        sessionLeftAtMs = 0L
        _activeSession.value = null
        syncForegroundObserverRegistration()
    }

    fun consumeExpiredAlert(): MindfulExpiredAlert? {
        val alert = _pendingExpiredAlert.value
        _pendingExpiredAlert.value = null
        return alert
    }

    private fun handleForegroundPackageChanged(fgPkg: String) {
        if (fgPkg.isBlank()) return
        // Ignore Orbit's own overlay window while it's displayed over another app (not Home)
        if (fgPkg == appContext.packageName && !homeVisible) return

        val now = System.currentTimeMillis()

        // 1. Track away cooldown for any active timed session
        val cur = _activeSession.value
        if (cur != null) {
            if (fgPkg == cur.packageName) {
                if (MindfulTimerPolicy.isAwayGraceExpired(sessionLeftAtMs, now)) {
                    cancelSession(cur.packageName)
                } else {
                    sessionLeftAtMs = 0L
                    cancelAwayExpiryCheck()
                }
            } else {
                if (sessionLeftAtMs == 0L) {
                    sessionLeftAtMs = now
                    scheduleAwayExpiryCheck()
                } else if (MindfulTimerPolicy.isAwayGraceExpired(sessionLeftAtMs, now)) {
                    cancelSession(cur.packageName)
                }
            }
        }

        // 2. Track away cooldown for any untimed ("Keep using") pass
        val passPkg = untimedPassPackage
        if (passPkg != null) {
            if (fgPkg == passPkg) {
                if (MindfulTimerPolicy.isAwayGraceExpired(untimedPassLeftAtMs, now)) {
                    untimedPassPackage = null
                    untimedPassLeftAtMs = 0L
                } else {
                    untimedPassLeftAtMs = 0L
                }
            } else {
                if (untimedPassLeftAtMs == 0L) {
                    untimedPassLeftAtMs = now
                } else if (MindfulTimerPolicy.isAwayGraceExpired(untimedPassLeftAtMs, now)) {
                    untimedPassPackage = null
                    untimedPassLeftAtMs = 0L
                }
            }
        }

        // 2b. Expire single-launch ("Just once") pass as soon as the user leaves that app
        val oneTimePkg = oneTimePassPackage
        if (oneTimePkg != null) {
            if (fgPkg == oneTimePkg) {
                oneTimePassEnteredApp = true
            } else if (oneTimePassEnteredApp) {
                oneTimePassPackage = null
                oneTimePassEnteredApp = false
            }
        }

        // 3. Intercept Mindful apps opened directly via deep links (e.g. Threads from Instagram),
        // notifications, or Recents when Display Over Apps is granted
        if (timeUpOverlay.isShowingFor(fgPkg)) return
        val mindfulPackages = mindfulPackagesProvider()
        if (fgPkg !in mindfulPackages) return
        val shouldIntercept = MindfulTimerPolicy.shouldInterceptForegroundApp(
            foregroundPackage = fgPkg,
            orbitPackage = appContext.packageName,
            mindfulPackages = mindfulPackages,
            activeSession = _activeSession.value,
            sessionLeftAtMs = sessionLeftAtMs,
            untimedPassPackage = untimedPassPackage,
            untimedPassLeftAtMs = untimedPassLeftAtMs,
            keepActivePackage = KeepActiveRegistry.session.value?.packageName,
            canDrawOverlays = Settings.canDrawOverlays(appContext),
            nowMs = now,
            oneTimePassPackage = oneTimePassPackage
        )
        if (!shouldIntercept) return

        val label = resolveAppLabel(fgPkg)
        mainHandler.post {
            if (timeUpOverlay.isShowingFor(fgPkg)) return@post
            // Re-verify still foreground right before drawing
            val latestFg = OrbitAccessibilityService.currentForegroundPackage()
            if (!latestFg.isNullOrBlank() && latestFg != fgPkg && latestFg != appContext.packageName) {
                return@post
            }
            timeUpOverlay.showPauseCheckIn(
                packageName = fgPkg,
                appLabel = label,
                onStayFocused = { navigateHome() },
                onOpenTimed = { mins -> startSession(fgPkg, label, mins) },
                onOpenOnce = { grantOneTimePass(fgPkg, alreadyInForeground = true) }
            )
        }
    }

    private fun scheduleAwayExpiryCheck() {
        cancelAwayExpiryCheck()
        val expectedSession = _activeSession.value ?: return
        val leftAt = sessionLeftAtMs
        if (leftAt <= 0L) return
        val remainingGrace = (MindfulTimerPolicy.AWAY_RESET_GRACE_MS - (System.currentTimeMillis() - leftAt))
            .coerceAtLeast(250L)
        val r = Runnable {
            awayExpiryRunnable = null
            val cur = _activeSession.value ?: return@Runnable
            if (cur.packageName == expectedSession.packageName &&
                MindfulTimerPolicy.isAwayGraceExpired(sessionLeftAtMs, System.currentTimeMillis())
            ) {
                cancelSession(cur.packageName)
            }
        }
        awayExpiryRunnable = r
        mainHandler.postDelayed(r, remainingGrace)
    }

    private fun cancelAwayExpiryCheck() {
        awayExpiryRunnable?.let { mainHandler.removeCallbacks(it) }
        awayExpiryRunnable = null
    }

    private fun resolveAppLabel(pkg: String): String {
        return runCatching {
            val pm = appContext.packageManager
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString().trim()
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: pkg.substringAfterLast('.').replaceFirstChar { it.uppercaseChar() }
    }

    fun onAlarmFired(packageName: String, appLabel: String, durationMinutes: Int) {
        cancelInProcessBackup()
        cancelScheduledAlarm()
        val cur = _activeSession.value
        val now = System.currentTimeMillis()
        // Ignore stale alarms if user already cancelled or extended to a later expiry
        if (cur != null && cur.packageName == packageName && cur.expiresAtMs > now + 2_000L) {
            return
        }
        // If session was already cancelled/cleared before firing, don't fire a phantom alert
        if (cur == null && prefs.getString(KEY_PKG, null) != packageName) {
            return
        }

        // Read synchronous persisted snapshot in case DataStore hasn't hydrated yet on cold start
        val autoReturnHome = if (prefs.contains(KEY_AUTO_RETURN)) {
            prefs.getBoolean(KEY_AUTO_RETURN, false) || autoReturnHomeProvider()
        } else {
            autoReturnHomeProvider()
        }

        clearPersistedSession()
        _activeSession.value = null

        val accEnabled = OrbitAccessibilityService.isEnabled(appContext)
        val fgPkg = OrbitAccessibilityService.currentForegroundPackage()
        if (!MindfulTimerPolicy.shouldTriggerAlert(packageName, fgPkg, accEnabled, homeVisible)) {
            return
        }

        val canDrawOverlays = Settings.canDrawOverlays(appContext)
        when (MindfulTimerPolicy.chooseExpiryPresentation(canDrawOverlays, autoReturnHome, accEnabled)) {
            MindfulExpiryPresentation.BLUR_OVERLAY -> {
                mainHandler.post {
                    val shown = timeUpOverlay.show(
                        packageName = packageName,
                        appLabel = appLabel,
                        durationMinutes = durationMinutes,
                        onGoHome = { navigateHome() },
                        onExtend = { extraMins -> startSession(packageName, appLabel, extraMins) },
                        onKeepUsing = { grantUntimedPass(packageName) }
                    )
                    if (!shown) {
                        if (autoReturnHome && accEnabled) {
                            triggerAutoReturnHome(packageName, appLabel, durationMinutes, now)
                        } else {
                            postExpiredHeadsUpNotification(packageName, appLabel, durationMinutes)
                        }
                    }
                }
            }

            MindfulExpiryPresentation.AUTO_RETURN_HOME -> {
                triggerAutoReturnHome(packageName, appLabel, durationMinutes, now)
            }

            MindfulExpiryPresentation.FALLBACK_NOTIFICATION -> {
                postExpiredHeadsUpNotification(packageName, appLabel, durationMinutes)
            }
        }
    }

    private fun triggerAutoReturnHome(
        packageName: String,
        appLabel: String,
        durationMinutes: Int,
        expiredAtMs: Long
    ) {
        _pendingExpiredAlert.value = MindfulExpiredAlert(
            packageName = packageName,
            appLabel = appLabel,
            durationMinutes = durationMinutes,
            expiredAtMs = expiredAtMs
        )
        mainHandler.post {
            val wentHome = OrbitAccessibilityService.goHome()
            if (!wentHome) {
                launchHomeIntent()
            }
        }
    }

    fun navigateHome() {
        cancelNotification()
        mainHandler.post {
            val wentHome = OrbitAccessibilityService.goHome()
            if (!wentHome) {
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

        // Use an Activity PendingIntent so Android 10+ background activity launch restrictions
        // never block returning Home when the user taps "Go Home" without Accessibility enabled.
        val goHomeIntent = Intent(appContext, LauncherActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_HOME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(EXTRA_CANCEL_MINDFUL_NOTIF, true)
            putExtra(EXTRA_PACKAGE, packageName)
        }
        val creatorOpts = PlatformCapabilities.createBalCreatorOptionsBundle()
        val goHomePi = PendingIntent.getActivity(
            appContext,
            REQ_GO_HOME,
            goHomeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            creatorOpts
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
            putExtra(EXTRA_CANCEL_MINDFUL_NOTIF, true)
            putExtra(EXTRA_PACKAGE, packageName)
        }
        val contentPi = PendingIntent.getActivity(
            appContext,
            REQ_CONTENT_HOME,
            contentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            creatorOpts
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

    private fun persistSession(session: MindfulTimerSession, autoReturnHome: Boolean) {
        prefs.edit()
            .putString(KEY_PKG, session.packageName)
            .putString(KEY_LABEL, session.appLabel)
            .putInt(KEY_MINUTES, session.durationMinutes)
            .putLong(KEY_STARTED, session.startedAtMs)
            .putLong(KEY_EXPIRES, session.expiresAtMs)
            .putBoolean(KEY_AUTO_RETURN, autoReturnHome)
            .apply()
    }

    private fun clearPersistedSession() {
        prefs.edit()
            .remove(KEY_PKG)
            .remove(KEY_LABEL)
            .remove(KEY_MINUTES)
            .remove(KEY_STARTED)
            .remove(KEY_EXPIRES)
            .apply()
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
        private const val KEY_AUTO_RETURN = "auto_return_home"

        const val CHANNEL_ID = "orbit_mindful_alerts"
        const val NOTIFICATION_ID = 4801
        private const val REQ_EXPIRED_ALARM = 4810
        private const val REQ_GO_HOME = 4811
        private const val REQ_EXTEND_5M = 4812
        private const val REQ_CONTENT_HOME = 4813

        const val EXTRA_PACKAGE = "extra_pkg"
        const val EXTRA_LABEL = "extra_label"
        const val EXTRA_MINUTES = "extra_minutes"
        const val EXTRA_CANCEL_MINDFUL_NOTIF = "extra_cancel_mindful_notif"
    }
}
