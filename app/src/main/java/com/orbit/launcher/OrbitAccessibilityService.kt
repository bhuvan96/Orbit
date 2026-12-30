package com.orbit.launcher

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.orbit.launcher.core.UsageAccessSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Minimal AccessibilityService used exclusively for biometric-safe screen lock,
 * system global actions (Home, Notifications, Recents, Screenshot), package-name-only
 * foreground awareness (zero window content read), and gentle Keep-Active micro-scroll pulses.
 */
class OrbitAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingGestureComplete: ((Boolean) -> Unit)? = null
    private var hasStandaloneGeminiCached: Boolean? = null
    private var lastBardForegroundMs: Long = 0L

    override fun onServiceConnected() {
        instance = this
        hasStandaloneGeminiCached = null
        lastBardForegroundMs = 0L
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString()?.trim().orEmpty()
        val cls = event.className?.toString()?.trim().orEmpty()
        if (shouldIgnoreWindowStateEvent(pkg, cls, packageName)) return

        val nowMs = System.currentTimeMillis()
        val mapGemini = hasStandaloneGeminiCached ?: runCatching {
            packageManager.getLaunchIntentForPackage(UsageAccessSource.GEMINI_APP_PACKAGE) != null
        }.getOrDefault(false).also { hasStandaloneGeminiCached = it }

        if (pkg == UsageAccessSource.GEMINI_APP_PACKAGE) {
            lastBardForegroundMs = nowMs
        }
        val effectivePkg = resolveEffectiveForegroundPackage(
            packageName = pkg,
            className = cls,
            mapGeminiToStandalone = mapGemini,
            lastBardForegroundMs = lastBardForegroundMs,
            nowMs = nowMs
        )
        if (effectivePkg != UsageAccessSource.GEMINI_APP_PACKAGE) {
            lastBardForegroundMs = 0L
        }

        if (_foregroundPackage.value != effectivePkg) {
            _foregroundPackage.value = effectivePkg
            foregroundListener?.invoke(effectivePkg)
            for (observer in foregroundObservers) {
                observer.invoke(effectivePkg)
            }
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        finishPendingGesture(false)
        hasStandaloneGeminiCached = null
        lastBardForegroundMs = 0L
        _foregroundPackage.value = null
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun finishPendingGesture(success: Boolean) {
        val cb = pendingGestureComplete ?: return
        pendingGestureComplete = null
        cb.invoke(success)
    }

    private fun performSafeMicroScrollInternal(onComplete: ((Boolean) -> Unit)?) {
        // Complete any previously interrupted callback cleanly before starting a new gesture
        finishPendingGesture(false)
        pendingGestureComplete = onComplete

        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat().coerceAtLeast(360f)
        val h = dm.heightPixels.toFloat().coerceAtLeast(640f)
        val density = dm.density.coerceAtLeast(1f)
        val x = w * 0.50f
        val deltaY = (42f * density).coerceIn(48f, h * 0.08f)
        val startY = (h * 0.54f).coerceIn(h * 0.30f, h * 0.70f)
        val upY = (startY - deltaY).coerceAtLeast(h * 0.25f)

        val downStroke = Path().apply {
            moveTo(x, startY)
            lineTo(x, upY)
        }
        val firstGesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(downStroke, 0L, 260L))
            .build()

        val dispatchedFirst = runCatching {
            dispatchGesture(firstGesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    mainHandler.postDelayed({
                        val returnStroke = Path().apply {
                            moveTo(x, upY)
                            lineTo(x, startY)
                        }
                        val secondGesture = GestureDescription.Builder()
                            .addStroke(GestureDescription.StrokeDescription(returnStroke, 0L, 260L))
                            .build()
                        val dispatchedSecond = runCatching {
                            dispatchGesture(secondGesture, object : GestureResultCallback() {
                                override fun onCompleted(gestureDescription: GestureDescription?) {
                                    finishPendingGesture(true)
                                }

                                override fun onCancelled(gestureDescription: GestureDescription?) {
                                    finishPendingGesture(false)
                                }
                            }, mainHandler)
                        }.getOrDefault(false)
                        if (!dispatchedSecond) {
                            finishPendingGesture(false)
                        }
                    }, 220L)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    finishPendingGesture(false)
                }
            }, mainHandler)
        }.getOrDefault(false)

        if (!dispatchedFirst) {
            finishPendingGesture(false)
        }
    }

    sealed class ScreenCaptureResult {
        data class Success(val bitmap: Bitmap) : ScreenCaptureResult()
        data class Failure(val reason: String, val isSecureWindow: Boolean = false) : ScreenCaptureResult()
    }

    companion object {
        /**
         * Stock system launchers / Recents overview providers that surface when opening Android
         * Recents or system gestures. Ignored here so Recents transitions never trigger Mindful Pause,
         * Compulsive Check Guard, or corrupt Cmd+Tab / Keep-Active foreground tracking.
         */
        internal val SYSTEM_LAUNCHER_RECENTS_PACKAGES = setOf(
            "com.google.android.apps.nexuslauncher",
            "com.android.launcher3",
            "com.android.launcher",
            "com.sec.android.app.launcher",
            "com.oneplus.launcher",
            "com.oplus.launcher",
            "com.nothing.launcher",
            "com.miui.home",
            "com.mi.android.globallauncher",
            "com.oppo.launcher",
            "com.bbk.launcher2",
            "com.motorola.launcher3",
            "com.sonymobile.home",
            "com.asus.launcher",
            "com.huawei.android.launcher",
            "com.hihonor.android.launcher"
        )

        private val IGNORED_OVERLAY_PACKAGES = setOf(
            "android",
            "com.android.systemui",
            "com.google.android.as",
            "com.google.android.as.oss",
            "com.google.android.inputmethod.latin",
            "com.samsung.android.honeyboard",
            "com.touchtype.swiftkey",
            "com.android.inputmethod.latin",
            "com.samsung.android.app.cocktailbarservice",
            "com.oplus.smartsidebar",
            "com.miui.freeform",
            "com.miui.securitycenter",
            "com.samsung.android.biometrics.app.setting",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller"
        ) + SYSTEM_LAUNCHER_RECENTS_PACKAGES

        /**
         * Filters out transient system overlays (rotation, Screen Attention, IME, SystemUI)
         * and Orbit's own non-Activity overlay views (such as PocketTouchShieldOverlay) so
         * tilting or re-laying out the shield never looks like switching away from the active app.
         */
        internal fun shouldIgnoreWindowStateEvent(
            packageName: String,
            className: String,
            orbitPackage: String
        ): Boolean {
            if (packageName.isBlank()) return true
            if (packageName in IGNORED_OVERLAY_PACKAGES) return true
            if (packageName == orbitPackage) {
                if (className.isBlank()) return true
                if (className.startsWith("android.widget.") ||
                    className.startsWith("android.view.") ||
                    className.contains("PocketTouchShield") ||
                    className.contains("ShieldRootView") ||
                    className.contains("EdgeFlickHandleView") ||
                    className.contains("EdgeFlickPanelRootView") ||
                    className.contains("FloatingPinCardRootView") ||
                    className.contains("MultiPastePillRootView")
                ) {
                    return true
                }
            }
            return false
        }

        internal fun resolveEffectiveForegroundPackage(
            packageName: String,
            className: String,
            mapGeminiToStandalone: Boolean,
            lastBardForegroundMs: Long,
            nowMs: Long
        ): String {
            if (mapGeminiToStandalone && packageName == UsageAccessSource.GOOGLE_APP_PACKAGE) {
                val explicitSearch = UsageAccessSource.isExplicitGoogleSearchActivity(className)
                val explicitGemini = UsageAccessSource.isHostedGeminiActivity(className)
                val fromHandoff = lastBardForegroundMs > 0L &&
                    (nowMs - lastBardForegroundMs) in 0L..UsageAccessSource.GEMINI_HANDOFF_WINDOW_MS
                if (!explicitSearch && (explicitGemini || fromHandoff)) {
                    return UsageAccessSource.GEMINI_APP_PACKAGE
                }
            }
            return packageName
        }

        @Volatile
        private var instance: OrbitAccessibilityService? = null

        private val _foregroundPackage = MutableStateFlow<String?>(null)
        val foregroundPackage: StateFlow<String?> = _foregroundPackage.asStateFlow()

        @Volatile
        var foregroundListener: ((String) -> Unit)? = null

        private val foregroundObservers = CopyOnWriteArraySet<(String) -> Unit>()

        fun addForegroundObserver(observer: (String) -> Unit) {
            foregroundObservers.add(observer)
        }

        fun removeForegroundObserver(observer: (String) -> Unit) {
            foregroundObservers.remove(observer)
        }

        fun currentForegroundPackage(): String? = _foregroundPackage.value

        fun isRunning(): Boolean = instance != null

        fun lockScreen(): Boolean {
            return instance?.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) == true
        }

        fun goHome(): Boolean {
            return instance?.performGlobalAction(GLOBAL_ACTION_HOME) == true
        }

        fun expandNotifications(): Boolean {
            return instance?.performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS) == true
        }

        fun expandQuickSettings(): Boolean {
            return instance?.performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS) == true
        }

        fun openRecents(): Boolean {
            return instance?.performGlobalAction(GLOBAL_ACTION_RECENTS) == true
        }

        fun takeScreenshot(): Boolean {
            return instance?.performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT) == true
        }

        fun toggleSplitScreen(): Boolean {
            return instance?.performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN) == true
        }

        fun captureScreenBitmap(onResult: (ScreenCaptureResult) -> Unit) {
            val svc = instance
            if (svc == null) {
                onResult(ScreenCaptureResult.Failure("Orbit Accessibility is not enabled"))
                return
            }
            val started = runCatching {
                svc.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    SCREENSHOT_EXECUTOR,
                    object : TakeScreenshotCallback {
                        private fun postResult(result: ScreenCaptureResult) {
                            svc.mainHandler.post { onResult(result) }
                        }

                        override fun onSuccess(screenshot: ScreenshotResult) {
                            val buffer = screenshot.hardwareBuffer
                            val softBitmap = try {
                                val hw = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                                    ?: return postResult(ScreenCaptureResult.Failure("Unable to decode captured screen"))
                                try {
                                    hw.copy(Bitmap.Config.ARGB_8888, false)
                                } finally {
                                    if (!hw.isRecycled) hw.recycle()
                                }
                            } catch (t: Throwable) {
                                postResult(ScreenCaptureResult.Failure(t.message ?: "Screen capture failed"))
                                return
                            } finally {
                                runCatching { buffer.close() }
                            }
                            if (softBitmap != null) {
                                postResult(ScreenCaptureResult.Success(softBitmap))
                            } else {
                                postResult(ScreenCaptureResult.Failure("Unable to copy screen bitmap"))
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            val isSecure = errorCode == ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
                            val msg = if (isSecure) {
                                "This app blocks screen capture (protected screen)"
                            } else {
                                "Screen capture unavailable (code $errorCode)"
                            }
                            postResult(ScreenCaptureResult.Failure(msg, isSecureWindow = isSecure))
                        }
                    }
                )
                true
            }.getOrDefault(false)
            if (!started) {
                onResult(ScreenCaptureResult.Failure("Screen capture failed to start"))
            }
        }

        private val SCREENSHOT_EXECUTOR = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "orbit-a11y-shot").apply { isDaemon = true }
        }

        fun dispatchSafeMicroScroll(onComplete: ((Boolean) -> Unit)? = null): Boolean {
            val svc = instance ?: return false
            svc.mainHandler.post { svc.performSafeMicroScrollInternal(onComplete) }
            return true
        }

        fun isEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val target = ComponentName(context, OrbitAccessibilityService::class.java).flattenToString()
            return enabled.split(':').any { it.equals(target, ignoreCase = true) }
        }
    }
}
