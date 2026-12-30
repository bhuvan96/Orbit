package com.orbit.launcher.updates

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.net.URI
import java.util.Locale

data class SemanticVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: String = ""
) : Comparable<SemanticVersion> {

    override fun compareTo(other: SemanticVersion): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        if (preRelease == other.preRelease) return 0
        if (preRelease.isEmpty()) return 1
        if (other.preRelease.isEmpty()) return -1

        val aParts = preRelease.split('.')
        val bParts = other.preRelease.split('.')
        val shared = minOf(aParts.size, bParts.size)
        for (i in 0 until shared) {
            val a = aParts[i]
            val b = bParts[i]
            if (a == b) continue
            val aNum = a.toIntOrNull()
            val bNum = b.toIntOrNull()
            return when {
                aNum != null && bNum != null -> aNum.compareTo(bNum)
                aNum != null -> -1
                bNum != null -> 1
                else -> a.compareTo(b)
            }
        }
        return aParts.size.compareTo(bParts.size)
    }

    companion object {
        fun parse(raw: String): SemanticVersion? {
            val trimmed = raw.trim().removePrefix("v").removePrefix("V")
            if (trimmed.isEmpty()) return null
            val withoutBuild = trimmed.substringBefore('+')
            val dashIdx = withoutBuild.indexOf('-')
            val core = if (dashIdx >= 0) withoutBuild.substring(0, dashIdx) else withoutBuild
            val pre = if (dashIdx >= 0) withoutBuild.substring(dashIdx + 1).trim() else ""
            val segments = core.split('.')
            if (segments.size !in 2..3) return null
            val major = segments[0].toIntOrNull()?.takeIf { it >= 0 } ?: return null
            val minor = segments[1].toIntOrNull()?.takeIf { it >= 0 } ?: return null
            val patch = if (segments.size == 3) {
                segments[2].toIntOrNull()?.takeIf { it >= 0 } ?: return null
            } else 0
            return SemanticVersion(major, minor, patch, pre)
        }
    }
}

data class AppUpdateRelease(
    val tagName: String,
    val versionName: String,
    val title: String,
    val releaseNotes: String,
    val publishedAtIso: String,
    val htmlUrl: String,
    val assetName: String,
    val assetSizeBytes: Long,
    val apiAssetUrl: String,
    val browserDownloadUrl: String,
    val expectedSha256: String?,
    val isPrerelease: Boolean,
    val isReleaseSignedApk: Boolean
)

sealed interface AppUpdateState {
    data object Idle : AppUpdateState
    data object Checking : AppUpdateState
    data class UpToDate(val currentVersion: String, val checkedAtMs: Long) : AppUpdateState
    data class Available(
        val release: AppUpdateRelease,
        val currentVersion: String,
        val checkedAtMs: Long
    ) : AppUpdateState

    data class Downloading(
        val release: AppUpdateRelease,
        val downloadedBytes: Long,
        val totalBytes: Long
    ) : AppUpdateState

    data class ReadyToInstall(
        val release: AppUpdateRelease,
        val apkFilePath: String,
        val verifiedSha256: String,
        val signatureMatchesInstalled: Boolean,
        val sha256MatchedExpected: Boolean = true
    ) : AppUpdateState

    data class NeedsToken(val repo: String, val message: String) : AppUpdateState
    data class Error(val message: String, val canRetry: Boolean = true) : AppUpdateState
}

object AppUpdateSecurity {
    private val REPO_SLUG_REGEX = Regex("^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$")
    private val UNSAFE_FILE_CHARS = Regex("[^A-Za-z0-9._-]")
    private const val MAX_REPO_LEN = 140
    private const val MAX_FILE_TOKEN_LEN = 48

    fun isValidRepoSlug(raw: String): Boolean {
        val clean = raw.trim()
        if (clean.length !in 3..MAX_REPO_LEN) return false
        if (clean.contains("..")) return false
        return REPO_SLUG_REGEX.matches(clean)
    }

    fun isAllowedDownloadUrl(raw: String): Boolean {
        val clean = raw.trim()
        if (!clean.startsWith("https://", ignoreCase = true)) return false
        val host = runCatching { URI(clean).host?.lowercase(Locale.US) }.getOrNull() ?: return false
        if (host.isEmpty()) return false
        return host == "api.github.com" ||
            host == "github.com" ||
            host == "objects.githubusercontent.com" ||
            host.endsWith(".github.com") ||
            host.endsWith(".githubusercontent.com")
    }

    fun sanitizeFileToken(raw: String): String {
        val cleaned = UNSAFE_FILE_CHARS.replace(raw.trim(), "_")
            .trim('.', '_', '-')
            .take(MAX_FILE_TOKEN_LEN)
        return cleaned.ifEmpty { "update" }
    }
}

object GitHubReleaseParser {
    private val json = Json { ignoreUnknownKeys = true }
    private val BODY_SHA256_REGEX = Regex("(?i)sha-?256[^\\r\\n]{0,120}?\\b([0-9a-f]{64})\\b")
    private val HEX_64_REGEX = Regex("^[0-9a-fA-F]{64}$")

