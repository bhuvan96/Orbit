package com.orbit.launcher.edge

import com.orbit.launcher.ui.dp
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.color.DynamicColors
import com.orbit.launcher.AppGraph
import com.orbit.launcher.OrbitAccessibilityService
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.core.OrbitLog
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.PlaceCardActionType
import com.orbit.launcher.core.UsageAccessSource
import com.orbit.launcher.screenshot.ScreenshotHelper
import com.orbit.launcher.search.ClipboardItem
import com.orbit.launcher.smartspace.InstantPlaceCardEngine
import com.orbit.launcher.smartspace.PlacePassStore
import com.orbit.launcher.smartspace.SmartspacePrioritizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Event-driven coordinator for Orbit's Universal Edge Flick Overlay.
 *
 * Battery & privacy guarantees:
 * - Zero background services, zero polling loops, zero wake locks.
 * - Completely detaches its WindowManager views, dynamic BroadcastReceiver, and
 *   Accessibility foreground observer whenever disabled or missing overlay permission.
 */
class EdgeFlickController(
    context: Context,
    private val graph: AppGraph
) {
    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(WindowManager::class.java)
    private val powerManager = appContext.getSystemService(PowerManager::class.java)
    private val keyguardManager = appContext.getSystemService(KeyguardManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var handleView: EdgeFlickHandleView? = null
    private var handleParams: WindowManager.LayoutParams? = null
    private var panelOverlay: EdgePanelOverlay? = null
    private var pinCardOverlay: FloatingPinCardOverlay? = null
    private var multiPasteOverlay: MultiPasteQueueOverlay? = null
    private val appSwitchTracker = AppSwitchTracker()

    @Volatile
    private var orbitHomeVisible: Boolean = false

    @Volatile
    private var currentForegroundPackage: String? = null

    @Volatile
    private var lastSwitchableForegroundPackage: String? = null

    @Volatile
    private var lastSwitchableForegroundMs: Long = 0L

    private var receiverRegistered: Boolean = false
    private var foregroundObserverRegistered: Boolean = false
    private var pendingUnlockResyncRunnable: Runnable? = null
    private var unlockResyncAttempt: Int = 0

    private val foregroundObserver: (String) -> Unit = { pkg ->
        val nowMs = System.currentTimeMillis()
        currentForegroundPackage = pkg
        if (isSwitchableAppPackage(pkg)) {
            lastSwitchableForegroundPackage = pkg
            lastSwitchableForegroundMs = nowMs
            appSwitchTracker.recordForeground(
                packageName = pkg,
                nowMs = nowMs,
                orbitPackage = appContext.packageName,
                hiddenApps = graph.store.prefs.value.hiddenApps
            )
        }
        if (pkg != appContext.packageName &&
            !orbitHomeVisible &&
            panelOverlay?.isShowing != true &&
            handleView?.visibility != View.VISIBLE
        ) {
            syncState(previewPulse = false)
        }
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    cancelPendingUnlockResync()
                    panelOverlay?.dismiss(immediate = true)
                    pinCardOverlay?.setPrivacyHidden(true)
                    multiPasteOverlay?.setPrivacyHidden(true)
                    syncState(previewPulse = false)
                }
                Intent.ACTION_SCREEN_ON -> {
                    syncState(previewPulse = false)
                    if (!isPrivacyHiddenNow()) {
                        cancelPendingUnlockResync()
                    }
                }
                Intent.ACTION_USER_PRESENT -> {
                    cancelPendingUnlockResync()
                    syncState(previewPulse = false)
                    if (isPrivacyHiddenNow()) {
                        scheduleUnlockResyncIfStillLocked()
                    }
                }
                Intent.ACTION_CONFIGURATION_CHANGED -> {
                    syncState(previewPulse = false)
                }
            }
        }
    }

    internal val handleViewForTest: EdgeFlickHandleView?
        get() = handleView

    internal val isReceiverRegisteredForTest: Boolean
        get() = receiverRegistered

    fun setOrbitHomeVisible(visible: Boolean) {
        if (orbitHomeVisible == visible) return
        orbitHomeVisible = visible
        syncState(previewPulse = false)
    }

    fun syncState(previewPulse: Boolean = false) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { syncState(previewPulse) }
            return
        }

        val prefs = graph.store.prefs.value
        val canDraw = Settings.canDrawOverlays(appContext)
        if (!prefs.edgeFlickEnabled || !canDraw || windowManager == null) {
            teardown()
            return
        }

        ensureObserversRegistered()

        OrbitTheme.configure(prefs.accentPaletteMode, prefs.wallpaperLabelContrast)
        val themedCtx = DynamicColors.wrapContextIfAvailable(
            ContextThemeWrapper(appContext, R.style.Theme_Orbit_Settings)
        )
        val palette = OrbitTheme.resolve(themedCtx)
        val curvedInsetDp = if (com.orbit.launcher.core.OemCompatProfile.isCurvedEdgeSuspected()) 3 else 0

        val screenInteractive = powerManager?.isInteractive ?: true
        val keyguardLocked = keyguardManager?.isKeyguardLocked ?: false
        val privacyHidden = !screenInteractive || keyguardLocked
        pinCardOverlay?.setPrivacyHidden(privacyHidden)
        multiPasteOverlay?.setPrivacyHidden(privacyHidden)

        val shouldShow = EdgeFlickPolicy.shouldShowHandle(
            enabled = prefs.edgeFlickEnabled,
            canDrawOverlays = canDraw,
            screenInteractive = screenInteractive,
            keyguardLocked = keyguardLocked,
            orbitHomeVisible = orbitHomeVisible,
            panelOpen = panelOverlay?.isShowing == true,
            isLandscape = appContext.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE,
            hideInLandscape = prefs.edgeFlickHideInLandscape
        )

        val desiredWidth = appContext.dp(22 + curvedInsetDp)
        val desiredHeight = appContext.dp(EdgeFlickPolicy.clampHeightDp(prefs.edgeFlickHeightDp))
        val desiredGravity = Gravity.TOP or
            if (prefs.edgeFlickSide == EdgeSide.RIGHT) Gravity.END else Gravity.START
        val (screenH, topInset, bottomInset) = resolveScreenMetricsAndInsets()
        val desiredY = EdgeFlickPolicy.computeHandleY(
            screenHeightPx = screenH,
            handleHeightPx = desiredHeight,
            verticalPercent = prefs.edgeFlickVerticalPercent,
            topInsetPx = topInset,
            bottomInsetPx = bottomInset
        )

        val existing = handleView
        val existingLp = handleParams
        if (existing == null || existingLp == null) {
            attachHandleView(
                themedCtx = themedCtx,
                palette = palette,
                prefs = prefs,
                curvedInsetDp = curvedInsetDp,
                shouldShow = shouldShow,
                desiredWidth = desiredWidth,
                desiredHeight = desiredHeight,
                desiredGravity = desiredGravity,
                desiredY = desiredY,
                previewPulse = previewPulse
            )
        } else {
            existing.applyVisuals(
                palette = palette,
                side = prefs.edgeFlickSide,
                opacityPercent = prefs.edgeFlickOpacityPercent,
                cmdTabEnabled = prefs.edgeFlickCmdTabEnabled,
                curvedEdgeInsetDp = curvedInsetDp
            )
            val wasHidden = existing.visibility != View.VISIBLE
            val desiredVis = if (shouldShow) View.VISIBLE else View.GONE
            if (existing.visibility != desiredVis) {
                existing.visibility = desiredVis
                if (desiredVis == View.VISIBLE && wasHidden) {
                    existing.post { existing.updateGestureExclusion() }
                }
            }
            val needsLayoutUpdate = existingLp.width != desiredWidth ||
                existingLp.height != desiredHeight ||
                existingLp.gravity != desiredGravity ||
                existingLp.y != desiredY
            if (needsLayoutUpdate) {
                existingLp.width = desiredWidth
                existingLp.height = desiredHeight
                existingLp.gravity = desiredGravity
                existingLp.y = desiredY
                val updated = try {
                    windowManager.updateViewLayout(existing, existingLp)
                    true
                } catch (err: IllegalArgumentException) {
                    OrbitLog.w("EdgeFlick", "updateViewLayout failed, reattaching", err)
                    false
                } catch (err: Throwable) {
                    OrbitLog.w("EdgeFlick", "updateViewLayout threw", err)
                    true
                }
                if (!updated) {
                    handleView = null
                    handleParams = null
                    attachHandleView(
                        themedCtx = themedCtx,
                        palette = palette,
                        prefs = prefs,
                        curvedInsetDp = curvedInsetDp,
                        shouldShow = shouldShow,
                        desiredWidth = desiredWidth,
                        desiredHeight = desiredHeight,
                        desiredGravity = desiredGravity,
                        desiredY = desiredY,
                        previewPulse = previewPulse
                    )
                    return
                }
                existing.post { existing.updateGestureExclusion() }
            }
            if (previewPulse && shouldShow) {
                existing.pulseHighlight()
            }
        }
    }

    private fun attachHandleView(
        themedCtx: Context,
        palette: com.orbit.launcher.core.OrbitPalette,
        prefs: com.orbit.launcher.core.OrbitPrefs,
        curvedInsetDp: Int,
        shouldShow: Boolean,
        desiredWidth: Int,
        desiredHeight: Int,
        desiredGravity: Int,
        desiredY: Int,
        previewPulse: Boolean
    ) {
        val wm = windowManager ?: return
        val view = EdgeFlickHandleView(
            context = themedCtx,
            onTrigger = { openPanel(fromPreview = false) },
            onCmdTab = { performCmdTab() }
        ).apply {
            applyVisuals(
                palette = palette,
                side = prefs.edgeFlickSide,
                opacityPercent = prefs.edgeFlickOpacityPercent,
                cmdTabEnabled = prefs.edgeFlickCmdTabEnabled,
                curvedEdgeInsetDp = curvedInsetDp
            )
            visibility = if (shouldShow) View.VISIBLE else View.GONE
        }
        val lp = WindowManager.LayoutParams(
            desiredWidth,
            desiredHeight,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = desiredGravity
            x = 0
            y = desiredY
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        val added = OrbitLog.runLogged("EdgeFlick", "attachHandleView") {
            wm.addView(view, lp)
            true
        }.getOrDefault(false)
        if (added) {
            handleView = view
            handleParams = lp
            view.post { view.updateGestureExclusion() }
            if (previewPulse && shouldShow) {
                view.pulseHighlight()
            }
        }
    }

    fun openPanel(fromPreview: Boolean = false) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { openPanel(fromPreview) }
            return
        }
        if (!Settings.canDrawOverlays(appContext) || windowManager == null) return
        if (panelOverlay?.isShowing == true) return

        val prefs = graph.store.prefs.value
        val nowMs = System.currentTimeMillis()
        if (!fromPreview) {
            hydrateSwitchTrackerFromUsageIfNeeded(nowMs)
        }
        val fgPkg = if (fromPreview) {
            appContext.packageName
        } else if (OrbitAccessibilityService.isRunning()) {
            currentForegroundPackage ?: appSwitchTracker.currentAppPackage(prefs.hiddenApps)
        } else {
            appSwitchTracker.currentAppPackage(prefs.hiddenApps) ?: currentForegroundPackage
        }
        val splitSuggestion = if (prefs.edgeFlickSplitNudgeEnabled && !fromPreview) {
            appSwitchTracker.activeSplitSuggestion(
                currentForegroundPackage = fgPkg,
                hiddenApps = prefs.hiddenApps,
                orbitPackage = appContext.packageName,
                nowMs = nowMs
            )
        } else {
            null
        }

        val overlay = EdgePanelOverlay(
            context = appContext,
            graph = graph,
            onDismissed = {
                panelOverlay = null
                syncState(previewPulse = false)
            },
            splitSuggestion = splitSuggestion,
            onLaunchSplitPair = { appA, appB -> launchSplitScreenPair(appA, appB) },
            onDismissSplitPair = { appA, appB ->
                appSwitchTracker.dismissPair(appA, appB, System.currentTimeMillis())
            },
            onPinText = { title, text -> pinTextCard(title, text) },
            onPinLatestScreenshot = { pinLatestScreenshot() },
            onStartMultiPasteQueue = { items -> startMultiPasteQueue(items) },
            canPinScreenshot = ScreenshotHelper.hasMediaReadPermission(appContext),
            onSavePlaceCaptureScreen = { placeName, targetPackage, matchAnyBranch ->
                savePlaceCaptureScreen(placeName, targetPackage, matchAnyBranch)
            },
            onSavePlaceAppOrShortcut = { placeName, targetPackage, shortcutId, shortcutLabel, matchAnyBranch ->
                savePlaceAppOrShortcut(placeName, targetPackage, shortcutId, shortcutLabel, matchAnyBranch)
            },
            onAddPlaceBranchHere = { existingCardId ->
                addPlaceBranchHere(existingCardId)
            }
        )
        panelOverlay = overlay
        syncState(previewPulse = false)
        if (!overlay.show(currentForegroundPackage = fgPkg)) {
            panelOverlay = null
            syncState(previewPulse = false)
        }
    }

    fun performCmdTab() {
        val prefs = graph.store.prefs.value
        if (!prefs.edgeFlickCmdTabEnabled) return

        val nowMs = System.currentTimeMillis()
        ioScope.launch {
            val usage = hydrateSwitchTrackerFromUsageIfNeeded(nowMs, forceRefresh = true)
            mainHandler.post {
                val hiddenApps = graph.store.prefs.value.hiddenApps
                val hiddenPkgs = SmartspacePrioritizer.extractHiddenPackages(hiddenApps)
                val (trackerCurr, trackerPrev) = appSwitchTracker.lastTwoPackages(hiddenApps)
                val storeRecentPkgs = graph.store.recentLaunches.value
                    .asSequence()
                    .filter { it !in hiddenApps }
                    .map { it.substringBefore('/').substringBefore('|').trim() }
                    .filter { pkg -> isSwitchableAppPackage(pkg) && pkg !in hiddenPkgs }
                    .toList()

                val resolution = EdgeFlickPolicy.resolveCmdTabTarget(
                    accessibilityPkg = lastSwitchableForegroundPackage?.takeIf { it !in hiddenPkgs },
                    accessibilityMs = lastSwitchableForegroundMs,
                    usageTimelineLatestPkg = usage.latestTimelinePkg,
                    usageTimelineLatestMs = usage.latestTimelineMs,
                    trackerCurrentPkg = trackerCurr,
                    trackerPreviousPkg = trackerPrev,
                    usageOrderedRecentsMostRecentFirst = usage.orderedRecentsMostRecentFirst,
                    storeRecentPackagesMostRecentFirst = storeRecentPkgs
                )
                val targetPkg = resolution.targetPackage

                if (targetPkg == null) {
                    val msg = if (!UsageAccessSource.hasPermission(appContext)) {
                        if (!OrbitAccessibilityService.isRunning()) {
                            "Grant Usage Access or Orbit Accessibility for Edge Cmd+Tab"
                        } else {
                            "Grant Usage Access for Edge Cmd+Tab"
                        }
                    } else {
                        "Switch between two apps once to use Edge Cmd+Tab"
                    }
                    Toast.makeText(appContext, msg, Toast.LENGTH_SHORT).show()
                    return@post
                }

                val entry = findLaunchEntry(targetPkg, hiddenApps)
                val switched = if (entry != null) {
                    graph.appLauncher.launchFromOverlay(entry)
                } else {
                    val launchIntent = appContext.packageManager.getLaunchIntentForPackage(targetPkg)?.apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                    }
                    launchIntent != null && graph.appLauncher.safeStartIntent(launchIntent)
                }

                if (switched) {
                    appSwitchTracker.recordForeground(
                        packageName = targetPkg,
                        nowMs = nowMs,
                        orbitPackage = appContext.packageName,
                        hiddenApps = hiddenApps
                    )
                    currentForegroundPackage = targetPkg
                    lastSwitchableForegroundPackage = targetPkg
                    lastSwitchableForegroundMs = nowMs
                } else {
                    Toast.makeText(appContext, R.string.ws_unable_to_switch_to_previous_app, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun launchSplitScreenPair(appAPkg: String, appBPkg: String) {
        appSwitchTracker.dismissPair(appAPkg, appBPkg, System.currentTimeMillis())
        val partnerPkg = if (currentForegroundPackage == appAPkg) appBPkg else appAPkg
        val toggled = OrbitAccessibilityService.toggleSplitScreen()
        val partnerIntent = buildSplitPartnerIntent(partnerPkg)

        if (toggled && partnerIntent != null) {
            mainHandler.postDelayed({
                graph.appLauncher.safeStartIntent(partnerIntent)
            }, 360L)
        } else if (!OrbitAccessibilityService.isRunning()) {
            Toast.makeText(appContext, R.string.ws_enable_orbit_accessibility_for_split_screen, Toast.LENGTH_SHORT).show()
        } else if (partnerIntent != null) {
            graph.appLauncher.safeStartIntent(partnerIntent)
        }
    }

    fun pinTextCard(title: String, text: String) {
        val clean = text.trim()
        if (clean.isEmpty() || !Settings.canDrawOverlays(appContext)) return
        pinCardOverlay?.dismiss(immediate = true)
        val side = graph.store.prefs.value.edgeFlickSide
        val card = FloatingPinCardOverlay(appContext) {
            pinCardOverlay = null
        }
        pinCardOverlay = card
        if (!card.show(FloatingPinCardOverlay.PinContent.TextPin(title, clean), side, isPrivacyHiddenNow())) {
            pinCardOverlay = null
        }
    }

    fun pinLatestScreenshot() {
        if (!ScreenshotHelper.hasMediaReadPermission(appContext)) {
            Toast.makeText(appContext, R.string.ws_grant_photos_permission_in_settings_to_pin_s, Toast.LENGTH_SHORT).show()
            return
        }
        if (!Settings.canDrawOverlays(appContext)) return

        ioScope.launch {
            val latestUri = queryLatestScreenshotUri(maxAgeSec = 1800L)
            val bmp = latestUri?.let { ScreenshotHelper.loadThumbnail(appContext, it, maxPx = 720) }
            mainHandler.post {
                val prefs = graph.store.prefs.value
                if (!prefs.edgeFlickEnabled || !Settings.canDrawOverlays(appContext)) {
                    if (bmp != null && !bmp.isRecycled) bmp.recycle()
                    return@post
                }
                if (bmp == null) {
                    Toast.makeText(appContext, R.string.ws_no_recent_screenshot_found, Toast.LENGTH_SHORT).show()
                    return@post
                }
                pinCardOverlay?.dismiss(immediate = true)
                val card = FloatingPinCardOverlay(appContext) {
                    pinCardOverlay = null
                }
                pinCardOverlay = card
                if (!card.show(
                        FloatingPinCardOverlay.PinContent.ImagePin("Screenshot", bmp),
                        prefs.edgeFlickSide,
                        isPrivacyHiddenNow()
                    )
                ) {
                    pinCardOverlay = null
                }
            }
        }
    }

    fun startMultiPasteQueue(items: List<ClipboardItem>) {
        val texts = items
            .asSequence()
            .map { it.text.trim() }
            .filter { it.isNotEmpty() }
            .take(MultiPasteQueueState.MAX_ITEMS)
            .toList()
        if (texts.size < 2 || !Settings.canDrawOverlays(appContext)) return

        appContext.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("Queue Clip 1", texts[0]))
        Toast.makeText(
            appContext,
            "Copied 1/${texts.size} — tap Next pill to copy more",
            Toast.LENGTH_SHORT
        ).show()

        multiPasteOverlay?.dismiss(immediate = true)
        val overlay = MultiPasteQueueOverlay(appContext) {
            multiPasteOverlay = null
        }
        multiPasteOverlay = overlay
        if (!overlay.show(texts, graph.store.prefs.value.edgeFlickSide, isPrivacyHiddenNow())) {
            multiPasteOverlay = null
        }
    }

    private fun savePlaceCaptureScreen(
        placeName: String,
        targetPackage: String,
        matchAnyBranch: Boolean
    ) {
        if (!OrbitAccessibilityService.isRunning()) {
            Toast.makeText(
                appContext,
                "Enable Orbit Accessibility to capture screen pass",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val cleanName = placeName.trim().ifBlank { targetPackage.trim().ifBlank { "Saved Place" } }
        val locationFix = InstantPlaceCardEngine.readPassiveLocation(appContext)
        val hasFine = InstantPlaceCardEngine.hasFineLocationPermission(appContext)

        // Wait ~280ms so EdgePanelOverlay and its dim scrim are completely gone before capturing.
        mainHandler.postDelayed({
            OrbitAccessibilityService.captureScreenBitmap { result ->
                when (result) {
                    is OrbitAccessibilityService.ScreenCaptureResult.Success -> {
                        val bmp = result.bitmap
                        val cardId = UUID.randomUUID().toString()
                        ioScope.launch {
                            val fileName = try {
                                PlacePassStore.savePassBitmap(appContext, cardId, bmp)
                            } finally {
                                if (!bmp.isRecycled) bmp.recycle()
                            }
                            mainHandler.post {
                                if (fileName == null) {
                                    Toast.makeText(appContext, R.string.ws_unable_to_save_captured_pass, Toast.LENGTH_SHORT).show()
                                    return@post
                                }
                                val card = InstantPlaceCardEngine.buildQuickSaveCard(
                                    id = cardId,
                                    name = cleanName,
                                    location = locationFix,
                                    hasFineLocation = hasFine,
                                    actionType = PlaceCardActionType.PASS_IMAGE,
                                    targetPackage = targetPackage,
                                    passImageFileName = fileName,
                                    matchAnyBranchOnline = matchAnyBranch
                                )
                                graph.store.upsertPlaceCard(card)
                                Toast.makeText(
                                    appContext,
                                    "Saved Instant Place: ${card.name} (Pass captured)",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                    is OrbitAccessibilityService.ScreenCaptureResult.Failure -> {
                        val msg = if (result.isSecureWindow) {
                            "App blocks screen capture — tap Open App instead"
                        } else {
                            result.reason
                        }
                        Toast.makeText(appContext, msg, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }, 280L)
    }

    private fun savePlaceAppOrShortcut(
        placeName: String,
        targetPackage: String,
        shortcutId: String,
        shortcutLabel: String,
        matchAnyBranch: Boolean
    ) {
        val cleanName = placeName.trim().ifBlank { targetPackage.trim().ifBlank { "Saved Place" } }
        val locationFix = InstantPlaceCardEngine.readPassiveLocation(appContext)
        val hasFine = InstantPlaceCardEngine.hasFineLocationPermission(appContext)
        val card = InstantPlaceCardEngine.buildQuickSaveCard(
            name = cleanName,
            location = locationFix,
            hasFineLocation = hasFine,
            actionType = PlaceCardActionType.APP,
            targetPackage = targetPackage,
            targetShortcutId = shortcutId,
            targetShortcutLabel = shortcutLabel,
            matchAnyBranchOnline = matchAnyBranch
        )
        graph.store.upsertPlaceCard(card)
        val suffix = if (card.targetShortcutId.isNotBlank()) {
            "Shortcut: ${card.targetShortcutLabel.ifBlank { card.targetPackage }}"
        } else {
            "Open App"
        }
        Toast.makeText(appContext, "Saved Instant Place: ${card.name} ($suffix)", Toast.LENGTH_SHORT).show()
    }

    private fun addPlaceBranchHere(existingCardId: String) {
        val existing = graph.store.placeCards.value.firstOrNull { it.id == existingCardId } ?: return
        val fix = InstantPlaceCardEngine.readPassiveLocation(appContext)
        if (fix == null) {
            Toast.makeText(appContext, R.string.ws_no_location_fix_available_yet, Toast.LENGTH_SHORT).show()
            return
        }
        val updated = InstantPlaceCardEngine.appendBranchPinIfDistinct(
            existing = existing,
            lat = fix.latitude,
            lon = fix.longitude
        )
        if (updated == existing) {
            Toast.makeText(appContext, "This location is already saved on ${existing.name}", Toast.LENGTH_SHORT).show()
            return
        }
        graph.store.upsertPlaceCard(updated)
        Toast.makeText(appContext, "Added branch to ${existing.name}", Toast.LENGTH_SHORT).show()
    }

    fun trimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND &&
            pinCardOverlay?.isImagePin() == true
        ) {
            pinCardOverlay?.dismiss(immediate = true)
            pinCardOverlay = null
        }
    }

    private fun cancelPendingUnlockResync() {
        pendingUnlockResyncRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingUnlockResyncRunnable = null
        unlockResyncAttempt = 0
    }

    private fun scheduleUnlockResyncIfStillLocked() {
        if (!isPrivacyHiddenNow()) {
            cancelPendingUnlockResync()
            return
        }
        val attempt = unlockResyncAttempt
        if (attempt >= UNLOCK_RESYNC_DELAYS_MS.size) {
            pendingUnlockResyncRunnable = null
            unlockResyncAttempt = 0
            return
        }
        pendingUnlockResyncRunnable?.let { mainHandler.removeCallbacks(it) }
        unlockResyncAttempt = attempt + 1
        val runnable = Runnable {
            pendingUnlockResyncRunnable = null
            syncState(previewPulse = false)
            if (isPrivacyHiddenNow()) {
                scheduleUnlockResyncIfStillLocked()
            } else {
                unlockResyncAttempt = 0
            }
        }
        pendingUnlockResyncRunnable = runnable
        mainHandler.postDelayed(runnable, UNLOCK_RESYNC_DELAYS_MS[attempt])
    }

    private fun teardown() {
        cancelPendingUnlockResync()
        mainHandler.removeCallbacksAndMessages(null)
        ioScope.coroutineContext.cancelChildren()
        panelOverlay?.dismiss(immediate = true)
        panelOverlay = null
        pinCardOverlay?.dismiss(immediate = true)
        pinCardOverlay = null
        multiPasteOverlay?.dismiss(immediate = true)
        multiPasteOverlay = null
        currentForegroundPackage = null
        lastSwitchableForegroundPackage = null
        lastSwitchableForegroundMs = 0L
        appSwitchTracker.clear()
        handleView?.let { v ->
            runCatching { windowManager?.removeViewImmediate(v) }
        }
        handleView = null
        handleParams = null
        unregisterObservers()
    }

    private fun ensureObserversRegistered() {
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_CONFIGURATION_CHANGED)
            }
            runCatching {
                // ACTION_USER_PRESENT is dispatched by com.android.systemui (not system_server),
                // so Android 13-15 silently drop it for RECEIVER_NOT_EXPORTED receivers.
                // All four actions are Android protected system broadcasts.
                ContextCompat.registerReceiver(
                    appContext,
                    stateReceiver,
                    filter,
                    ContextCompat.RECEIVER_EXPORTED
                )
                receiverRegistered = true
            }
        }
        if (!foregroundObserverRegistered) {
            OrbitAccessibilityService.addForegroundObserver(foregroundObserver)
            currentForegroundPackage = OrbitAccessibilityService.currentForegroundPackage()
            currentForegroundPackage?.let { pkg ->
                if (isSwitchableAppPackage(pkg)) {
                    val nowMs = System.currentTimeMillis()
                    lastSwitchableForegroundPackage = pkg
                    lastSwitchableForegroundMs = nowMs
                    appSwitchTracker.recordForeground(
                        packageName = pkg,
                        nowMs = nowMs,
                        orbitPackage = appContext.packageName,
                        hiddenApps = graph.store.prefs.value.hiddenApps
                    )
                }
            }
            foregroundObserverRegistered = true
        }
    }

    private fun unregisterObservers() {
        if (receiverRegistered) {
            runCatching { appContext.unregisterReceiver(stateReceiver) }
            receiverRegistered = false
        }
        if (foregroundObserverRegistered) {
            OrbitAccessibilityService.removeForegroundObserver(foregroundObserver)
            foregroundObserverRegistered = false
        }
    }

    private fun isSwitchableAppPackage(pkg: String): Boolean {
        val clean = pkg.trim()
        if (clean.isEmpty() || clean == appContext.packageName) return false
        if (clean in NON_SWITCHABLE_SYSTEM_PACKAGES) return false
        val snapshot = graph.catalog.snapshot.value
        if (snapshot.apps.isNotEmpty()) {
            return clean in snapshot.packageSet
        }
        return appContext.packageManager.getLaunchIntentForPackage(clean) != null
    }

    private data class UsageHydrationSnapshot(
        val latestTimelinePkg: String? = null,
        val latestTimelineMs: Long = 0L,
        val orderedRecentsMostRecentFirst: List<String> = emptyList()
    )

    private fun hydrateSwitchTrackerFromUsageIfNeeded(
        nowMs: Long = System.currentTimeMillis(),
        forceRefresh: Boolean = false
    ): UsageHydrationSnapshot {
        val hiddenApps = graph.store.prefs.value.hiddenApps
        val hiddenPkgs = SmartspacePrioritizer.extractHiddenPackages(hiddenApps)
        val accessibilityRunning = OrbitAccessibilityService.isRunning()
        if (!forceRefresh &&
            accessibilityRunning &&
            appSwitchTracker.previousAppPackage(lastSwitchableForegroundPackage, hiddenApps) != null
        ) {
            return UsageHydrationSnapshot()
        }
        if (!UsageAccessSource.hasPermission(appContext)) return UsageHydrationSnapshot()

        val timeline = UsageAccessSource.getRecentResumeTimeline(
            context = appContext,
            ownPackage = appContext.packageName,
            lookbackMs = 2L * 60L * 60L * 1000L,
            nowMs = nowMs
        )
            .asSequence()
            .filter { isSwitchableAppPackage(it.packageName) && it.packageName !in hiddenPkgs }
            .map { it.packageName to it.timestampMs }
            .toList()

        if (timeline.isNotEmpty()) {
            appSwitchTracker.syncFromTimeline(
                events = timeline,
                nowMs = nowMs,
                orbitPackage = appContext.packageName,
                hiddenApps = hiddenApps
            )
        }

        val orderedRecents = LinkedHashSet<String>()
        for (i in timeline.lastIndex downTo 0) {
            orderedRecents.add(timeline[i].first)
        }
        val latestTimeline = timeline.maxByOrNull { it.second }

        val currentHydrated = appSwitchTracker.currentAppPackage(hiddenApps)
        val activeForFallback = latestTimeline?.first
            ?: lastSwitchableForegroundPackage?.takeIf { it !in hiddenPkgs }
            ?: currentHydrated
        if (orderedRecents.size < 2 || appSwitchTracker.previousAppPackage(activeForFallback, hiddenApps) == null) {
            val fallbackEntries = UsageAccessSource.getRecentForegroundEntries(
                context = appContext,
                ownPackage = appContext.packageName,
                nowMs = nowMs,
                limit = 12,
                force = true
            )
                .asSequence()
                .filter { isSwitchableAppPackage(it.packageName) && it.packageName !in hiddenPkgs }
                .toList()
            for (entry in fallbackEntries) {
                orderedRecents.add(entry.packageName)
            }
            if (orderedRecents.isNotEmpty()) {
                appSwitchTracker.backfillPreviousAppIfMissing(
                    recentMostRecentFirst = orderedRecents.toList(),
                    activeForeground = activeForFallback,
                    orbitPackage = appContext.packageName,
                    hiddenApps = hiddenApps
                )
            }
        }

        if (!accessibilityRunning || lastSwitchableForegroundPackage == null) {
            val fallbackCurrent = latestTimeline?.first ?: appSwitchTracker.currentAppPackage(hiddenApps)
            if (fallbackCurrent != null) {
                currentForegroundPackage = fallbackCurrent
                lastSwitchableForegroundPackage = fallbackCurrent
                lastSwitchableForegroundMs = latestTimeline?.second ?: nowMs
            }
        }

        return UsageHydrationSnapshot(
            latestTimelinePkg = latestTimeline?.first,
            latestTimelineMs = latestTimeline?.second ?: 0L,
            orderedRecentsMostRecentFirst = orderedRecents.toList()
        )
    }

    private fun isPrivacyHiddenNow(): Boolean {
        val interactive = powerManager?.isInteractive ?: true
        val locked = keyguardManager?.isKeyguardLocked ?: false
        return !interactive || locked
    }

    private fun findLaunchEntry(pkg: String, hiddenApps: Set<String>): AppEntry? {
        return graph.catalog.snapshot.value.apps.firstOrNull { app ->
            app.key.packageName == pkg && app.key.storageKey !in hiddenApps
        }
    }

    private fun buildSplitPartnerIntent(pkg: String): Intent? {
        val entry = findLaunchEntry(pkg, graph.store.prefs.value.hiddenApps)
        if (entry != null) {
            return Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                component = entry.componentName
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or
                        Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                )
            }
        }
        return appContext.packageManager.getLaunchIntentForPackage(pkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
        }
    }

    private fun queryLatestScreenshotUri(maxAgeSec: Long): Uri? {
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.RELATIVE_PATH,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.IS_PENDING,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.DATE_MODIFIED
        )
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"
        val nowSec = System.currentTimeMillis() / 1000L
        return runCatching {
            appContext.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                sortOrder
            )?.use { cursor ->
                val idxId = cursor.getColumnIndex(MediaStore.Images.Media._ID)
                val idxName = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                val idxPath = cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
                val idxBucket = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val idxPending = cursor.getColumnIndex(MediaStore.Images.Media.IS_PENDING)
                val idxAdded = cursor.getColumnIndex(MediaStore.Images.Media.DATE_ADDED)
                val idxModified = cursor.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)

                var checked = 0
                while (cursor.moveToNext() && checked < 8) {
                    checked++
                    val id = if (idxId >= 0) cursor.getLong(idxId) else continue
                    val name = if (idxName >= 0) cursor.getString(idxName) else null
                    val relPath = if (idxPath >= 0) cursor.getString(idxPath) else null
                    val bucket = if (idxBucket >= 0) cursor.getString(idxBucket) else null
                    val pending = if (idxPending >= 0) cursor.getInt(idxPending) else 0
                    val addedSec = if (idxAdded >= 0) cursor.getLong(idxAdded) else 0L
                    val modifiedSec = if (idxModified >= 0) cursor.getLong(idxModified) else 0L

                    if (!ScreenshotHelper.isScreenshotMetadata(relPath, bucket, name)) continue
                    if (!ScreenshotHelper.isFreshScreenshot(pending, addedSec, modifiedSec, nowSec, maxAgeSec)) {
                        continue
                    }
                    return@use ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                }
                null
            }
        }.getOrNull()
    }

    private fun resolveScreenMetricsAndInsets(): Triple<Int, Int, Int> {
        val metrics = windowManager?.currentWindowMetrics
        if (metrics != null) {
            val h = metrics.bounds.height()
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            return Triple(h, insets.top, insets.bottom)
        }
        val dm = appContext.resources.displayMetrics
        return Triple(dm.heightPixels, appContext.dp(32), appContext.dp(32))
    }


    companion object {
        private val UNLOCK_RESYNC_DELAYS_MS = longArrayOf(180L, 450L)

        private val NON_SWITCHABLE_SYSTEM_PACKAGES = setOf(
            "com.android.systemui",
            "android"
        ) + OrbitAccessibilityService.SYSTEM_LAUNCHER_RECENTS_PACKAGES
    }
}
