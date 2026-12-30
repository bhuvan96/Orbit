package com.orbit.launcher.smartspace

import android.app.PendingIntent
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import com.orbit.launcher.core.PendingIntentHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

object MediaOptimisticToggle {
    const val OPTIMISTIC_WINDOW_MS = 950L

    fun resolveIsPlaying(
        reportedPlaying: Boolean,
        optimisticTarget: Boolean?,
        optimisticUntilMs: Long,
        nowMs: Long
    ): Pair<Boolean, Boolean> {
        if (optimisticTarget == null || nowMs >= optimisticUntilMs) {
            return reportedPlaying to true
        }
        if (reportedPlaying == optimisticTarget) {
            return reportedPlaying to true
        }
        return optimisticTarget to false
    }
}

data class MediaInfo(
    val packageName: String,
    val title: String,
    val artist: String,
    val isPlaying: Boolean,
    val art: Bitmap? = null,
    val sessionActivity: PendingIntent? = null
)

/**
 * Strictly lifecycle-gated active MediaSession source.
 * Guards against SecurityException when Notification Access is not granted.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MediaSource(private val context: Context) {

    private val sessionManager = context.getSystemService(MediaSessionManager::class.java)
    private val listenerComponent = ComponentName(context, OrbitNotificationListener::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mediaThreadLock = Any()
    private var mediaThread: HandlerThread? = null
    private var mediaHandler: Handler? = null

    private fun ensureMediaHandler(): Handler = synchronized(mediaThreadLock) {
        mediaHandler?.let { return@synchronized it }
        val thread = HandlerThread("orbit-media").apply { start() }
        val handler = Handler(thread.looper)
        mediaThread = thread
        mediaHandler = handler
        handler
    }

    private val _media = MutableStateFlow<MediaInfo?>(null)
    val media: StateFlow<MediaInfo?> = _media.asStateFlow()

    @Volatile
    private var activeController: MediaController? = null
    @Volatile
    private var active = false
    @Volatile
    private var artDecodingEnabled = false

    @Volatile
    private var startJob: Job? = null

    @Volatile
    private var reconcileJob: Job? = null

    @Volatile
    private var optimisticPlaying: Boolean? = null

    @Volatile
    private var optimisticUntilMs: Long = 0L

    private var cachedArtKey: String? = null
    private var cachedArtBitmap: Bitmap? = null

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = publishFromController()
        override fun onMetadataChanged(metadata: MediaMetadata?) = publishFromController()
        override fun onSessionDestroyed() = attachBestSession(emptyList())
    }

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        attachBestSession(controllers.orEmpty())
    }

    fun setArtDecodingEnabled(enabled: Boolean) {
        if (artDecodingEnabled == enabled) return
        artDecodingEnabled = enabled
        val handler = mediaHandler
        if (enabled && active) {
            handler?.post { publishFromController() }
        } else if (!enabled) {
            if (handler != null) {
                handler.post { if (!artDecodingEnabled) releaseArtFromSnapshot() }
            } else {
                releaseArtFromSnapshot()
            }
        }
    }

    fun onActive() {
        if (active) return
        active = true
        val handler = ensureMediaHandler()
        startJob?.cancel()
        startJob = scope.launch {
            if (!OrbitNotificationListener.isEnabled(context)) {
                if (_media.value != null) _media.value = null
                return@launch
            }
            val sm = sessionManager ?: return@launch
            val sessions = runCatching {
                sm.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent, handler)
                sm.getActiveSessions(listenerComponent)
            }.getOrNull()

            handler.post {
                if (!active) {
                    runCatching { sm.removeOnActiveSessionsChangedListener(sessionsListener) }
                    return@post
                }
                if (sessions != null) {
                    attachBestSession(sessions)
                } else if (_media.value != null) {
                    _media.value = null
                }
            }
        }
    }

    fun onInactive() {
        if (!active) return
        active = false
        startJob?.cancel()
        runCatching {
            sessionManager?.removeOnActiveSessionsChangedListener(sessionsListener)
        }
        val handler = mediaHandler
        if (handler != null) {
            handler.post {
                if (!active) {
                    detachController()
                    releaseArtFromSnapshot()
                }
            }
        } else {
            detachController()
            releaseArtFromSnapshot()
        }
    }

    fun trimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            val handler = mediaHandler
            if (handler != null) {
                handler.post {
                    cachedArtKey = null
                    cachedArtBitmap = null
                    releaseArtFromSnapshot()
                }
            } else {
                cachedArtKey = null
                cachedArtBitmap = null
                releaseArtFromSnapshot()
            }
        }
    }

    private fun releaseArtFromSnapshot() {
        val current = _media.value ?: return
        if (current.art != null) {
            _media.value = current.copy(art = null)
        }
    }

    fun playPause() {
        val controller = activeController ?: return
        val cur = _media.value
        val targetPlaying = !(cur?.isPlaying ?: (controller.playbackState?.state == PlaybackState.STATE_PLAYING))
        optimisticPlaying = targetPlaying
        optimisticUntilMs = System.currentTimeMillis() + MediaOptimisticToggle.OPTIMISTIC_WINDOW_MS
        if (cur != null) {
            _media.value = cur.copy(isPlaying = targetPlaying)
        }
        scope.launch {
            runCatching {
                if (targetPlaying) controller.transportControls.play() else controller.transportControls.pause()
            }
        }
        reconcileJob?.cancel()
        reconcileJob = scope.launch {
            delay(MediaOptimisticToggle.OPTIMISTIC_WINDOW_MS + 50L)
            optimisticPlaying = null
            optimisticUntilMs = 0L
            (mediaHandler ?: mainHandler).post { publishFromController() }
        }
    }

    fun next() {
        val controller = activeController ?: return
        scope.launch {
            runCatching { controller.transportControls.skipToNext() }
        }
    }

    fun previous() {
        val controller = activeController ?: return
        scope.launch {
            runCatching { controller.transportControls.skipToPrevious() }
        }
    }

    fun openActiveSession(): Boolean {
        val cur = _media.value
        val controller = activeController
        val intent = cur?.sessionActivity ?: runCatching { controller?.sessionActivity }.getOrNull()
        val pkg = cur?.packageName?.takeIf { it.isNotBlank() }
            ?: controller?.packageName?.takeIf { it.isNotBlank() }
        return PendingIntentHelper.sendOrLaunchPackage(context, intent, pkg)
    }

    private fun attachBestSession(controllers: List<MediaController>) {
        val best = controllers.firstOrNull {
            val st = it.playbackState?.state
            st == PlaybackState.STATE_PLAYING || st == PlaybackState.STATE_BUFFERING
        } ?: controllers.firstOrNull()

        if (best?.sessionToken == activeController?.sessionToken) {
            publishFromController()
            return
        }

        detachController()
        activeController = best
        val handler = ensureMediaHandler()
        best?.registerCallback(controllerCallback, handler)
        publishFromController()
    }

    private fun detachController() {
        reconcileJob?.cancel()
        reconcileJob = null
        optimisticPlaying = null
        optimisticUntilMs = 0L
        cachedArtKey = null
        cachedArtBitmap = null
        activeController?.let {
            runCatching { it.unregisterCallback(controllerCallback) }
        }
        activeController = null
    }

    private fun publishFromController() {
        val c = activeController
        if (c == null) {
            if (_media.value != null) _media.value = null
            return
        }
        val meta = c.metadata
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)?.trim()?.ifEmpty { null }
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)?.trim().orEmpty()
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)?.trim()?.ifEmpty { null }
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)?.trim().orEmpty()
        if (title.isEmpty()) {
            cachedArtKey = null
            cachedArtBitmap = null
            if (_media.value != null) _media.value = null
            return
        }

        val trackKey = "${c.packageName}|$title|$artist"
        val art = if (!artDecodingEnabled) {
            null
        } else if (trackKey == cachedArtKey && cachedArtBitmap?.isRecycled != true) {
            cachedArtBitmap
        } else {
            (meta?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: meta?.getBitmap(MediaMetadata.METADATA_KEY_ART))?.also { bmp ->
                cachedArtKey = trackKey
                cachedArtBitmap = bmp
            }
        }

        val reportedPlaying = c.playbackState?.state == PlaybackState.STATE_PLAYING
        val (effectivePlaying, shouldClear) = MediaOptimisticToggle.resolveIsPlaying(
            reportedPlaying = reportedPlaying,
            optimisticTarget = optimisticPlaying,
            optimisticUntilMs = optimisticUntilMs,
            nowMs = System.currentTimeMillis()
        )
        if (shouldClear) {
            optimisticPlaying = null
            optimisticUntilMs = 0L
        }

        val sessionActivity = runCatching { c.sessionActivity }.getOrNull()

        val nextInfo = MediaInfo(
            packageName = c.packageName,
            title = title,
            artist = artist,
            isPlaying = effectivePlaying,
            art = art,
            sessionActivity = sessionActivity
        )
        if (_media.value != nextInfo) {
            _media.value = nextInfo
        }
    }
}