    fun parseNewestApkRelease(rawJson: String): AppUpdateRelease? {
        if (rawJson.isBlank()) return null
        val root = runCatching { json.parseToJsonElement(rawJson) }.getOrNull() as? JsonArray ?: return null

        val candidates = ArrayList<Pair<SemanticVersion, AppUpdateRelease>>(root.size)
        for (item in root) {
            val obj = item as? JsonObject ?: continue
            if (obj.boolean("draft") == true) continue
            val tagName = obj.string("tag_name").orEmpty().trim()
            val semVer = SemanticVersion.parse(tagName) ?: continue
            val assets = obj["assets"] as? JsonArray ?: continue

            val parsedAsset = selectBestApkAsset(assets) ?: continue
            val body = obj.string("body").orEmpty().trim()
            val expectedSha = parsedAsset.digestSha256 ?: extractSha256FromBody(body)
            val htmlUrl = obj.string("html_url").orEmpty().trim()
                .takeIf { AppUpdateSecurity.isAllowedDownloadUrl(it) }.orEmpty()

            val release = AppUpdateRelease(
                tagName = tagName,
                versionName = tagName.removePrefix("v").removePrefix("V"),
                title = obj.string("name").orEmpty().trim().ifEmpty { "Orbit $tagName" },
                releaseNotes = body,
                publishedAtIso = obj.string("published_at").orEmpty().trim(),
                htmlUrl = htmlUrl,
                assetName = parsedAsset.name,
                assetSizeBytes = parsedAsset.sizeBytes,
                apiAssetUrl = parsedAsset.apiUrl,
                browserDownloadUrl = parsedAsset.browserUrl,
                expectedSha256 = expectedSha,
                isPrerelease = obj.boolean("prerelease") == true,
                isReleaseSignedApk = parsedAsset.isReleaseSigned
            )
            candidates += semVer to release
        }

        return candidates.maxWithOrNull(
            compareBy<Pair<SemanticVersion, AppUpdateRelease>> { it.first }
                .thenBy { it.second.publishedAtIso }
        )?.second
    }

    fun isNewerVersion(candidateVersion: String, currentVersion: String): Boolean {
        val candidate = SemanticVersion.parse(candidateVersion) ?: return false
        val current = SemanticVersion.parse(currentVersion)
            ?: return candidateVersion.trim().isNotEmpty() && candidateVersion.trim() != currentVersion.trim()
        return candidate > current
    }

    private data class ParsedApkAsset(
        val name: String,
        val sizeBytes: Long,
        val apiUrl: String,
        val browserUrl: String,
        val digestSha256: String?,
        val isReleaseSigned: Boolean
    )

    private fun selectBestApkAsset(assets: JsonArray): ParsedApkAsset? {
        val apkAssets = ArrayList<ParsedApkAsset>()
        for (assetEl in assets) {
            val asset = assetEl as? JsonObject ?: continue
            val name = asset.string("name").orEmpty().trim()
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            val rawApiUrl = asset.string("url").orEmpty().trim()
            val rawBrowserUrl = asset.string("browser_download_url").orEmpty().trim()
            val safeApiUrl = rawApiUrl.takeIf { AppUpdateSecurity.isAllowedDownloadUrl(it) }.orEmpty()
            val safeBrowserUrl = rawBrowserUrl.takeIf { AppUpdateSecurity.isAllowedDownloadUrl(it) }.orEmpty()
            if (safeApiUrl.isEmpty() && safeBrowserUrl.isEmpty()) continue

            val sizeBytes = asset.long("size")?.coerceAtLeast(0L) ?: 0L
            val rawDigest = asset.string("digest").orEmpty().trim()
            val digestSha = if (rawDigest.startsWith("sha256:", ignoreCase = true)) {
                rawDigest.substring(7).trim().lowercase(Locale.US).takeIf { HEX_64_REGEX.matches(it) }
            } else {
                null
            }
            val lowerName = name.lowercase(Locale.US)
            val isReleaseSigned = lowerName.endsWith("-release.apk") ||
                (lowerName.contains("release") && !lowerName.contains("debug") && !lowerName.contains("unsigned"))
            apkAssets += ParsedApkAsset(
                name = name,
                sizeBytes = sizeBytes,
                apiUrl = safeApiUrl,
                browserUrl = safeBrowserUrl,
                digestSha256 = digestSha,
                isReleaseSigned = isReleaseSigned
            )
        }
        return apkAssets.maxWithOrNull(
            compareBy<ParsedApkAsset> { it.isReleaseSigned }
                .thenBy { !it.name.lowercase(Locale.US).contains("unsigned") }
                .thenBy { it.sizeBytes }
        )
    }

    private fun extractSha256FromBody(body: String): String? {
        if (body.isBlank()) return null
        return BODY_SHA256_REGEX.find(body)?.groupValues?.getOrNull(1)?.lowercase(Locale.US)
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.boolean(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull
}
