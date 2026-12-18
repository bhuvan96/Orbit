package com.orbit.launcher.core

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.LruCache
import androidx.core.content.FileProvider
import com.orbit.launcher.screenshot.ScreenshotHelper
import java.io.File
import java.util.UUID

/**
 * Local app-private storage, thumbnail cache, and FileProvider URI resolution for
 * Quick Note & Task photo attachments (100% offline, zero extra permissions).
 */
object NoteAttachmentStore {

    private const val ATTACHMENTS_DIR = "note_attachments"
    const val MAX_ATTACHMENTS_PER_NOTE = 4
    private const val ORPHAN_MAX_AGE_MS = 24L * 60L * 60L * 1000L
    private const val MAX_THUMB_CACHE_BYTES = 6 * 1024 * 1024 // 6 MB byte ceiling

    private val thumbCache = object : LruCache<String, Bitmap>(MAX_THUMB_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
    }

    private fun dir(context: Context): File =
        File(context.applicationContext.filesDir, ATTACHMENTS_DIR).apply { mkdirs() }

    private fun isSafeFileName(fileName: String): Boolean =
        OrbitBackupManager.isSafeAttachmentFileName(fileName)

    fun listExistingFileNames(context: Context): Set<String> = runCatching {
        dir(context).listFiles()
            ?.asSequence()
            ?.filter { it.isFile && it.length() > 0L }
            ?.map { it.name }
            ?.toSet()
            .orEmpty()
    }.getOrDefault(emptySet())

    fun resolveFile(context: Context, fileName: String): File? {
        if (!isSafeFileName(fileName)) return null
        val file = File(dir(context), fileName)
        return file.takeIf { it.exists() && it.isFile && it.length() > 0L }
    }

    fun toContentUri(context: Context, fileName: String): Uri? {
        val file = resolveFile(context, fileName) ?: return null
        return runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull()
    }

    fun toContentUris(context: Context, fileNames: List<String>): List<Uri> =
        fileNames.mapNotNull { toContentUri(context, it) }

    /**
     * Checks clipboard MIME metadata only (never reads clip contents or triggers Android 13+ paste toast).
     */
    fun hasClipboardImage(context: Context): Boolean {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return false
        val desc = runCatching { cm.primaryClipDescription }.getOrNull() ?: return false
        if (desc.hasMimeType("image/*")) return true
        for (i in 0 until desc.mimeTypeCount) {
            if (desc.getMimeType(i).startsWith("image/", ignoreCase = true)) return true
        }
        return false
    }

    /**
     * Opens read-only ParcelFileDescriptors immediately on the caller thread while temporary
     * clipboard / keyboard InputContentInfo URI permissions are guaranteed valid.
     */
    fun openImageDescriptorsFromClip(
        context: Context,
        clip: ClipData?,
        maxCount: Int = MAX_ATTACHMENTS_PER_NOTE
    ): List<Pair<ParcelFileDescriptor, String>> {
        if (clip == null || clip.itemCount <= 0 || maxCount <= 0) return emptyList()
        val resolver = context.contentResolver
        val desc = clip.description
        val fallbackImageMime = (0 until desc.mimeTypeCount)
            .map { desc.getMimeType(it) }
            .firstOrNull { it.startsWith("image/", ignoreCase = true) }
            .orEmpty()
        val opened = ArrayList<Pair<ParcelFileDescriptor, String>>(clip.itemCount.coerceAtMost(maxCount))
        for (i in 0 until clip.itemCount) {
            if (opened.size >= maxCount) break
            val uri = clip.getItemAt(i)?.uri ?: continue
            val resolvedMime = runCatching { resolver.getType(uri) }.getOrNull().orEmpty()
            val mime = when {
                resolvedMime.startsWith("image/", ignoreCase = true) -> resolvedMime
                fallbackImageMime.isNotEmpty() -> fallbackImageMime
                else -> {
                    val lower = uri.toString().lowercase()
                    when {
                        lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
                        lower.endsWith(".webp") -> "image/webp"
                        lower.endsWith(".png") -> "image/png"
                        lower.endsWith(".gif") -> "image/gif"
                        else -> ""
                    }
                }
            }
            if (!mime.startsWith("image/", ignoreCase = true)) continue
            val pfd = runCatching { resolver.openFileDescriptor(uri, "r") }.getOrNull() ?: continue
            opened += pfd to mime
        }
        return opened
    }

    /**
     * Copies already-opened image file descriptors into app-private storage (call on background thread).
     * Always closes every descriptor.
     */
    fun importOpenedDescriptors(
        context: Context,
        items: List<Pair<ParcelFileDescriptor, String>>,
        maxCount: Int = MAX_ATTACHMENTS_PER_NOTE
    ): List<String> {
        if (items.isEmpty()) return emptyList()
        val appCtx = context.applicationContext
        val targetDir = dir(appCtx)
        val saved = ArrayList<String>(items.size.coerceAtMost(maxCount.coerceAtLeast(0)))
        for ((pfd, mimeRaw) in items) {
            if (saved.size >= maxCount) {
                runCatching { pfd.close() }
                continue
            }
            val mime = mimeRaw.lowercase()
            val ext = when {
                mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
                mime.contains("webp") -> "webp"
                mime.contains("gif") -> "gif"
                else -> "png"
            }
            val fileName = "att_${UUID.randomUUID()}.$ext"
            val dest = File(targetDir, fileName)
            val copied = runCatching {
                ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
                dest.exists() && dest.length() > 0L
            }.getOrDefault(false)
            if (copied) {
                saved += fileName
            } else {
                runCatching { pfd.close() }
                runCatching { dest.delete() }
            }
        }
        return saved
    }

