package com.orbit.launcher.screenshot

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.orbit.launcher.R
import com.orbit.launcher.core.ShareHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Handles Copy and Copy & Delete actions from the instant screenshot notification.
 */
class ScreenshotActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val uriRaw = intent.getStringExtra(EXTRA_URI) ?: return
        val mediaUri = runCatching { Uri.parse(uriRaw) }.getOrNull() ?: return

        context.getSystemService(NotificationManager::class.java)
            ?.cancel(ScreenshotWatcher.NOTIFICATION_ID)

        val appContext = context.applicationContext
        val pendingResult = goAsync()

        receiverScope.launch {
            try {
                withTimeoutOrNull(RECEIVER_TIMEOUT_MS) {
                    when (action) {
                        ACTION_COPY -> {
                            val copied = ScreenshotHelper.copyScreenshotToClipboard(appContext, mediaUri)
                            withContext(Dispatchers.Main) {
                                Toast.makeText(
                                    appContext,
                                    appContext.getString(
                                        if (copied) R.string.screenshot_copied else R.string.screenshot_copy_failed
                                    ),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }

                        ACTION_COPY_AND_DELETE -> {
                            val copied = ScreenshotHelper.copyScreenshotToClipboard(appContext, mediaUri)
                            if (!copied) {
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        appContext,
                                        appContext.getString(R.string.screenshot_copy_failed),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                                return@withTimeoutOrNull
                            }
                            val deleted = ScreenshotHelper.trySilentDelete(appContext, mediaUri)
                            withContext(Dispatchers.Main) {
                                if (deleted) {
                                    Toast.makeText(
                                        appContext,
                                        appContext.getString(R.string.screenshot_copied_deleted),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                } else {
                                    appContext.startActivity(
                                        Intent(appContext, ScreenshotDeleteActivity::class.java).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            putExtra(EXTRA_URI, mediaUri.toString())
                                        }
                                    )
                                }
                            }
                        }

                        ACTION_SHARE -> {
                            val shareUri = ScreenshotHelper.prepareShareableUri(appContext, mediaUri)
                            withContext(Dispatchers.Main) {
                                if (shareUri != null) {
                                    ShareHelper.shareImageUri(
                                        appContext,
                                        shareUri,
                                        appContext.getString(R.string.screenshot_share_title)
                                    )
                                } else {
                                    Toast.makeText(
                                        appContext,
                                        appContext.getString(R.string.screenshot_share_failed),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_COPY = "com.orbit.launcher.action.SCREENSHOT_COPY"
        const val ACTION_COPY_AND_DELETE = "com.orbit.launcher.action.SCREENSHOT_COPY_AND_DELETE"
        const val ACTION_SHARE = "com.orbit.launcher.action.SCREENSHOT_SHARE"
        const val EXTRA_URI = "extra_screenshot_uri"
        private const val RECEIVER_TIMEOUT_MS = 8_000L
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
