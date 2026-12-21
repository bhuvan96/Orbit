package com.orbit.launcher.screenshot

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.orbit.launcher.core.OrbitCapabilities
import java.io.File

object ScreenshotHelper {

    private const val CLIP_DIR = "clipboard_screenshots"

    fun hasMediaReadPermission(context: Context): Boolean {
        if (!OrbitCapabilities.canUseScreenshotStorage) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun hasNotificationPermission(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    fun hasScreenshotPermissions(context: Context): Boolean =
        hasMediaReadPermission(context) && hasNotificationPermission(context)

    fun hasSilentDeleteAccess(context: Context): Boolean {
        if (!OrbitCapabilities.canUseScreenshotStorage) return false
        return runCatching { MediaStore.canManageMedia(context) }.getOrDefault(false)
    }

    fun isScreenshotMetadata(
        relativePath: String?,
        bucketName: String?,
        displayName: String?
    ): Boolean {
        if (relativePath?.contains("screenshots", ignoreCase = true) == true) return true
        if (bucketName?.equals("screenshots", ignoreCase = true) == true) return true
        if (displayName?.trim()?.startsWith("screenshot", ignoreCase = true) == true) return true
        return false
    }

    fun isFreshScreenshot(
        isPending: Int,
        dateAddedSec: Long,
        dateModifiedSec: Long,
        nowSec: Long,
        maxAgeSec: Long = 20L
    ): Boolean {
        if (isPending != 0) return false
        val ts = maxOf(dateAddedSec, dateModifiedSec)
        if (ts <= 0L) return false
        return (nowSec - ts) in -5L..maxAgeSec
    }

    fun prepareShareableUri(context: Context, sourceUri: Uri): Uri? {
        val resolver = context.contentResolver
        val dir = File(context.cacheDir, CLIP_DIR).apply { mkdirs() }
        val mime = resolver.getType(sourceUri).orEmpty().lowercase()
        val ext = when {
            mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
            mime.contains("webp") -> "webp"
            else -> "png"
        }
        val dest = File(dir, "clip_${System.currentTimeMillis()}.$ext")
        val copied = runCatching {
            resolver.openInputStream(sourceUri)?.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            true
        }.getOrDefault(false)
        if (!copied || !dest.exists() || dest.length() <= 0L) {
            dest.delete()
            return null
        }
        dir.listFiles()?.forEach { old ->
            if (old.name != dest.name) old.delete()
        }
        return runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", dest)
        }.getOrNull()
    }

    fun copyScreenshotToClipboard(context: Context, sourceUri: Uri): Boolean {
        val providerUri = prepareShareableUri(context, sourceUri) ?: return false
        return runCatching {
            val clip = ClipData.newUri(context.contentResolver, "Screenshot", providerUri)
            val cm = context.getSystemService(ClipboardManager::class.java) ?: return false
            cm.setPrimaryClip(clip)
            true
        }.getOrDefault(false)
    }

    fun trySilentDelete(context: Context, mediaUri: Uri): Boolean {
        if (!hasSilentDeleteAccess(context)) return false
        return runCatching {
            context.contentResolver.delete(mediaUri, null, null) > 0
        }.getOrDefault(false)
    }

    fun loadThumbnail(context: Context, uri: Uri, maxPx: Int = 512): Bitmap? {
        return runCatching {
            context.contentResolver.loadThumbnail(uri, Size(maxPx, maxPx), null)
        }.getOrNull()
    }
}
