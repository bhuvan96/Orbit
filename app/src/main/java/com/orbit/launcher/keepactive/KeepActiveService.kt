package com.orbit.launcher.keepactive

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.UserManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.orbit.launcher.LauncherActivity
import com.orbit.launcher.OrbitAccessibilityService
import com.orbit.launcher.R
import com.orbit.launcher.smartspace.OrbitNotificationListener

/**
 * Short-lived Foreground Service powering Orbit's Pocket-Safe Keep-Active sessions:
 * - Bounded SCREEN_DIM_WAKE_LOCK with hard timeout cap (durationMs + 5s), released while paused
 * - Optional OLED pure-black Pocket Touch-Shield overlay
 * - Safe center micro-scroll engagement pulse every N minutes (with ~900ms invisible touch-passthrough
 *   guarded by a 1.5s watchdog timeout so touch blocking is always restored)
 * - Work Profile / Private Space aware app launching via LauncherApps + UserManager
 * - Real-world guards: instant drop on incoming phone calls or app switch,
 *   low-battery auto-stop (<=15% unplugged), physical power-off safe teardown,
 *   and Auto-Return Home + optional Auto-Lock Screen on finish.
 */
class KeepActiveService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var shieldOverlay: PocketTouchShieldOverlay? = null
    private var currentSession: KeepActiveSession? = null
    private var receiversRegistered = false
    private var isInForeground = false
    private var pulseInFlight = false
    private var launchGraceUntilMs = 0L
    private var sessionGeneration = 0L
    private var lastNotifTimeLabel = ""
    @Volatile
    private var channelsEnsured = false

    private var showShieldRunnable: Runnable? = null
    private var pulseDispatchRunnable: Runnable? = null
    private var pulseWatchdogRunnable: Runnable? = null

    private val tickRunnable = object : Runnable {
        override fun run() {
            val s = currentSession ?: return
            val now = System.currentTimeMillis()
            if (now >= s.expiresAtMs) {
                finishSession(reason = FinishReason.COMPLETED)
                return
            }

            if (s.status != KeepActiveStatus.RUNNING) {
                val waitMs = (s.expiresAtMs - now).coerceAtLeast(1_000L)
                mainHandler.removeCallbacks(this)
                mainHandler.postDelayed(this, waitMs)
                return
            }

            // Update Pocket Shield & ongoing notification strictly on minute label transitions
            shieldOverlay?.updateStatus(s, now)
            val timeLabel = KeepActivePolicy.formatRemainingMinutesLabel(s.remainingMs(now))
            if (timeLabel != lastNotifTimeLabel) {
                updateForegroundNotification(s, now)
            }

            // Dispatch gentle micro-scroll engagement pulse when due (zero-IPC in-process service check)
            if (!pulseInFlight &&
                now >= launchGraceUntilMs &&
                KeepActivePolicy.shouldDispatchPulse(
                    session = s,
                    nowMs = now,
                    foregroundPackage = OrbitAccessibilityService.currentForegroundPackage(),
                    accessibilityEnabled = OrbitAccessibilityService.isRunning()
                )
            ) {
                triggerMicroScrollPulse()
            }

            scheduleNextTick(now)
        }
    }

    private fun scheduleNextTick(nowMs: Long = System.currentTimeMillis()) {
        mainHandler.removeCallbacks(tickRunnable)
        val s = currentSession ?: return
        val nextDelay = KeepActivePolicy.computeNextTickDelayMs(
            session = s,
            nowMs = nowMs,
            launchGraceUntilMs = launchGraceUntilMs,
            pulseInFlight = pulseInFlight,
            accessibilityEnabled = OrbitAccessibilityService.isRunning()
        )
        mainHandler.postDelayed(tickRunnable, nextDelay)
    }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (currentSession == null) return
            when (intent?.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                    if (level < 0) return
                    val pct = ((level * 100f) / scale.toFloat()).toInt().coerceIn(0, 100)
                    val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                    val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
                    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                        status == BatteryManager.BATTERY_STATUS_FULL ||
                        plugged != 0
                    if (KeepActivePolicy.shouldAbortForLowBattery(pct, charging)) {
                        finishSession(reason = FinishReason.LOW_BATTERY, batteryPercent = pct)
                    }
                }

                Intent.ACTION_SCREEN_OFF -> {
                    // User pressed physical Power button -> never leave an overlay stuck on wake
                    dismissShieldOnly()
                    finishSession(reason = FinishReason.USER_STOPPED)
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val pkg = intent.getStringExtra(EXTRA_PACKAGE).orEmpty()
                if (pkg.isBlank()) {
                    // Satisfy startForegroundService() contract on Android 12+ before stopping
                    satisfyForegroundAndStop()
                    return START_NOT_STICKY
                }
                val label = intent.getStringExtra(EXTRA_LABEL).orEmpty().ifBlank { pkg }
                val userSerial = intent.getLongExtra(EXTRA_USER_SERIAL, 0L)
                val durationMin = intent.getIntExtra(EXTRA_DURATION_MIN, 15).coerceIn(1, 120)
                val pulseMin = intent.getIntExtra(EXTRA_PULSE_MIN, 2).coerceIn(1, 5)
                val pocketShield = intent.getBooleanExtra(EXTRA_POCKET_SHIELD, true)
                val microScroll = intent.getBooleanExtra(EXTRA_MICRO_SCROLL, true)
                val lockOnFinish = intent.getBooleanExtra(EXTRA_LOCK_ON_FINISH, true)
                startSession(
                    packageName = pkg,
                    appLabel = label,
                    userSerial = userSerial,
                    durationMinutes = durationMin,
                    pulseIntervalMinutes = pulseMin,
                    pocketShieldEnabled = pocketShield,
                    microScrollEnabled = microScroll,
                    lockOnFinish = lockOnFinish
                )
            }

            ACTION_EXTEND_10M -> {
                if (currentSession == null) stopSelf() else extendSession(10)
            }

            ACTION_TOGGLE_SHIELD -> {
                if (currentSession == null) stopSelf() else toggleShield()
            }

            ACTION_RESUME_APP -> {
                if (currentSession == null) stopSelf() else resumeTargetApp()
            }

            ACTION_STOP -> {
                if (currentSession == null) stopSelf() else finishSession(reason = FinishReason.USER_STOPPED)
            }

            else -> {
                if (currentSession == null) {
                    satisfyForegroundAndStop()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun satisfyForegroundAndStop() {
        if (!isInForeground) {
            ensureChannels()
            val placeholder = NotificationCompat.Builder(this, CHANNEL_ONGOING)
                .setSmallIcon(R.drawable.ic_timer)
                .setContentTitle("Keep-Active")
                .setContentText("Stopping session…")
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
            if (startForegroundCompat(placeholder)) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                isInForeground = false
            }
        }
        stopSelf()
    }

    private fun startSession(
        packageName: String,
        appLabel: String,
        userSerial: Long,
        durationMinutes: Int,
        pulseIntervalMinutes: Int,
        pocketShieldEnabled: Boolean,
        microScrollEnabled: Boolean,
        lockOnFinish: Boolean
    ) {
        // Cancel any pending callbacks (including any previous session's 450ms lockScreen runnable!)
        sessionGeneration += 1L
        globalLockGeneration.incrementAndGet()
        cancelPendingLockRunnable(mainHandler)
        val gen = sessionGeneration
        cancelAllPendingCallbacks(includeLockOnFinish = true)
        pulseInFlight = false

        val now = System.currentTimeMillis()
        val durationMs = durationMinutes * 60_000L
        launchGraceUntilMs = now + 5_000L

        val session = KeepActiveSession(
            packageName = packageName,
            appLabel = appLabel,
            userSerial = userSerial,
            durationMinutes = durationMinutes,
            pulseIntervalMinutes = pulseIntervalMinutes,
            pocketShieldEnabled = pocketShieldEnabled,
            microScrollEnabled = microScrollEnabled,
            lockOnFinish = lockOnFinish,
            startedAtMs = now,
            expiresAtMs = now + durationMs,
            lastPulseAtMs = now,
            pulseCount = 0,
            status = KeepActiveStatus.RUNNING,
            shieldActive = false
        )

        if (!startForegroundCompat(buildOngoingNotification(session, now))) {
            Toast.makeText(this, "Couldn't start Keep-Active foreground session", Toast.LENGTH_SHORT).show()
            stopSelf()
            return
        }

        val launched = launchTargetPackage(packageName, userSerial)
        if (!launched) {
            Toast.makeText(this, "Couldn't open $appLabel for Keep-Active", Toast.LENGTH_SHORT).show()
            stopForeground(STOP_FOREGROUND_REMOVE)
            isInForeground = false
            stopSelf()
            return
        }

        currentSession = session
        KeepActiveRegistry.update(session)
        lastNotifTimeLabel = KeepActivePolicy.formatRemainingMinutesLabel(session.remainingMs(now))

        if (shieldOverlay?.isShowing != true) {
            acquireBoundedWakeLock(durationMs)
        }
        registerSafetyObservers()

        if (pocketShieldEnabled) {
            scheduleShowShield(gen, delayMs = 900L)
        } else {
            dismissShieldOnly()
        }

        scheduleNextTick(now)
    }

    private fun scheduleShowShield(expectedGen: Long, delayMs: Long) {
        showShieldRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            showShieldRunnable = null
            if (sessionGeneration != expectedGen) return@Runnable
            val active = currentSession ?: return@Runnable
            if (active.status == KeepActiveStatus.RUNNING && active.pocketShieldEnabled) {
                val overlay = ensureShieldOverlay()
                val now = System.currentTimeMillis()
                val shown = overlay.show(active, now)
                if (shown) {
                    releaseWakeLock()
                    val updated = active.copy(shieldActive = true)
                    currentSession = updated
                    KeepActiveRegistry.update(updated)
                    updateForegroundNotification(updated, now)
                }
            }
        }
        showShieldRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun extendSession(extraMinutes: Int) {
        val s = currentSession ?: return
        val now = System.currentTimeMillis()
        val newExpires = maxOf(now, s.expiresAtMs) + extraMinutes * 60_000L
        val updated = s.copy(
            durationMinutes = s.durationMinutes + extraMinutes,
            expiresAtMs = newExpires
        )
        currentSession = updated
        KeepActiveRegistry.update(updated)
        if (updated.status == KeepActiveStatus.RUNNING && shieldOverlay?.isShowing != true) {
            acquireBoundedWakeLock((newExpires - now).coerceAtLeast(60_000L))
        }
        shieldOverlay?.updateStatus(updated, now)
        updateForegroundNotification(updated, now)
        scheduleNextTick(now)
    }

    private fun toggleShield() {
        val s = currentSession ?: return
        val now = System.currentTimeMillis()
        if (shieldOverlay?.isShowing == true) {
            dismissShieldOnly()
            if (s.status == KeepActiveStatus.RUNNING) {
                acquireBoundedWakeLock(s.remainingMs(now).coerceAtLeast(60_000L))
            }
        } else {
            if (s.status != KeepActiveStatus.RUNNING) return
            val overlay = ensureShieldOverlay()
            val shown = overlay.show(s, now)
            if (shown) {
                releaseWakeLock()
                val updated = s.copy(shieldActive = true)
                currentSession = updated
                KeepActiveRegistry.update(updated)
                updateForegroundNotification(updated, now)
            }
        }
    }

    private fun resumeTargetApp() {
        val s = currentSession ?: return
        val gen = sessionGeneration
        val now = System.currentTimeMillis()
        if (!launchTargetPackage(s.packageName, s.userSerial)) {
            Toast.makeText(this, "Couldn't reopen ${s.appLabel}", Toast.LENGTH_SHORT).show()
            return
        }
        launchGraceUntilMs = now + 4_000L
        val updated = s.copy(status = KeepActiveStatus.RUNNING)
        currentSession = updated
        KeepActiveRegistry.update(updated)
        acquireBoundedWakeLock(updated.remainingMs(now).coerceAtLeast(60_000L))
        updateForegroundNotification(updated, now)
        if (s.pocketShieldEnabled) {
            scheduleShowShield(gen, delayMs = 800L)
        }
        scheduleNextTick(now)
    }

    private fun dismissShieldOnly() {
        showShieldRunnable?.let { mainHandler.removeCallbacks(it) }
        showShieldRunnable = null
        shieldOverlay?.dismiss()
        val s = currentSession ?: return
        if (s.shieldActive) {
            val updated = s.copy(shieldActive = false)
            currentSession = updated
            KeepActiveRegistry.update(updated)
            updateForegroundNotification(updated, System.currentTimeMillis())
        }
    }

    private fun triggerMicroScrollPulse() {
        val s = currentSession ?: return
        val gen = sessionGeneration
        pulseInFlight = true
        val overlayWasShowing = shieldOverlay?.isShowing == true
        if (overlayWasShowing) {
            // Keep screen visually pure black while allowing gesture to reach target app underneath
            shieldOverlay?.setTouchPassthrough(true)
        }

        // Watchdog guarantees FLAG_NOT_TOUCHABLE & pulseInFlight can NEVER stay stuck even if Accessibility dies mid-pulse
        cancelPulseRunnables()
        val watchdog = Runnable {
            pulseWatchdogRunnable = null
            if (sessionGeneration != gen) return@Runnable
            if (pulseInFlight) {
                shieldOverlay?.setTouchPassthrough(false)
                pulseInFlight = false
            }
        }
        pulseWatchdogRunnable = watchdog
        mainHandler.postDelayed(watchdog, PULSE_WATCHDOG_MS)

        val dispatch = Runnable {
            pulseDispatchRunnable = null
            if (sessionGeneration != gen) return@Runnable
            val active = currentSession
            val fgPkg = OrbitAccessibilityService.currentForegroundPackage()
            val stillValid = active != null &&
                active.status == KeepActiveStatus.RUNNING &&
                (fgPkg.isNullOrBlank() || fgPkg == active.packageName)

            if (!stillValid) {
                restoreAfterPulse(gen, recordPulse = false)
                return@Runnable
            }

            val dispatched = OrbitAccessibilityService.dispatchSafeMicroScroll { success ->
                mainHandler.post {
                    restoreAfterPulse(gen, recordPulse = success)
                }
            }
            if (!dispatched) {
                restoreAfterPulse(gen, recordPulse = false)
            }
        }
        pulseDispatchRunnable = dispatch
        mainHandler.postDelayed(dispatch, 80L)
    }

    private fun restoreAfterPulse(expectedGen: Long, recordPulse: Boolean) {
        if (sessionGeneration != expectedGen) return
        pulseWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        pulseWatchdogRunnable = null
        shieldOverlay?.setTouchPassthrough(false)
        pulseInFlight = false
        val now = System.currentTimeMillis()
        if (recordPulse) {
            val cur = currentSession
            if (cur != null) {
                val updated = cur.copy(lastPulseAtMs = now, pulseCount = cur.pulseCount + 1)
                currentSession = updated
                KeepActiveRegistry.update(updated)
                shieldOverlay?.updateStatus(updated, now)
            }
        }
        scheduleNextTick(now)
    }

    private fun handleForegroundPackageChanged(newPkg: String) {
        val gen = sessionGeneration
        val s = currentSession ?: return
        val now = System.currentTimeMillis()
        if (now < launchGraceUntilMs && newPkg == packageName) return

        val nextStatus = KeepActivePolicy.nextStatusForForegroundChange(
            session = s,
            newForegroundPackage = newPkg,
            orbitPackage = packageName
        )
        if (nextStatus == KeepActiveStatus.PAUSED_CALL || nextStatus == KeepActiveStatus.PAUSED_SWITCHED_APP) {
            // Immediately drop curtain & release wake lock so user is never trapped under a black overlay or wasting battery
            mainHandler.post {
                if (sessionGeneration != gen) return@post
                showShieldRunnable?.let { mainHandler.removeCallbacks(it) }
                showShieldRunnable = null
                shieldOverlay?.dismiss()
                releaseWakeLock()
                val cur = currentSession ?: return@post
                if (cur.status == nextStatus && !cur.shieldActive) return@post
                val updated = cur.copy(status = nextStatus, shieldActive = false)
                currentSession = updated
                KeepActiveRegistry.update(updated)
                updateForegroundNotification(updated, System.currentTimeMillis())
            }
            return
        }
        if (nextStatus != s.status) {
            mainHandler.post {
                if (sessionGeneration != gen) return@post
                val cur = currentSession ?: return@post
                val t = System.currentTimeMillis()
                val updated = cur.copy(status = nextStatus)
                currentSession = updated
                KeepActiveRegistry.update(updated)
                if (nextStatus == KeepActiveStatus.RUNNING) {
                    acquireBoundedWakeLock(updated.remainingMs(t).coerceAtLeast(60_000L))
                }
                shieldOverlay?.updateStatus(updated, t)
                updateForegroundNotification(updated, t)
                scheduleNextTick(t)
            }
        }
    }

    private fun handleIncomingCallNotification() {
        val gen = sessionGeneration
        if (currentSession == null) return
        mainHandler.post {
            if (sessionGeneration != gen) return@post
            showShieldRunnable?.let { mainHandler.removeCallbacks(it) }
            showShieldRunnable = null
            shieldOverlay?.dismiss()
            releaseWakeLock()
            val cur = currentSession ?: return@post
            if (cur.status == KeepActiveStatus.PAUSED_CALL && !cur.shieldActive) return@post
            val updated = cur.copy(status = KeepActiveStatus.PAUSED_CALL, shieldActive = false)
            currentSession = updated
            KeepActiveRegistry.update(updated)
            updateForegroundNotification(updated, System.currentTimeMillis())
        }
    }

    private enum class FinishReason { COMPLETED, USER_STOPPED, LOW_BATTERY }

    private fun finishSession(reason: FinishReason, batteryPercent: Int = 0) {
        val finished = currentSession
        sessionGeneration += 1L
        currentSession = null
        pulseInFlight = false
        cancelAllPendingCallbacks(includeLockOnFinish = true)
        val finishGen = globalLockGeneration.incrementAndGet()
        KeepActiveRegistry.update(null)

        shieldOverlay?.dismiss()
        shieldOverlay = null
        releaseWakeLock()
        unregisterSafetyObservers()

        if (finished != null && reason != FinishReason.USER_STOPPED && finished.status == KeepActiveStatus.RUNNING) {
            val wentHome = OrbitAccessibilityService.goHome()
            if (!wentHome) {
                runCatching {
                    val home = Intent(this, LauncherActivity::class.java).apply {
                        action = Intent.ACTION_MAIN
                        addCategory(Intent.CATEGORY_HOME)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    startActivity(home)
                }
            }
            postCompletionNotification(finished, reason, batteryPercent)

            if (finished.lockOnFinish && OrbitAccessibilityService.isRunning()) {
                scheduleLockOnFinish(mainHandler, finishGen, 450L)
            }
        }

        if (isInForeground) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            isInForeground = false
        }
        stopSelf()
    }

    private fun cancelPulseRunnables() {
        pulseDispatchRunnable?.let { mainHandler.removeCallbacks(it) }
        pulseDispatchRunnable = null
        pulseWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        pulseWatchdogRunnable = null
    }

    private fun cancelAllPendingCallbacks(includeLockOnFinish: Boolean) {
        mainHandler.removeCallbacks(tickRunnable)
        showShieldRunnable?.let { mainHandler.removeCallbacks(it) }
        showShieldRunnable = null
        cancelPulseRunnables()
        if (includeLockOnFinish) {
            globalLockGeneration.incrementAndGet()
            cancelPendingLockRunnable(mainHandler)
        }
    }

    private fun ensureShieldOverlay(): PocketTouchShieldOverlay {
        return shieldOverlay ?: PocketTouchShieldOverlay(
            context = this,
            onUnlockRequested = { dismissShieldOnly() },
            onStopRequested = { finishSession(FinishReason.USER_STOPPED) }
        ).also { shieldOverlay = it }
    }

    private fun launchTargetPackage(pkg: String, userSerial: Long): Boolean {
        val launcherApps = getSystemService(LauncherApps::class.java)
        val userManager = getSystemService(UserManager::class.java)
        val userHandle = if (userSerial != 0L && userManager != null) {
            userManager.getUserForSerialNumber(userSerial) ?: Process.myUserHandle()
        } else {
            Process.myUserHandle()
        }
        if (launcherApps != null) {
            val activity = runCatching {
                launcherApps.getActivityList(pkg, userHandle).firstOrNull()
            }.getOrNull()
            if (activity != null) {
                val started = runCatching {
                    launcherApps.startMainActivity(activity.componentName, userHandle, null, null)
                    true
                }.getOrDefault(false)
                if (started) return true
            }
        }
        val intent = packageManager.getLaunchIntentForPackage(pkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        } ?: return false
        return runCatching {
            startActivity(intent)
            true
        }.getOrDefault(false)
    }

    @Suppress("DEPRECATION")
    private fun acquireBoundedWakeLock(durationMs: Long) {
        releaseWakeLock()
        val pm = getSystemService(PowerManager::class.java) ?: return
        val wl = pm.newWakeLock(
            PowerManager.SCREEN_DIM_WAKE_LOCK,
            "orbit:keep_active"
        ).apply {
            setReferenceCounted(false)
        }
        // Hard safety timeout cap (never infinite)
        val cappedMs = (durationMs + 5_000L).coerceAtMost(125L * 60_000L)
        runCatching { wl.acquire(cappedMs) }
        wakeLock = wl
    }

    private fun releaseWakeLock() {
        val wl = wakeLock
        wakeLock = null
        if (wl != null && wl.isHeld) {
            runCatching { wl.release() }
        }
    }

    private fun registerSafetyObservers() {
        OrbitAccessibilityService.foregroundListener = { pkg ->
            handleForegroundPackageChanged(pkg)
        }
        OrbitNotificationListener.onCallNotificationDetected = {
            handleIncomingCallNotification()
        }
        if (receiversRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        runCatching {
            ContextCompat.registerReceiver(this, systemReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            receiversRegistered = true
        }
    }

    private fun unregisterSafetyObservers() {
        OrbitAccessibilityService.foregroundListener = null
        OrbitNotificationListener.onCallNotificationDetected = null
        if (!receiversRegistered) return
        receiversRegistered = false
        runCatching { unregisterReceiver(systemReceiver) }
    }

    private fun startForegroundCompat(notification: Notification): Boolean {
        ensureChannels()
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    ONGOING_NOTIF_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(ONGOING_NOTIF_ID, notification)
            }
            isInForeground = true
            true
        }.getOrDefault(false)
    }

    private fun updateForegroundNotification(session: KeepActiveSession, nowMs: Long) {
        lastNotifTimeLabel = KeepActivePolicy.formatRemainingMinutesLabel(session.remainingMs(nowMs))
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(ONGOING_NOTIF_ID, buildOngoingNotification(session, nowMs)) }
    }

    private fun buildOngoingNotification(session: KeepActiveSession, nowMs: Long): Notification {
        ensureChannels()
        val timeLabel = KeepActivePolicy.formatRemainingMinutesLabel(session.remainingMs(nowMs))
        val statusText = when (session.status) {
            KeepActiveStatus.PAUSED_CALL -> "Paused for incoming call • $timeLabel"
            KeepActiveStatus.PAUSED_SWITCHED_APP -> "Paused (switched app) • Tap Resume • $timeLabel"
            KeepActiveStatus.RUNNING -> {
                val shieldLabel = if (session.shieldActive) "Pocket Shield ON" else "Screen Awake"
                "$shieldLabel • $timeLabel"
            }
        }

        val stopPi = serviceActionPi(ACTION_STOP, 5901)
        val extendPi = serviceActionPi(ACTION_EXTEND_10M, 5902)
        val middleAction = if (session.status != KeepActiveStatus.RUNNING) {
            "Resume" to serviceActionPi(ACTION_RESUME_APP, 5903)
        } else {
            (if (session.shieldActive) "Unlock" else "Shield") to serviceActionPi(ACTION_TOGGLE_SHIELD, 5904)
        }

        return NotificationCompat.Builder(this, CHANNEL_ONGOING)
            .setSmallIcon(R.drawable.ic_timer)
            .setContentTitle("${session.appLabel} • Keep Active")
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, middleAction.first, middleAction.second)
            .addAction(0, "+10m", extendPi)
            .addAction(0, "Stop", stopPi)
            .build()
    }

    private fun postCompletionNotification(
        session: KeepActiveSession,
        reason: FinishReason,
        batteryPercent: Int
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureChannels()
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val title = when (reason) {
            FinishReason.LOW_BATTERY -> "Keep-Active stopped to save battery"
            else -> "${session.appLabel} Keep-Active finished"
        }
        val body = when (reason) {
            FinishReason.LOW_BATTERY -> "Battery reached $batteryPercent% — returned Home safely."
            else -> if (session.lockOnFinish) {
                "Completed ${session.durationMinutes}m session and locked screen."
            } else {
                "Completed ${session.durationMinutes}m session and returned Home."
            }
        }
        val n = NotificationCompat.Builder(this, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_timer)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching { nm.notify(DONE_NOTIF_ID, n) }
    }

    private fun serviceActionPi(action: String, reqCode: Int): PendingIntent {
        val intent = Intent(this, KeepActiveService::class.java).apply { this.action = action }
        return PendingIntent.getService(
            this,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun ensureChannels() {
        if (channelsEnsured) return
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ONGOING) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ONGOING,
                    "Keep-Active Sessions",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Ongoing countdown for active Keep-Active sessions"
                }
            )
        }
        if (nm.getNotificationChannel(CHANNEL_DONE) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_DONE,
                    "Keep-Active Completed",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Notification when a Keep-Active session finishes"
                }
            )
        }
        channelsEnsured = true
    }

    override fun onDestroy() {
        val hadActiveSession = currentSession != null
        currentSession = null
        pulseInFlight = false
        if (hadActiveSession) {
            sessionGeneration += 1L
            cancelAllPendingCallbacks(includeLockOnFinish = true)
        } else {
            cancelAllPendingCallbacks(includeLockOnFinish = false)
        }
        shieldOverlay?.dismiss()
        shieldOverlay = null
        releaseWakeLock()
        unregisterSafetyObservers()
        KeepActiveRegistry.update(null)
        isInForeground = false
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.orbit.launcher.keepactive.START"
        const val ACTION_STOP = "com.orbit.launcher.keepactive.STOP"
        const val ACTION_EXTEND_10M = "com.orbit.launcher.keepactive.EXTEND_10M"
        const val ACTION_TOGGLE_SHIELD = "com.orbit.launcher.keepactive.TOGGLE_SHIELD"
        const val ACTION_RESUME_APP = "com.orbit.launcher.keepactive.RESUME_APP"

        const val EXTRA_PACKAGE = "pkg"
        const val EXTRA_LABEL = "label"
        const val EXTRA_USER_SERIAL = "user_serial"
        const val EXTRA_DURATION_MIN = "duration_min"
        const val EXTRA_PULSE_MIN = "pulse_min"
        const val EXTRA_POCKET_SHIELD = "pocket_shield"
        const val EXTRA_MICRO_SCROLL = "micro_scroll"
        const val EXTRA_LOCK_ON_FINISH = "lock_on_finish"

        private const val PULSE_WATCHDOG_MS = 1_500L
        private const val CHANNEL_ONGOING = "orbit_keep_active_ongoing"
        private const val CHANNEL_DONE = "orbit_keep_active_done"
        private const val ONGOING_NOTIF_ID = 5910
        private const val DONE_NOTIF_ID = 5911

        private val globalLockGeneration = java.util.concurrent.atomic.AtomicLong(0L)
        @Volatile
        private var pendingLockRunnable: Runnable? = null

        private fun cancelPendingLockRunnable(handler: Handler) {
            val r = pendingLockRunnable
            pendingLockRunnable = null
            if (r != null) handler.removeCallbacks(r)
        }

        private fun scheduleLockOnFinish(handler: Handler, expectedGen: Long, delayMs: Long) {
            val lockR = Runnable {
                pendingLockRunnable = null
                if (globalLockGeneration.get() == expectedGen &&
                    KeepActiveRegistry.session.value == null
                ) {
                    OrbitAccessibilityService.lockScreen()
                }
            }
            pendingLockRunnable = lockR
            handler.postDelayed(lockR, delayMs)
        }

        fun start(
            context: Context,
            packageName: String,
            appLabel: String,
            userSerial: Long = 0L,
            durationMinutes: Int,
            pulseIntervalMinutes: Int,
            pocketShield: Boolean,
            microScroll: Boolean,
            lockOnFinish: Boolean
        ): Boolean {
            val intent = Intent(context, KeepActiveService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_PACKAGE, packageName)
                putExtra(EXTRA_LABEL, appLabel)
                putExtra(EXTRA_USER_SERIAL, userSerial)
                putExtra(EXTRA_DURATION_MIN, durationMinutes)
                putExtra(EXTRA_PULSE_MIN, pulseIntervalMinutes)
                putExtra(EXTRA_POCKET_SHIELD, pocketShield)
                putExtra(EXTRA_MICRO_SCROLL, microScroll)
                putExtra(EXTRA_LOCK_ON_FINISH, lockOnFinish)
            }
            return runCatching {
                ContextCompat.startForegroundService(context, intent)
                true
            }.getOrDefault(false)
        }

        fun stop(context: Context) {
            val intent = Intent(context, KeepActiveService::class.java).apply { action = ACTION_STOP }
            runCatching { context.startService(intent) }
        }

        fun extend10m(context: Context) {
            val intent = Intent(context, KeepActiveService::class.java).apply { action = ACTION_EXTEND_10M }
            runCatching { context.startService(intent) }
        }

        fun resumeApp(context: Context) {
            val intent = Intent(context, KeepActiveService::class.java).apply { action = ACTION_RESUME_APP }
            runCatching { context.startService(intent) }
        }
    }
}
