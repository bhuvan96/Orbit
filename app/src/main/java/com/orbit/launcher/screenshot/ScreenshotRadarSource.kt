package com.orbit.launcher.screenshot

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class FreshScreenshotItem(
    val mediaId: Long,
    val uriString: String,
    val displayName: String,
    val capturedAtMs: Long
)

/**
 * Foreground-only screenshot radar triggered exclusively on Home resume.
 * Queries at most 3 recent MediaStore rows without registering background watchers or alarms.
 */
class ScreenshotRadarSource(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dismissedIds = HashSet<Long>()
    private var inspectJob: Job? = null

    private val _latestScreenshot = MutableStateFlow<FreshScreenshotItem?>(null)
    val latestScreenshot: StateFlow<FreshScreenshotItem?> = _latestScreenshot.asStateFlow()

    @Volatile
    private var lastCheckedAtMs: Long = 0L

    @Volatile
    private var lastResultFresh: Boolean = false

    fun didRecentlyCheckWithNoFresh(windowMs: Long = 2_000L): Boolean {
        val checkedAt = lastCheckedAtMs
        return checkedAt > 0L && !lastResultFresh && (android.os.SystemClock.elapsedRealtime() - checkedAt) in 0L until windowMs
    }

    fun refreshIfFresh(enabled: Boolean) {
        if (!enabled ||
            !ScreenshotHelper.hasMediaReadPermission(appContext)
        ) {
            if (_latestScreenshot.value != null) _latestScreenshot.value = null
            lastResultFresh = false
            return
        }
        inspectJob?.cancel()
        inspectJob = scope.launch {
            val fresh = queryLatestFreshScreenshot()
            lastResultFresh = fresh != null
            lastCheckedAtMs = android.os.SystemClock.elapsedRealtime()
            _latestScreenshot.value = fresh
        }
    }

    fun dismiss(mediaId: Long) {
        synchronized(dismissedIds) {
            if (dismissedIds.size >= 40) dismissedIds.clear()
            dismissedIds.add(mediaId)
        }
        if (_latestScreenshot.value?.mediaId == mediaId) {
            _latestScreenshot.value = null
        }
    }

    fun onScreenshotDeleted(mediaId: Long) {
        dismiss(mediaId)
    }

    fun onInactive() {
        inspectJob?.cancel()
        inspectJob = null
    }

    private fun isDismissed(mediaId: Long): Boolean =
        synchronized(dismissedIds) { mediaId in dismissedIds }

    private fun queryLatestFreshScreenshot(): FreshScreenshotItem? {
        val resolver = appContext.contentResolver
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.RELATIVE_PATH,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.IS_PENDING,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.DATE_MODIFIED
        )
        val nowSec = System.currentTimeMillis() / 1000L
        val minAddedSec = nowSec - MAX_AGE_SEC - 10L
        val queryArgs = android.os.Bundle().apply {
            putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, 5)
            putString(
                android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.Images.Media.DATE_ADDED} >= ?"
            )
            putStringArray(
                android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                arrayOf(minAddedSec.toString())
            )
            putStringArray(
                android.content.ContentResolver.QUERY_ARG_SORT_COLUMNS,
                arrayOf(MediaStore.Images.Media.DATE_ADDED)
            )
            putInt(
                android.content.ContentResolver.QUERY_ARG_SORT_DIRECTION,
                android.content.ContentResolver.QUERY_SORT_DIRECTION_DESCENDING
            )
        }

        return runCatching {
            resolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                queryArgs,
                null
            )?.use { cursor ->
                val idxId = cursor.getColumnIndex(MediaStore.Images.Media._ID)
                val idxName = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                val idxPath = cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
                val idxBucket = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val idxPending = cursor.getColumnIndex(MediaStore.Images.Media.IS_PENDING)
                val idxAdded = cursor.getColumnIndex(MediaStore.Images.Media.DATE_ADDED)
                val idxModified = cursor.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)

                var checked = 0
                while (cursor.moveToNext() && checked < 5) {
                    checked++
                    val id = if (idxId >= 0) cursor.getLong(idxId) else continue
                    if (isDismissed(id)) continue
                    val name = if (idxName >= 0) cursor.getString(idxName) else null
                    val relPath = if (idxPath >= 0) cursor.getString(idxPath) else null
                    val bucket = if (idxBucket >= 0) cursor.getString(idxBucket) else null
                    val pending = if (idxPending >= 0) cursor.getInt(idxPending) else 0
                    val addedSec = if (idxAdded >= 0) cursor.getLong(idxAdded) else 0L
                    val modifiedSec = if (idxModified >= 0) cursor.getLong(idxModified) else 0L

                    if (!ScreenshotHelper.isScreenshotMetadata(relPath, bucket, name)) continue
                    if (!ScreenshotHelper.isFreshScreenshot(pending, addedSec, modifiedSec, nowSec, MAX_AGE_SEC)) {
                        continue
                    }
                    val tsSec = maxOf(addedSec, modifiedSec)
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    return@use FreshScreenshotItem(
                        mediaId = id,
                        uriString = uri.toString(),
                        displayName = name?.ifBlank { "Screenshot" } ?: "Screenshot",
                        capturedAtMs = tsSec * 1000L
                    )
                }
                null
            }
        }.getOrNull()
    }

    companion object {
        const val MAX_AGE_SEC = 90L
    }
}