    /**
     * Copies picked image URIs into app-private storage so they survive reboots
     * and can be handed off cleanly via FileProvider to Google Keep or Android Share.
     */
    fun importUris(
        context: Context,
        uris: List<Uri>,
        maxCount: Int = MAX_ATTACHMENTS_PER_NOTE
    ): List<String> {
        if (uris.isEmpty() || maxCount <= 0) return emptyList()
        val appCtx = context.applicationContext
        val resolver = appCtx.contentResolver
        val targetDir = dir(appCtx)
        val saved = ArrayList<String>(uris.size.coerceAtMost(maxCount))

        for (uri in uris.take(maxCount)) {
            val mime = resolver.getType(uri).orEmpty().lowercase()
            val ext = when {
                mime.contains("jpeg") || mime.contains("jpg") -> "jpg"
                mime.contains("webp") -> "webp"
                else -> "png"
            }
            val fileName = "att_${UUID.randomUUID()}.$ext"
            val dest = File(targetDir, fileName)
            val copied = runCatching {
                resolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                } ?: return@runCatching false
                dest.exists() && dest.length() > 0L
            }.getOrDefault(false)
            if (copied) {
                saved += fileName
            } else {
                runCatching { dest.delete() }
            }
        }
        return saved
    }

    /**
     * Returns the most recent screenshot MediaStore URI ONLY if media permission is already granted
     * (never prompts for permission; Photo Picker handles zero-permission picking).
     */
    fun findLatestScreenshotUri(context: Context): Uri? {
        if (!ScreenshotHelper.hasMediaReadPermission(context)) return null
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.RELATIVE_PATH,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.IS_PENDING
        )
        return runCatching {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Images.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                val relCol = cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
                val bucketCol = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val pendingCol = cursor.getColumnIndex(MediaStore.Images.Media.IS_PENDING)
                var inspected = 0
                while (cursor.moveToNext() && inspected < 25) {
                    inspected++
                    val pending = if (pendingCol >= 0) cursor.getInt(pendingCol) else 0
                    if (pending != 0) continue
                    val name = if (nameCol >= 0) cursor.getString(nameCol) else null
                    val rel = if (relCol >= 0) cursor.getString(relCol) else null
                    val bucket = if (bucketCol >= 0) cursor.getString(bucketCol) else null
                    if (ScreenshotHelper.isScreenshotMetadata(rel, bucket, name) && idCol >= 0) {
                        val id = cursor.getLong(idCol)
                        return@use Uri.withAppendedPath(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            id.toString()
                        )
                    }
                }
                null
            }
        }.getOrNull()
    }

    fun peekThumbnail(fileName: String, maxPx: Int = 256): Bitmap? {
        val cached = thumbCache.get("${fileName}_$maxPx")
        return cached?.takeIf { !it.isRecycled }
    }

    fun loadThumbnail(context: Context, fileName: String, maxPx: Int = 256): Bitmap? {
        val cacheKey = "${fileName}_$maxPx"
        thumbCache.get(cacheKey)?.let { if (!it.isRecycled) return it }
        val file = resolveFile(context, fileName) ?: return null
        val decoded = decodeSampledBitmap(file, maxPx) ?: return null
        thumbCache.put(cacheKey, decoded)
        return decoded
    }

    fun loadPreviewBitmap(context: Context, fileName: String, maxPx: Int = 1440): Bitmap? {
        val file = resolveFile(context, fileName) ?: return null
        return decodeSampledBitmap(file, maxPx)
    }

    private fun decodeSampledBitmap(file: File, maxPx: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return@runCatching null
        var sample = 1
        while (rawW / (sample * 2) >= maxPx || rawH / (sample * 2) >= maxPx) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        BitmapFactory.decodeFile(file.absolutePath, opts)
    }.getOrNull()

    fun deleteFiles(context: Context, fileNames: List<String>) {
        if (fileNames.isEmpty()) return
        val cacheKeys = thumbCache.snapshot().keys
        for (name in fileNames) {
            if (!isSafeFileName(name)) continue
            runCatching { File(dir(context), name).delete() }
            val prefix = "${name}_"
            for (key in cacheKeys) {
                if (key.startsWith(prefix)) {
                    thumbCache.remove(key)
                }
            }
        }
    }

    fun trimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            thumbCache.evictAll()
        }
    }

    /**
     * Removes unreferenced temporary handoff files older than 24h while keeping active notes intact.
     */
    fun pruneStaleOrphans(context: Context, activeFileNames: Set<String>) {
        val cutoff = System.currentTimeMillis() - ORPHAN_MAX_AGE_MS
        runCatching {
            dir(context).listFiles()?.forEach { file ->
                if (file.name !in activeFileNames && file.lastModified() < cutoff) {
                    file.delete()
                }
            }
        }
    }
}
