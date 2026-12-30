package com.orbit.launcher.smartspace

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class CalendarEventItem(
    val eventId: Long,
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val location: String?,
    val meetingLink: MeetingLink?
)

/**
 * Strictly lifecycle-gated Calendar source.
 * Uses a ContentObserver + a single exact boundary Handler.postDelayed; zero periodic polling.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CalendarSource(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val mainHandler = Handler(Looper.getMainLooper())
    private val boundaryRunnable = Runnable { refresh() }
    private val debouncedRefreshRunnable = Runnable { refresh() }

    private val _events = MutableStateFlow<List<CalendarEventItem>>(emptyList())
    val events: StateFlow<List<CalendarEventItem>> = _events.asStateFlow()

    @Volatile
    private var active = false

    private val observer = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (!active) return
            mainHandler.removeCallbacks(debouncedRefreshRunnable)
            mainHandler.postDelayed(debouncedRefreshRunnable, 150L)
        }
    }

    fun onActive() {
        if (active) return
        active = true
        if (hasPermission()) {
            runCatching {
                context.contentResolver.registerContentObserver(
                    CalendarContract.Instances.CONTENT_URI,
                    true,
                    observer
                )
            }
            refresh()
        } else {
            _events.value = emptyList()
        }
    }

    private var refreshJob: kotlinx.coroutines.Job? = null

    fun onInactive() {
        if (!active) return
        active = false
        refreshJob?.cancel()
        refreshJob = null
        mainHandler.removeCallbacks(boundaryRunnable)
        mainHandler.removeCallbacks(debouncedRefreshRunnable)
        runCatching {
            context.contentResolver.unregisterContentObserver(observer)
        }
    }

    fun refresh() {
        if (!active || !hasPermission()) {
            _events.value = emptyList()
            return
        }
        refreshJob?.cancel()
        refreshJob = scope.launch {
            val now = System.currentTimeMillis()
            val windowEnd = now + 24L * 60L * 60L * 1000L
            val uriBuilder = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(uriBuilder, now - SmartspacePrioritizer.MEETING_NOW_LEAD_MS)
            ContentUris.appendId(uriBuilder, windowEnd)

            val projection = arrayOf(
                CalendarContract.Instances.EVENT_ID,
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.EVENT_LOCATION,
                CalendarContract.Instances.DESCRIPTION
            )

            val list = ArrayList<CalendarEventItem>(6)
            runCatching {
                context.contentResolver.query(
                    uriBuilder.build(),
                    projection,
                    "${CalendarContract.Instances.VISIBLE} = 1 AND ${CalendarContract.Instances.ALL_DAY} = 0 AND ${CalendarContract.Instances.END} > ?",
                    arrayOf(now.toString()),
                    "${CalendarContract.Instances.BEGIN} ASC"
                )?.use { cursor ->
                    val idxId = cursor.getColumnIndex(CalendarContract.Instances.EVENT_ID)
                    val idxTitle = cursor.getColumnIndex(CalendarContract.Instances.TITLE)
                    val idxBegin = cursor.getColumnIndex(CalendarContract.Instances.BEGIN)
                    val idxEnd = cursor.getColumnIndex(CalendarContract.Instances.END)
                    val idxLoc = cursor.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)
                    val idxDesc = cursor.getColumnIndex(CalendarContract.Instances.DESCRIPTION)

                    while (cursor.moveToNext() && list.size < 6) {
                        val endMs = if (idxEnd >= 0) cursor.getLong(idxEnd) else 0L
                        if (endMs <= now) continue
                        val title = (if (idxTitle >= 0) cursor.getString(idxTitle) else null).orEmpty()
                            .ifBlank { "Untitled event" }
                        val beginMs = if (idxBegin >= 0) cursor.getLong(idxBegin) else 0L
                        val loc = if (idxLoc >= 0) cursor.getString(idxLoc) else null
                        val desc = if (idxDesc >= 0) cursor.getString(idxDesc) else null
                        val id = if (idxId >= 0) cursor.getLong(idxId) else 0L

                        list += CalendarEventItem(
                            eventId = id,
                            title = title,
                            startMs = beginMs,
                            endMs = endMs,
                            location = loc,
                            meetingLink = OtpAndMeetingParser.extractMeetingUrl(title, desc, loc)
                        )
                    }
                }
            }

            if (!active) return@launch
            _events.value = list
            scheduleNextBoundary(list, System.currentTimeMillis())
        }
    }

    private fun scheduleNextBoundary(list: List<CalendarEventItem>, now: Long) {
        mainHandler.removeCallbacks(boundaryRunnable)
        if (!active || list.isEmpty()) return

        val nextTick = computeNextBoundaryMs(list, now) ?: return
        val delay = (nextTick - now + 1000L).coerceIn(1000L, 6L * 60L * 60L * 1000L)
        mainHandler.postDelayed(boundaryRunnable, delay)
    }

    private fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED

    companion object {
        fun computeNextBoundaryMs(events: List<CalendarEventItem>, nowMs: Long): Long? {
            var earliest = Long.MAX_VALUE
            for (event in events) {
                val leadMs = event.startMs - SmartspacePrioritizer.MEETING_NOW_LEAD_MS
                if (leadMs > nowMs && leadMs < earliest) earliest = leadMs
                if (event.startMs > nowMs && event.startMs < earliest) earliest = event.startMs
                if (event.endMs > nowMs && event.endMs < earliest) earliest = event.endMs
            }
            return if (earliest == Long.MAX_VALUE) null else earliest
        }
    }
}
