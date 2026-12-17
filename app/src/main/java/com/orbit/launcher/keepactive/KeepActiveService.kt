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
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.orbit.launcher.LauncherActivity
import com.orbit.launcher.OrbitAccessibilityService
import com.orbit.launcher.R
import com.orbit.launcher.smartspace.OrbitNotificationListener

/**
 * Short-lived Foreground Service powering Orbit's Pocket-Safe Keep-Active sessions:
 * - Bounded SCREEN_DIM_WAKE_LOCK with hard timeout cap (durationMs + 5s)
 * - Optional OLED pure-black Pocket Touch-Shield overlay
 * - Safe center micro-scroll engagement pulse every N minutes (with ~900ms invisible touch-passthrough)
 * - Real-world guards: instant drop on incoming phone calls, auto-pause on app switch,
 *   low-battery auto-stop (<=15% unplugged), physical power-off safe teardown,
 *   and Auto-Return Home + optional Auto-Lock Screen on finish.
 */
class KeepActiveService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var shieldOverlay: PocketTouchShieldOverlay? = null
    private var currentSession: KeepActiveSession? = null
    private var receiversRegistered = false
    private var pulseInFlight = false
    private var launchGraceUntilMs = 0L

    private val tickRunnable = object : Runnable {
        override fun run() {
            val s = currentSession ?: return
            val now = System.currentTimeMillis()
            if (now >= s.expiresAtMs) {
                finishSession(reason = FinishReason.COMPLETED)
                return
            }

            // Update overlay clock every second if visible, notification every ~15s
            shieldOverlay?.updateStatus(s, now)
            if ((s.remainingMs(now) / 1000L) % 15L == 0L) {
                updateForegroundNotification(s, now)
            }

            // Dispatch gentle micro-scroll engagement pulse when due
            if (!pulseInFlight &&
                now >= launchGraceUntilMs &&
                KeepActivePolicy.shouldDispatchPulse(
                    session = s,
                    nowMs = now,
                    foregroundPackage = OrbitAccessibilityService.currentForegroundPackage(),
                    accessibilityEnabled = OrbitAccessibilityService.isEnabled(this@KeepActiveService)
                )
            ) {
                triggerMicroScrollPulse()
            }

            val nextDelay = if (shieldOverlay?.isShowing == true) 1_000L else 5_000L
            mainHandler.postDelayed(this, nextDelay)
        }
    }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val s = currentSession ?: return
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
                    stopSelf()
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

            ACTION_EXTEND_10M -> extendSession(10)
            ACTION_TOGGLE_SHIELD -> toggleShield()
            ACTION_RESUME_APP -> resumeTargetApp()
            ACTION_STOP -> finishSession(reason = FinishReason.USER_STOPPED)
            else -> {
                if (currentSession == null) stopSelf()
            }
        }
        return START_NOT_STICKY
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
        currentSession = session
        KeepActiveRegistry.update(session)

        startForegroundCompat(buildOngoingNotification(session, now))
        acquireBoundedWakeLock(durationMs)
        registerSafetyObservers()

        // Launch the target app first, then apply Pocket Touch-Shield after a brief beat so the app is in foreground
        launchTargetPackage(packageName)

        if (pocketShieldEnabled) {
            mainHandler.postDelayed({
                val active = currentSession ?: return@postDelayed
                if (active.status == KeepActiveStatus.RUNNING && active.pocketShieldEnabled) {
                    val overlay = ensureShieldOverlay()
                    val shown = overlay.show(active, System.currentTimeMillis())
                    if (shown) {
                        val updated = active.copy(shieldActive = true)
                        currentSession = updated
                        KeepActiveRegistry.update(updated)
                        updateForegroundNotification(updated, System.currentTimeMillis())
                    }
                }
            }, 900L)
        } else {
            dismissShieldOnly()
        }

        mainHandler.removeCallbacks(tickRunnable)
        mainHandler.postDelayed(tickRunnable, 1_000L)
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
        acquireBoundedWakeLock((newExpires - now).coerceAtLeast(60_000L))
        shieldOverlay?.updateStatus(updated, now)
        updateForegroundNotification(updated, now)
    }

    private fun toggleShield() {
        val s = currentSession ?: return
        val now = System.currentTimeMillis()
        if (shieldOverlay?.isShowing == true) {
            dismissShieldOnly()
        } else {
            val overlay = ensureShieldOverlay()
            val shown = overlay.show(s, now)
            if (shown) {
                val updated = s.copy(shieldActive = true)
                currentSession = updated
                KeepActiveRegistry.update(updated)
                updateForegroundNotification(updated, now)
            }
        }
    }

    private fun resumeTargetApp() {
        val s = currentSession ?: return
        val now = System.currentTimeMillis()
        launchGraceUntilMs = now + 4_000L
        val updated = s.copy(status = KeepActiveStatus.RUNNING)
        currentSession = updated
        KeepActiveRegistry.update(updated)
        updateForegroundNotification(updated, now)
        launchTargetPackage(s.packageName)
        if (s.pocketShieldEnabled) {
            mainHandler.postDelayed({
                val active = currentSession ?: return@postDelayed
                if (active.status == KeepActiveStatus.RUNNING) {
                    val shown = ensureShieldOverlay().show(active, System.currentTimeMillis())
                    if (shown) {
                        val withShield = active.copy(shieldActive = true)
                        currentSession = withShield
                        KeepActiveRegistry.update(withShield)
                        updateForegroundNotification(withShield, System.currentTimeMillis())
                    }
                }
            }, 800L)
        }
    }

    private fun dismissShieldOnly() {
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
        pulseInFlight = true
        val overlayWasShowing = shieldOverlay?.isShowing == true
        if (overlayWasShowing) {
            // Keep screen visually pure black while allowing gesture to reach Webex underneath
            shieldOverlay?.setTouchPassthrough(true)
        }

        mainHandler.postDelayed({
            val active = currentSession
            val fgPkg = OrbitAccessibilityService.currentForegroundPackage()
            val stillValid = active != null &&
                active.status == KeepActiveStatus.RUNNING &&
                (fgPkg.isNullOrBlank() || fgPkg == active.packageName)

            if (!stillValid) {
                if (overlayWasShowing) shieldOverlay?.setTouchPassthrough(false)
                pulseInFlight = false
                return@postDelayed
            }

            val dispatched = OrbitAccessibilityService.dispatchSafeMicroScroll { _ ->
                mainHandler.post {
                    if (overlayWasShowing) shieldOverlay?.setTouchPassthrough(false)
                    pulseInFlight = false
                    val cur = currentSession ?: return@post
                    val now = System.currentTimeMillis()
                    val updated = cur.copy(lastPulseAtMs = now, pulseCount = cur.pulseCount + 1)
                    currentSession = updated
                    KeepActiveRegistry.update(updated)
                    shieldOverlay?.updateStatus(updated, now)
                }
            }
            if (!dispatched) {
                if (overlayWasShowing) shieldOverlay?.setTouchPassthrough(false)
                pulseInFlight = false
            }
        }, 80L)
    }

    private fun handleForegroundPackageChanged(newPkg: String) {
        val s = currentSession ?: return
        val now = System.currentTimeMillis()
        if (now < launchGraceUntilMs && newPkg == packageName) return

        val nextStatus = KeepActivePolicy.nextStatusForForegroundChange(
            session = s,
            newForegroundPackage = newPkg,
            orbitPackage = packageName
        )
        if (nextStatus == KeepActiveStatus.PAUSED_CALL) {
            // Incoming phone call -> immediately drop curtain so user can answer!
            mainHandler.post {
                shieldOverlay?.dismiss()
                val cur = currentSession ?: return@post
                val updated = cur.copy(status = KeepActiveStatus.PAUSED_CALL, shieldActive = false)
                currentSession = updated
                KeepActiveRegistry.update(updated)
                updateForegroundNotification(updated, System.currentTimeMillis())
            }
            return
        }
        if (nextStatus != s.status) {
            mainHandler.post {
                val cur = currentSession ?: return@post
                val updated = cur.copy(status = nextStatus)
                currentSession = updated
                KeepActiveRegistry.update(updated)
                shieldOverlay?.updateStatus(updated, System.currentTimeMillis())
                updateForegroundNotification(updated, System.currentTimeMillis())
            }
        }
    }

    private fun handleIncomingCallNotification() {
        val s = currentSession ?: return
        mainHandler.post {
            shieldOverlay?.dismiss()
            val cur = currentSession ?: return@post
            val updated = cur.copy(status = KeepActiveStatus.PAUSED_CALL, shieldActive = false)
            currentSession = updated
            KeepActiveRegistry.update(updated)
            updateForegroundNotification(updated, System.currentTimeMillis())
        }
    }

    private enum class FinishReason { COMPLETED, USER_STOPPED, LOW_BATTERY }

    private fun finishSession(reason: FinishReason, batteryPercent: Int = 0) {
        val finished = currentSession
        currentSession = null
        pulseInFlight = false
        mainHandler.removeCallbacks(tickRunnable)
        KeepActiveRegistry.update(null)

        shieldOverlay?.dismiss()
        shieldOverlay = null
        releaseWakeLock()
        unregisterSafetyObservers()

        if (finished != null && reason != FinishReason.USER_STOPPED) {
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

            if (finished.lockOnFinish && OrbitAccessibilityService.isEnabled(this)) {
                mainHandler.postDelayed({
                    OrbitAccessibilityService.lockScreen()
                }, 450L)
            }
        }

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun ensureShieldOverlay(): PocketTouchShieldOverlay {
        return shieldOverlay ?: PocketTouchShieldOverlay(
            context = this,
            onUnlockRequested = { dismissShieldOnly() },
            onStopRequested = { finishSession(FinishReason.USER_STOPPED) }
        ).also { shieldOverlay = it }
    }

    private fun launchTargetPackage(pkg: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        } ?: return
        runCatching { startActivity(intent) }
    }

    @Suppress("DEPRECATION")
    private fun acquireBoundedWakeLock(durationMs: Long) {
        releaseWakeLock()
        val pm = getSystemService(PowerManager::class.java) ?: return
        val wl = pm.newWakeLock(
            PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE,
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
            ContextCompat.registerReceiver(this, systemReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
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

    private fun startForegroundCompat(notification: Notification) {
        ensureChannels()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                ONGOING_NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(ONGOING_NOTIF_ID, notification)
        }
    }

    private fun updateForegroundNotification(session: KeepActiveSession, nowMs: Long) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.notify(ONGOING_NOTIF_ID, buildOngoingNotification(session, nowMs)) }
    }

    private fun buildOngoingNotification(session: KeepActiveSession, nowMs: Long): Notification {
        ensureChannels()
        val remMin = ((session.remainingMs(nowMs) + 59_999L) / 60_000L).coerceAtLeast(1L)
        val statusText = when (session.status) {
            KeepActiveStatus.PAUSED_CALL -> "Paused for incoming call • ${remMin}m left"
            KeepActiveStatus.PAUSED_SWITCHED_APP -> "Paused (switched app) • Tap Resume • ${remMin}m left"
            KeepActiveStatus.RUNNING -> {
                val shieldLabel = if (session.shieldActive) "Pocket Shield ON" else "Screen Awake"
                "$shieldLabel • ${remMin}m left"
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
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(tickRunnable)
        shieldOverlay?.dismiss()
        shieldOverlay = null
        releaseWakeLock()
        unregisterSafetyObservers()
        KeepActiveRegistry.update(null)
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

        private const val CHANNEL_ONGOING = "orbit_keep_active_ongoing"
        private const val CHANNEL_DONE = "orbit_keep_active_done"
        private const val ONGOING_NOTIF_ID = 5910
        private const val DONE_NOTIF_ID = 5911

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
        ) {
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
            ContextCompat.startForegroundService(context, intent)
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
