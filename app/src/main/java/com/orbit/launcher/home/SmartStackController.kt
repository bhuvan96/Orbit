package com.orbit.launcher.home

import android.content.Context
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.orbit.launcher.AppGraph
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.smartspace.hasExternalMediaAudioConnected
import com.orbit.launcher.widgets.SmartStackContextSignals
import com.orbit.launcher.widgets.SmartStackOverrideTracker
import com.orbit.launcher.widgets.SmartStackWidgetDescriptor
import com.orbit.launcher.widgets.SmartWidgetRole
import com.orbit.launcher.widgets.SmartWidgetStackEngine
import com.orbit.launcher.workspace.HomeCockpitView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

/**
 * Evaluates contextual widget stacks, caches widget roles off the main thread,
 * and persists manual swipe overrides inside [com.orbit.launcher.core.OrbitStore].
 */
internal class SmartStackController(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val graph: AppGraph,
    private val hostView: View,
    private val effectivePrefs: (OrbitPrefs) -> OrbitPrefs,
    private val homePageViewForId: (String) -> HomeCockpitView?,
    private val isBlockedForEditOrDrag: () -> Boolean,
    private val isActivityAlive: () -> Boolean
) {
    private val smartStackOverrides = SmartStackOverrideTracker()
    private val widgetRoleCache = ConcurrentHashMap<Int, Pair<SmartWidgetRole, String>>()
    private var lastEvalSignature: String = ""
    private var evalJob: Job? = null
    private val expiryRunnable = Runnable { evaluate(animate = true, force = true) }

    fun restoreFromStore(raw: String?) {
        if (!raw.isNullOrBlank()) {
            smartStackOverrides.restore(raw)
        }
    }

    fun currentSignals(nowMs: Long = System.currentTimeMillis()): SmartStackContextSignals {
        val effPrefs = effectivePrefs(graph.store.prefs.value)
        val events = graph.smartspace.calendarSource.events.value
        val imminentMeetingId = events.firstOrNull { ev ->
            nowMs in (ev.startMs - SmartWidgetStackEngine.MEETING_PRE_LEAD_MS)..ev.endMs
        }?.eventId
        val media = graph.smartspace.mediaSource.media.value
        val mediaPlayingPkg = media?.takeIf { it.isPlaying }?.packageName?.takeIf { it.isNotBlank() }
        val btConnected = graph.smartspace.audioOutputSource.snapshot.value.hasExternalMediaAudioConnected()
        val weather = graph.store.weatherCache.value
        val rainAlert = weather != null &&
            ((weather.precipitationProbPct ?: 0) >= 40 || weather.weatherCode >= 51)
        return SmartStackContextSignals(
            nowMs = nowMs,
            imminentOrActiveMeetingId = imminentMeetingId,
            mediaPlayingPackage = mediaPlayingPkg,
            bluetoothAudioConnected = btConnected,
            hasRainOrWeatherAlert = rainAlert,
            focusMode = effPrefs.focusMode
        )
    }

    fun recordManualOverride(stackId: String) {
        val nowMs = System.currentTimeMillis()
        smartStackOverrides.recordManualSwipe(
            stackId = stackId,
            signals = currentSignals(nowMs),
            nowMs = nowMs
        )
        persistOverrides(nowMs)
        scheduleExpiryForCurrentLayout(nowMs)
    }

    fun clearOverrideAndReevaluate(stackId: String) {
        smartStackOverrides.clearOverride(stackId)
        persistOverrides()
        hostView.post { evaluate(animate = true, force = true) }
    }

    fun onWidgetDeleted(widgetId: Int) {
        widgetRoleCache.remove(widgetId)
    }

    fun scheduleExpiryForCurrentLayout(nowMs: Long = System.currentTimeMillis()) {
        val prefs = graph.store.prefs.value
        val layout = graph.store.layout.value
        val cols = prefs.gridColumns.coerceIn(3, 6)
        val prim = layout.primaryPageIndex()
        val stackIds = ArrayList<String>()
        layout.effectivePages().forEachIndexed { pageIdx, page ->
            val rows = page.gridRows(pageIdx == prim, prefs.gridRows)
            page.effectiveWidgets(cols, rows).forEach { w ->
                if (w.widgetIds.size >= 2) stackIds += w.id
            }
        }
        scheduleExpiry(stackIds, nowMs)
    }

    fun evaluate(animate: Boolean, force: Boolean = false) {
        if (!isActivityAlive() || !lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (isBlockedForEditOrDrag()) return

        val prefs = graph.store.prefs.value
        val layout = graph.store.layout.value
        val pages = layout.effectivePages()
        if (pages.isEmpty()) return

        val cols = prefs.gridColumns.coerceIn(3, 6)
        val primaryIdx = layout.primaryPageIndex()
        val nowMs = System.currentTimeMillis()
        val signals = currentSignals(nowMs)

        val calHour = Calendar.getInstance(signals.timeZone).apply { timeInMillis = nowMs }
            .get(Calendar.HOUR_OF_DAY)
        val allStackIds = HashSet<String>()
        val allWidgetIds = HashSet<Int>()
        val candidateStacks = ArrayList<Triple<Int, String, HomeWidgetItem>>()
        pages.forEachIndexed { pageIdx, page ->
            val rows = page.gridRows(pageIdx == primaryIdx, prefs.gridRows)
            val widgets = page.effectiveWidgets(cols, rows)
            for (w in widgets) {
                allWidgetIds += w.widgetIds
                if (w.widgetIds.size >= 2) {
                    allStackIds += w.id
                    if (w.smartRotateEnabled) {
                        candidateStacks += Triple(pageIdx, page.id, w)
                    }
                }
            }
        }
        smartStackOverrides.pruneRetaining(allStackIds)
        widgetRoleCache.keys.removeIf { it !in allWidgetIds }

        scheduleExpiry(allStackIds, nowMs)

        if (candidateStacks.isEmpty()) return

        val overrideSig = smartStackOverrides.activeOverrideSignature(allStackIds, nowMs)
        val contextSig = "${signals.imminentOrActiveMeetingId}|${signals.mediaPlayingPackage}|" +
            "${signals.bluetoothAudioConnected}|${signals.hasRainOrWeatherAlert}|${signals.focusMode}|" +
            "$calHour|${candidateStacks.size}|$overrideSig"
        if (!force && contextSig == lastEvalSignature) return
        lastEvalSignature = contextSig

        val missingIds = candidateStacks
            .asSequence()
            .flatMap { it.third.widgetIds.asSequence() }
            .filter { !widgetRoleCache.containsKey(it) }
            .distinct()
            .toList()

        if (missingIds.isNotEmpty()) {
            evalJob?.cancel()
            evalJob = lifecycleOwner.lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    for (id in missingIds) {
                        resolveWidgetRoleIo(id)
                    }
                }
                applyEvaluation(animate = animate)
            }
        } else {
            applyEvaluation(animate = animate)
        }
    }

    fun cancelPending() {
        hostView.removeCallbacks(expiryRunnable)
        evalJob?.cancel()
        evalJob = null
    }

    private fun persistOverrides(nowMs: Long = System.currentTimeMillis()) {
        graph.store.setSmartStackOverridesRaw(smartStackOverrides.serialize(nowMs))
    }

    private fun scheduleExpiry(stackIds: Collection<String>, nowMs: Long = System.currentTimeMillis()) {
        hostView.removeCallbacks(expiryRunnable)
        val delayMs = smartStackOverrides.nextOverrideExpiryDelayMs(stackIds, nowMs) ?: return
        hostView.postDelayed(expiryRunnable, delayMs + 250L)
    }

    private fun resolveWidgetRoleIo(appWidgetId: Int): Pair<SmartWidgetRole, String> {
        widgetRoleCache[appWidgetId]?.let { return it }
        val info = runCatching { graph.widgetManager.getAppWidgetInfo(appWidgetId) }.getOrNull()
            ?: return SmartWidgetRole.ESSENTIALS to "" // Do not permanently cache transient null provider info
        val pm = context.packageManager
        val pkg = info.provider?.packageName.orEmpty()
        val label = runCatching { info.loadLabel(pm).orEmpty() }.getOrDefault("")
        var appName = ""
        var appCategory = -1
        if (pkg.isNotEmpty()) {
            runCatching {
                val ai = pm.getApplicationInfo(pkg, 0)
                appName = pm.getApplicationLabel(ai).toString()
                appCategory = ai.category
            }
        }
        val role = SmartWidgetStackEngine.classifyRole(
            packageName = pkg,
            appName = appName,
            widgetLabel = label,
            appCategory = appCategory
        )
        val resolved = role to pkg
        widgetRoleCache[appWidgetId] = resolved
        return resolved
    }

    private fun applyEvaluation(animate: Boolean) {
        if (!isActivityAlive() || !lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (isBlockedForEditOrDrag()) return

        val prefs = graph.store.prefs.value
        val layout = graph.store.layout.value
        val pages = layout.effectivePages()
        if (pages.isEmpty()) return

        val cols = prefs.gridColumns.coerceIn(3, 6)
        val primaryIdx = layout.primaryPageIndex()
        val nowMs = System.currentTimeMillis()
        val signals = currentSignals(nowMs)

        val updatesByPage = HashMap<Int, MutableList<Pair<String, Int>>>()
        pages.forEachIndexed { pageIdx, page ->
            val rows = page.gridRows(pageIdx == primaryIdx, prefs.gridRows)
            val pageView = homePageViewForId(page.id)
            val widgets = page.effectiveWidgets(cols, rows)
            for (w in widgets) {
                if (!w.smartRotateEnabled || w.widgetIds.size < 2) continue
                if (pageView?.isWidgetStackInteracting(w.id) == true) continue
                val descriptors = w.widgetIds.map { id ->
                    val cached = widgetRoleCache[id]
                    SmartStackWidgetDescriptor(
                        appWidgetId = id,
                        role = cached?.first ?: SmartWidgetRole.ESSENTIALS,
                        packageName = cached?.second.orEmpty()
                    )
                }
                val decision = SmartWidgetStackEngine.evaluateStack(
                    widgets = descriptors,
                    currentIndex = w.activeIndex,
                    smartRotateEnabled = w.smartRotateEnabled,
                    signals = signals,
                    manualOverride = smartStackOverrides.getOverride(w.id, nowMs)
                ) ?: continue
                if (animate) {
                    pageView?.markSmartRotateAnimation(w.id)
                }
                updatesByPage.getOrPut(pageIdx) { ArrayList() } += (w.id to decision.targetIndex)
            }
        }

        if (updatesByPage.isEmpty()) return
        graph.store.updateLayout { cur ->
            var nextLayout = cur
            val prim = cur.primaryPageIndex()
            for ((pageIdx, switches) in updatesByPage) {
                nextLayout = nextLayout.withUpdatedPage(pageIdx) { page ->
                    val rows = page.gridRows(pageIdx == prim, prefs.gridRows)
                    var updatedPage = page
                    for ((widgetItemId, targetIdx) in switches) {
                        updatedPage = updatedPage.cycleWidgetInItem(widgetItemId, targetIdx, cols, rows)
                    }
                    updatedPage
                }
            }
            nextLayout
        }
    }
}
