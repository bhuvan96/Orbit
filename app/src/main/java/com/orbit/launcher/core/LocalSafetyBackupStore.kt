package com.orbit.launcher.core

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
data class SafetyBackupMeta(
    val id: String,
    val reason: String,
    val createdAtMs: Long,
    val byteSize: Int
)

@Serializable
private data class SafetyBackupIndex(
    val entries: List<SafetyBackupMeta> = emptyList()
)

/**
 * Rolling 3-slot local safety snapshot store kept strictly inside `filesDir/safety_backups/`
 * (excluded from cloud backup and device transfer). Uses atomic temp-file writes and rename.
 */
class LocalSafetyBackupStore(private val dir: File) {

    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val indexFile: File get() = File(dir, INDEX_FILE_NAME)

    fun capture(
        reason: String,
        backupJson: String,
        nowMs: Long = System.currentTimeMillis()
    ): SafetyBackupMeta? = synchronized(lock) {
        if (backupJson.isBlank()) return null
        val bytes = backupJson.toByteArray(Charsets.UTF_8)
        if (bytes.size > OrbitBackupManager.MAX_BACKUP_BYTES) return null

        if (!dir.exists() && !dir.mkdirs()) return null

        val id = "${nowMs}_${UUID.randomUUID().toString().take(8)}"
        val target = File(dir, "$id$SNAPSHOT_SUFFIX")
        if (!writeAtomic(target, bytes)) return null

        val cleanReason = reason.trim().take(64).ifEmpty { "Safety Snapshot" }
        val meta = SafetyBackupMeta(
            id = id,
            reason = cleanReason,
            createdAtMs = nowMs,
            byteSize = bytes.size
        )

        val current = readIndexUnlocked().filter { isSafeId(it.id) && File(dir, "${it.id}$SNAPSHOT_SUFFIX").exists() }
        val combined = (listOf(meta) + current).sortedByDescending { it.createdAtMs }
        val kept = combined.take(MAX_SLOTS)
        val evicted = combined.drop(MAX_SLOTS)
        for (old in evicted) {
            runCatching { File(dir, "${old.id}$SNAPSHOT_SUFFIX").delete() }
        }

        writeIndexUnlocked(kept)
        meta
    }

    fun list(): List<SafetyBackupMeta> = synchronized(lock) {
        if (!dir.exists()) return emptyList()
        val entries = readIndexUnlocked()
        val valid = entries
            .filter { isSafeId(it.id) && File(dir, "${it.id}$SNAPSHOT_SUFFIX").exists() }
            .sortedByDescending { it.createdAtMs }
            .take(MAX_SLOTS)
        if (valid.size != entries.size) {
            writeIndexUnlocked(valid)
        }
        valid
    }

    fun readJson(id: String): String? = synchronized(lock) {
        if (!isSafeId(id)) return null
        val f = File(dir, "$id$SNAPSHOT_SUFFIX")
        if (!f.exists() || !f.isFile) return null
        val len = f.length()
        if (len <= 0L || len > OrbitBackupManager.MAX_BACKUP_BYTES) return null
        OrbitLog.runLogged(TAG, "readSafetySnapshot") { f.readText(Charsets.UTF_8) }.getOrNull()
    }

    fun clearAll() {
        synchronized(lock) {
            if (!dir.exists()) return
            dir.listFiles()?.forEach { f -> runCatching { f.delete() } }
        }
    }

    private fun readIndexUnlocked(): List<SafetyBackupMeta> {
        if (!indexFile.exists()) return emptyList()
        return OrbitLog.runLogged(TAG, "readIndex") {
            json.decodeFromString<SafetyBackupIndex>(indexFile.readText(Charsets.UTF_8)).entries
        }.getOrDefault(emptyList())
    }

    private fun writeIndexUnlocked(entries: List<SafetyBackupMeta>) {
        val raw = json.encodeToString(SafetyBackupIndex(entries)).toByteArray(Charsets.UTF_8)
        writeAtomic(indexFile, raw)
    }

    private fun writeAtomic(target: File, bytes: ByteArray): Boolean {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        return OrbitLog.runLogged(TAG, "writeAtomic") {
            tmp.outputStream().use { out ->
                out.write(bytes)
                out.flush()
                runCatching { out.fd.sync() }
            }
            if (!tmp.renameTo(target)) {
                if (target.exists()) target.delete()
                check(tmp.renameTo(target)) { "Atomic rename failed for ${target.name}" }
            }
            true
        }.getOrDefault(false).also { ok ->
            if (!ok) runCatching { tmp.delete() }
        }
    }

    private fun isSafeId(id: String): Boolean {
        if (id.isBlank() || id.length > 80) return false
        return id.all { it.isLetterOrDigit() || it == '_' || it == '-' }
    }

    companion object {
        const val DIR_NAME = "safety_backups"
        const val MAX_SLOTS = 3
        private const val INDEX_FILE_NAME = "meta.json"
        private const val SNAPSHOT_SUFFIX = ".orbit.json"
        private const val TAG = "SafetyBackup"

        fun forContext(context: Context): LocalSafetyBackupStore =
            LocalSafetyBackupStore(File(context.applicationContext.filesDir, DIR_NAME))
    }
}
