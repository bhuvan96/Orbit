package com.orbit.launcher.screenshot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import com.orbit.launcher.R
import com.orbit.launcher.core.OrbitPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Event-driven zero-battery screenshot detector.
 * Registers its MediaStore ContentObserver ONLY when Screenshot Quick Actions are enabled
 * and permissions are granted, and coalesces rapid MediaStore write bursts via a 250ms debounce.
 */
class ScreenshotWatcher(
    private val context: Context,
    private val prefsProvider: () -> OrbitPrefs
) {
    private val appContext = context.applicationContext
    private val powerManager = appContext.getSystemService(PowerManager::class.java)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val handledIds = LinkedHashSet<Long>(32)
    @Volatile private var legacyChannelDeleted = false

    @Volatile
    private var registered = false

    @Volatile
    private var pendingInspectJob: Job? = null

    @Volatile
    private var pendingRetryJob: Job? = null

    private var burstUri: Uri? = null
    private var burstMultipleUris = false

    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            if (powerManager?.isInteractive == false) return
            if (!prefsProvider().screenshotActionsEnabled) return
            if (!ScreenshotHelper.hasScreenshotPermissions(appContext)) return
            pendingRetryJob?.cancel()
            pendingRetryJob = null
            val targetUri = synchronized(this@ScreenshotWatcher) {
                if (pendingInspectJob?.isActive == true) {
                    if (uri == null || burstUri == null || uri != burstUri) {
                        burstMultipleUris = true
                    }
                } else {
                    burstUri = uri
                    burstMultipleUris = false
                }
                if (burstMultipleUris) null else burstUri
            }
            pendingInspectJob?.cancel()
            pendingInspectJob = scope.launch {
                delay(DEBOUNCE_MS)
                val finalUri = synchronized(this@ScreenshotWatcher) {
                    val resolved = if (burstMultipleUris) null else targetUri
                    burstUri = null
                    burstMultipleUris = false
                    resolved
                }
                inspectMediaChange(finalUri, allowPendingRetry = true)
            }
        }
    }

    fun start() {
        syncRegistration()
    }

    /**
     * Dynamically aligns ContentObserver registration with user preference & permission state
     * so disabled users incur zero MediaStore IPC wakeups.
     */
    fun syncRegistration() {
        val shouldWatch = prefsProvider().screenshotActionsEnabled &&
            ScreenshotHelper.hasScreenshotPermissions(appContext)
        synchronized(this) {
            if (shouldWatch && !registered) {
                runCatching {
                    appContext.contentResolver.registerContentObserver(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        true,
                        observer
                    )
                    registered = true
                }
            } else if (!shouldWatch && registered) {
                pendingInspectJob?.cancel()
                pendingInspectJob = null
                pendingRetryJob?.cancel()
                pendingRetryJob = null
                burstUri = null
                burstMultipleUris = false
                runCatching {
                    appContext.contentResolver.unregisterContentObserver(observer)
                }
                registered = false
            }
        }
    }

    fun stop() {
        synchronized(this) {
            pendingInspectJob?.cancel()
            pendingInspectJob = null
            pendingRetryJob?.cancel()
            pendingRetryJob = null
            burstUri = null
            burstMultipleUris = false
            if (!registered) return
            runCatching {
                appContext.contentResolver.unregisterContentObserver(observer)
            }
            registered = false
        }
    }

    fun checkLatestIfFresh() {
        syncRegistration()
        if (!registered) return
        pendingInspectJob?.cancel()
        pendingInspectJob = scope.launch {
            inspectMediaChange(null, allowPendingRetry = true)
        }
    }

    private fun inspectMediaChange(changedUri: Uri?, allowPendingRetry: Boolean) {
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

        val itemId = changedUri?.let { runCatching { ContentUris.parseId(it) }.getOrNull() }
        val queryUri = if (changedUri != null && itemId != null && itemId > 0L) {
            changedUri
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val isCollectionQuery = queryUri == MediaStore.Images.Media.EXTERNAL_CONTENT_URI

        val nowSec = System.currentTimeMillis() / 1000L
        var foundId = -1L
        var foundUri: Uri? = null
        var pendingNeedsRetry = false

        runCatching {
            val cursor = if (isCollectionQuery) {
                val queryArgs = android.os.Bundle().apply {
                    putInt(android.content.ContentResolver.QUERY_ARG_LIMIT, 5)
                    putString(
                        android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                        "${MediaStore.Images.Media.DATE_ADDED} >= ?"
                    )
                    putStringArray(
                        android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                        arrayOf((nowSec - 120L).toString())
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
                resolver.query(queryUri, projection, queryArgs, null)
            } else {
                resolver.query(queryUri, projection, null, null, null)
            }
            cursor?.use { c ->
                val idxId = c.getColumnIndex(MediaStore.Images.Media._ID)
                val idxName = c.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                val idxPath = c.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
                val idxBucket = c.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val idxPending = c.getColumnIndex(MediaStore.Images.Media.IS_PENDING)
                val idxAdded = c.getColumnIndex(MediaStore.Images.Media.DATE_ADDED)
                val idxModified = c.getColumnIndex(MediaStore.Images.Media.DATE_MODIFIED)

                val maxRows = if (isCollectionQuery) 5 else 1
                var checked = 0
                while (c.moveToNext() && checked < maxRows) {
                    checked++
                    val id = if (idxId >= 0) c.getLong(idxId) else continue
                    val name = if (idxName >= 0) c.getString(idxName) else null
                    val relPath = if (idxPath >= 0) c.getString(idxPath) else null
                    val bucket = if (idxBucket >= 0) c.getString(idxBucket) else null
                    val pending = if (idxPending >= 0) c.getInt(idxPending) else 0
                    val addedSec = if (idxAdded >= 0) c.getLong(idxAdded) else 0L
                    val modifiedSec = if (idxModified >= 0) c.getLong(idxModified) else 0L

                    if (!ScreenshotHelper.isScreenshotMetadata(relPath, bucket, name)) continue
                    if (pending != 0) {
                        if (allowPendingRetry) pendingNeedsRetry = true
                        break
                    }
                    if (!ScreenshotHelper.isFreshScreenshot(pending, addedSec, modifiedSec, nowSec)) continue

                    foundId = id
                    foundUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    break
                }
            }
        }

        if (pendingNeedsRetry) {
            pendingRetryJob?.cancel()
            pendingRetryJob = scope.launch {
                delay(500L)
                if (!registered || !prefsProvider().screenshotActionsEnabled) return@launch
                inspectMediaChange(changedUri, allowPendingRetry = false)
            }
            return
        }

        val mediaUri = foundUri ?: return
        if (foundId <= 0L || !markHandled(foundId)) return

        postActionNotification(mediaUri)
    }

    private fun markHandled(id: Long): Boolean {
        synchronized(handledIds) {
            if (!handledIds.add(id)) return false
            if (handledIds.size > 24) {
                val oldest = handledIds.firstOrNull()
                if (oldest != null) handledIds.remove(oldest)
            }
            return true
        }
    }

    private fun postActionNotification(mediaUri: Uri) {
        val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(nm)

        val thumb = ScreenshotHelper.loadThumbnail(appContext, mediaUri)
        val uriString = mediaUri.toString()

        val copyIntent = PendingIntent.getBroadcast(
            appContext,
            REQ_COPY,
            Intent(appContext, ScreenshotActionReceiver::class.java).apply {
                action = ScreenshotActionReceiver.ACTION_COPY
                putExtra(ScreenshotActionReceiver.EXTRA_URI, uriString)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val copyAndDeleteIntent = PendingIntent.getBroadcast(
            appContext,
            REQ_COPY_AND_DELETE,
            Intent(appContext, ScreenshotActionReceiver::class.java).apply {
                action = ScreenshotActionReceiver.ACTION_COPY_AND_DELETE
                putExtra(ScreenshotActionReceiver.EXTRA_URI, uriString)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val shareIntent = PendingIntent.getBroadcast(
            appContext,
            REQ_SHARE,
            Intent(appContext, ScreenshotActionReceiver::class.java).apply {
                action = ScreenshotActionReceiver.ACTION_SHARE
                putExtra(ScreenshotActionReceiver.EXTRA_URI, uriString)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sparkle)
            .setContentTitle("Screenshot captured")
            .setContentText("Copy, share, or copy & delete without opening")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setTimeoutAfter(45_000L)
            .setContentIntent(copyIntent)
            .addAction(0, "Copy", copyIntent)
            .addAction(0, "Copy & Delete", copyAndDeleteIntent)
            .addAction(0, "Share", shareIntent)

        if (thumb != null) {
            builder.setLargeIcon(thumb)
            builder.setStyle(
                NotificationCompat.BigPictureStyle()
                    .bigPicture(thumb)
                    .bigLargeIcon(null as Bitmap?)
            )
        }

        runCatching { nm.notify(NOTIFICATION_ID, builder.build()) }
    }

    private fun ensureChannel(nm: NotificationManager) {
        if (!legacyChannelDeleted) {
            legacyChannelDeleted = true
            runCatching { nm.deleteNotificationChannel(LEGACY_CHANNEL_ID) }
        }
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Screenshot Quick Actions",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Instant Copy and Copy & Delete actions when taking a screenshot"
            setSound(null, null)
            enableVibration(true)
            vibrationPattern = longArrayOf(0L, 15L)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        nm.createNotificationChannel(channel)
    }

    companion object {
        private const val DEBOUNCE_MS = 250L
        private const val LEGACY_CHANNEL_ID = "orbit_screenshot_actions"
        const val CHANNEL_ID = "orbit_screenshot_actions_v2"
        const val NOTIFICATION_ID = 49101
        private const val REQ_COPY = 4911
        private const val REQ_COPY_AND_DELETE = 4912
        private const val REQ_SHARE = 4913
    }
}
