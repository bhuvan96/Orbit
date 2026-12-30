package com.orbit.launcher.updates

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.orbit.launcher.BuildConfig
import com.orbit.launcher.core.OrbitLog
import com.orbit.launcher.core.OrbitStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

/**
 * Passive, zero-polling in-app updater backed by GitHub Releases.
 * Supports public repositories directly and private repositories via an Android-Keystore-encrypted
 * read-only token, stripping `Authorization` headers across cross-host redirects.
 */
class AppUpdateEngine(
    private val context: Context,
    private val store: OrbitStore,
    val tokenStore: UpdateTokenStore = UpdateTokenStore(context),
    val currentVersionName: String = BuildConfig.VERSION_NAME,
    val currentVersionCode: Int = BuildConfig.VERSION_CODE,
    private val nowMsProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    private val checkInFlight = AtomicBoolean(false)

    @Volatile
    private var activeDownloadJob: Job? = null

    @Volatile
    private var lastCandidateRelease: AppUpdateRelease? = null

    fun repoSlug(): String = tokenStore.repoSlug()

    fun checkIfStaleAsync(scope: CoroutineScope) {
        if (!store.prefs.value.autoCheckUpdatesEnabled) return
        val current = _state.value
        if (current is AppUpdateState.Checking ||
            current is AppUpdateState.Downloading ||
            current is AppUpdateState.ReadyToInstall ||
            current is AppUpdateState.Available ||
            current is AppUpdateState.NeedsToken
        ) {
            return
        }
        val now = nowMsProvider()
        if (now < tokenStore.backoffUntilMs()) return
        val elapsed = now - tokenStore.lastCheckAtMs()
        if (elapsed in 0 until CHECK_INTERVAL_MS) return
        if (!hasValidatedInternet()) return
        scope.launch { checkForUpdates(force = false) }
    }

    suspend fun checkForUpdates(force: Boolean = true): AppUpdateState {
        val current = _state.value
        if (current is AppUpdateState.Downloading) return current
        if (!checkInFlight.compareAndSet(false, true)) return _state.value
        val previousState = _state.value
        _state.value = AppUpdateState.Checking
        return try {
            val result = withContext(Dispatchers.IO) { fetchLatestReleaseState(force, previousState) }
            _state.value = result
            result
        } finally {
            checkInFlight.set(false)
        }
    }

    private fun fetchLatestReleaseState(force: Boolean, previousState: AppUpdateState): AppUpdateState {
        val repo = tokenStore.repoSlug()
        val token = tokenStore.readToken()
        val apiUrl = "https://api.github.com/repos/$repo/releases?per_page=10"
        val etag = if (!force) tokenStore.lastEtag() else null
        var conn: HttpURLConnection? = null
        return try {
            conn = openFollowingSafeRedirects(
                initialUrl = apiUrl,
                authToken = token,
                acceptHeader = "application/vnd.github+json",
                readTimeoutMs = READ_TIMEOUT_MS,
                ifNoneMatch = etag,
                includeApiVersion = true
            )
            if (conn == null) {
                val now = nowMsProvider()
                tokenStore.setBackoffUntilMs(now + ERROR_BACKOFF_MS)
                return if (force) AppUpdateState.Error("Blocked or invalid GitHub API redirect.")
                else AppUpdateState.Idle
            }
            val code = conn.responseCode
            val now = nowMsProvider()
            when (code) {
                HttpURLConnection.HTTP_NOT_MODIFIED -> {
                    tokenStore.recordCheckNow(now)
                    when (previousState) {
                        is AppUpdateState.Available,
                        is AppUpdateState.ReadyToInstall -> previousState
                        else -> lastCandidateRelease?.takeIf {
                            GitHubReleaseParser.isNewerVersion(it.versionName, currentVersionName)
                        }?.let { rel ->
                            val cachedApk = findVerifiedCachedApk(rel)
                            if (cachedApk != null) {
                                AppUpdateState.ReadyToInstall(
                                    release = rel,
                                    apkFilePath = cachedApk.file.absolutePath,
                                    verifiedSha256 = cachedApk.sha256,
                                    signatureMatchesInstalled = cachedApk.signatureMatchesInstalled,
                                    sha256MatchedExpected = cachedApk.sha256MatchedExpected
                                )
                            } else {
                                AppUpdateState.Available(rel, currentVersionName, now)
                            }
                        } ?: AppUpdateState.UpToDate(currentVersionName, now)
                    }
                }
                in 200..299 -> {
                    val (body, truncated) = readBoundedUtf8(conn)
                    if (truncated) {
                        tokenStore.setBackoffUntilMs(now + ERROR_BACKOFF_MS)
                        return AppUpdateState.Error("GitHub release metadata exceeded size limit.")
                    }
                    conn.getHeaderField("ETag")?.let { tokenStore.saveEtag(it) }
                    tokenStore.recordCheckNow(now)
                    val newest = GitHubReleaseParser.parseNewestApkRelease(body)
                    if (newest != null && GitHubReleaseParser.isNewerVersion(newest.versionName, currentVersionName)) {
                        lastCandidateRelease = newest
                        val cachedApk = findVerifiedCachedApk(newest)
                        if (cachedApk != null) {
                            AppUpdateState.ReadyToInstall(
                                release = newest,
                                apkFilePath = cachedApk.file.absolutePath,
                                verifiedSha256 = cachedApk.sha256,
                                signatureMatchesInstalled = cachedApk.signatureMatchesInstalled,
                                sha256MatchedExpected = cachedApk.sha256MatchedExpected
                            )
                        } else {
                            AppUpdateState.Available(newest, currentVersionName, now)
                        }
                    } else {
                        lastCandidateRelease = null
                        AppUpdateState.UpToDate(currentVersionName, now)
                    }
                }
                401 -> {
                    tokenStore.setBackoffUntilMs(now + AUTH_BACKOFF_MS)
                    AppUpdateState.NeedsToken(
                        repo = repo,
                        message = "Saved GitHub token was rejected or expired. Update your read-only token."
                    )
                }
                404 -> {
                    tokenStore.setBackoffUntilMs(now + AUTH_BACKOFF_MS)
                    AppUpdateState.NeedsToken(
                        repo = repo,
                        message = if (token.isNullOrBlank()) {
                            "Private repository detected — add a read-only GitHub token to check for updates."
                        } else {
                            "Repository not found or token lacks Contents (Read-only) access to $repo."
                        }
                    )
                }
                403 -> {
                    val remaining = conn.getHeaderField("X-RateLimit-Remaining")
                    if (remaining == "0") {
                        val backoffMs = parseRateLimitBackoffMs(
                            resetEpochSec = conn.getHeaderField("X-RateLimit-Reset"),
                            retryAfterSec = conn.getHeaderField("Retry-After"),
                            nowMs = now
                        )
                        tokenStore.setBackoffUntilMs(now + backoffMs)
                        AppUpdateState.Error("GitHub API rate limit reached. Try again later or add a read-only token.")
                    } else {
                        tokenStore.setBackoffUntilMs(now + AUTH_BACKOFF_MS)
                        AppUpdateState.NeedsToken(
                            repo = repo,
                            message = "GitHub access denied — ensure your token has Contents (Read-only) access to $repo."
                        )
                    }
                }
                else -> {
                    OrbitLog.w(TAG, "Release check HTTP $code")
                    tokenStore.setBackoffUntilMs(now + ERROR_BACKOFF_MS)
                    if (force) AppUpdateState.Error("GitHub returned HTTP $code. Try again shortly.")
                    else AppUpdateState.Idle
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            OrbitLog.w(TAG, "Release check failed: ${t.javaClass.simpleName}")
            tokenStore.setBackoffUntilMs(nowMsProvider() + ERROR_BACKOFF_MS)
            if (force) AppUpdateState.Error("Could not reach GitHub. Check your internet connection.")
            else AppUpdateState.Idle
        } finally {
            conn?.disconnect()
        }
    }

    private fun parseRateLimitBackoffMs(resetEpochSec: String?, retryAfterSec: String?, nowMs: Long): Long {
        retryAfterSec?.trim()?.toLongOrNull()?.takeIf { it > 0L }?.let { sec ->
            return (sec * 1000L).coerceIn(ERROR_BACKOFF_MS, MAX_RATE_LIMIT_BACKOFF_MS)
        }
        resetEpochSec?.trim()?.toLongOrNull()?.takeIf { it > 0L }?.let { epochSec ->
            val delta = epochSec * 1000L - nowMs
            if (delta > 0L) return delta.coerceIn(ERROR_BACKOFF_MS, MAX_RATE_LIMIT_BACKOFF_MS)
        }
        return DEFAULT_RATE_LIMIT_BACKOFF_MS
    }

    fun startDownload(scope: CoroutineScope, release: AppUpdateRelease) {
        activeDownloadJob?.cancel()
        lastCandidateRelease = release
        var launchedJob: Job? = null
        launchedJob = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            val dir = apkUpdatesDir()
            if (!dir.exists() && !dir.mkdirs()) {
                _state.value = AppUpdateState.Error("Could not create update cache folder.")
                return@launch
            }
            val safeTag = AppUpdateSecurity.sanitizeFileToken(release.tagName)
            val uniqueId = UUID.randomUUID().toString().take(8)
            val partFile = File(dir, "orbit-$safeTag-$uniqueId.apk.part")
            val finalFile = File(dir, "orbit-$safeTag.apk")
            val connRef = AtomicReference<HttpURLConnection?>(null)
            val cancelHandle = coroutineContext.job.invokeOnCompletion { cause ->
                if (cause is CancellationException) {
                    runCatching { connRef.get()?.disconnect() }
                }
            }
            try {
                val token = tokenStore.readToken()
                val useApiAsset = !token.isNullOrBlank() &&
                    release.apiAssetUrl.startsWith("https://api.github.com/", ignoreCase = true)
                val initialUrl = if (useApiAsset) release.apiAssetUrl else release.browserDownloadUrl
                if (!AppUpdateSecurity.isAllowedDownloadUrl(initialUrl)) {
                    _state.value = AppUpdateState.Error("Blocked untrusted download URL.")
                    return@launch
                }

                val conn = openFollowingSafeRedirects(
                    initialUrl = initialUrl,
                    authToken = if (useApiAsset) token else null,
                    acceptHeader = if (useApiAsset) "application/octet-stream" else "*/*"
                )
                if (conn == null) {
                    _state.value = AppUpdateState.Error("Could not follow GitHub download redirect.")
                    return@launch
                }
                connRef.set(conn)
                coroutineContext.ensureActive()
                val code = conn.responseCode
                if (code !in 200..299) {
                    _state.value = if (code == 401 || code == 403 || code == 404) {
                        AppUpdateState.NeedsToken(
                            repo = tokenStore.repoSlug(),
                            message = "Could not download update asset (HTTP $code). Verify your read-only GitHub token."
                        )
                    } else {
                        AppUpdateState.Error("Download failed (HTTP $code).")
                    }
                    return@launch
                }

                val contentLength = conn.contentLengthLong.takeIf { it > 0L } ?: release.assetSizeBytes
                if (contentLength > MAX_APK_BYTES) {
                    _state.value = AppUpdateState.Error("Update file exceeds maximum allowed size.")
                    return@launch
                }

                _state.value = AppUpdateState.Downloading(release, 0L, contentLength)
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                var lastEmitMs = 0L
                val buffer = ByteArray(16 * 1024)

                BufferedInputStream(conn.inputStream).use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            downloaded += read
                            if (downloaded > MAX_APK_BYTES) {
                                error("APK exceeds size limit")
                            }
                            digest.update(buffer, 0, read)
                            output.write(buffer, 0, read)
                            val now = nowMsProvider()
                            if (now - lastEmitMs >= PROGRESS_EMIT_INTERVAL_MS) {
                                lastEmitMs = now
                                _state.value = AppUpdateState.Downloading(release, downloaded, contentLength)
                            }
                        }
                        output.fd.sync()
                    }
                }

                if (downloaded <= 0L) {
                    partFile.delete()
                    _state.value = AppUpdateState.Error("Downloaded update file was empty.")
                    return@launch
                }

                val computedSha = digest.digest().toHexLower()
                val expectedSha = release.expectedSha256?.lowercase(Locale.US)
                if (expectedSha != null && computedSha != expectedSha) {
                    partFile.delete()
                    _state.value = AppUpdateState.Error("SHA-256 verification failed. The download may be corrupted.")
                    return@launch
                }
                val shaMatched = expectedSha != null && computedSha == expectedSha

                val apkCheck = verifyDownloadedApk(partFile)
                if (apkCheck == null) {
                    partFile.delete()
                    _state.value = AppUpdateState.Error("Downloaded file is not a valid newer Orbit APK.")
                    return@launch
                }

                // Keep only the newest verified APK in cache
                dir.listFiles()?.forEach { f ->
                    if (f.name.endsWith(".apk") && f.absolutePath != finalFile.absolutePath) {
                        f.delete()
                    }
                }
                if (finalFile.exists()) finalFile.delete()
                if (!partFile.renameTo(finalFile)) {
                    partFile.copyTo(finalFile, overwrite = true)
                    partFile.delete()
                }
                _state.value = AppUpdateState.ReadyToInstall(
                    release = release,
                    apkFilePath = finalFile.absolutePath,
                    verifiedSha256 = computedSha,
                    signatureMatchesInstalled = apkCheck.signatureMatchesInstalled,
                    sha256MatchedExpected = shaMatched
                )
            } catch (ce: CancellationException) {
                partFile.delete()
                if (activeDownloadJob === launchedJob) {
                    val fallback = lastCandidateRelease
                    _state.value = if (fallback != null) {
                        AppUpdateState.Available(fallback, currentVersionName, nowMsProvider())
                    } else {
                        AppUpdateState.Idle
                    }
                }
                throw ce
            } catch (t: Throwable) {
                partFile.delete()
                OrbitLog.w(TAG, "APK download failed: ${t.javaClass.simpleName}")
                if (activeDownloadJob === launchedJob) {
                    _state.value = AppUpdateState.Error("Download failed. Check your connection and try again.")
                }
            } finally {
                cancelHandle.dispose()
                connRef.getAndSet(null)?.disconnect()
            }
        }
        activeDownloadJob = launchedJob
        launchedJob.start()
    }

    fun cancelDownload() {
        val job = activeDownloadJob
        activeDownloadJob = null
        job?.cancel()
        CoroutineScope(Dispatchers.IO).launch { deletePartFiles() }
        val fallback = lastCandidateRelease
        _state.value = if (fallback != null) {
            AppUpdateState.Available(fallback, currentVersionName, nowMsProvider())
        } else {
            AppUpdateState.Idle
        }
    }

    fun canInstallPackages(): Boolean =
        runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)

    fun createUnknownSourcesSettingsIntent(): Intent = Intent(
        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        Uri.parse("package:${context.packageName}")
    )

    fun createInstallApkIntent(apkFilePath: String): Intent? {
        val dir = apkUpdatesDir()
        val file = File(apkFilePath)
        val insideCache = runCatching {
            file.canonicalPath.startsWith(dir.canonicalPath + File.separator)
        }.getOrDefault(false)
        if (!insideCache || !file.exists() || !file.isFile) return null
        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull() ?: return null
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun cleanupInstalledUpdateCache() {
        val dir = apkUpdatesDir()
        if (!dir.exists()) return
        val now = nowMsProvider()
        val pm = context.packageManager
        dir.listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            if (file.name.endsWith(".part")) {
                file.delete()
                return@forEach
            }
            if (!file.name.endsWith(".apk")) return@forEach
            val staleAge = (now - file.lastModified()) > CACHE_MAX_AGE_MS
            val archiveInfo = runCatching {
                pm.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(0L))
            }.getOrNull()
            val archivedVersion = archiveInfo?.versionName.orEmpty()
            val notNewer = archiveInfo == null ||
                archiveInfo.packageName != context.packageName ||
                !GitHubReleaseParser.isNewerVersion(archivedVersion, currentVersionName)
            if (staleAge || notNewer) {
                file.delete()
            }
        }
    }

    fun dismissHomeBanner(tagName: String) {
        tokenStore.dismissBannerForTag(tagName)
    }

    fun shouldShowHomeBanner(current: AppUpdateState): AppUpdateRelease? {
        val available = current as? AppUpdateState.Available ?: return null
        return if (available.release.tagName != tokenStore.dismissedBannerTag()) {
            available.release
        } else {
            null
        }
    }

    private data class CachedApkMatch(
        val file: File,
        val sha256: String,
        val signatureMatchesInstalled: Boolean,
        val sha256MatchedExpected: Boolean
    )

    private data class ApkVerification(
        val signatureMatchesInstalled: Boolean
    )

    private fun findVerifiedCachedApk(release: AppUpdateRelease): CachedApkMatch? {
        val dir = apkUpdatesDir()
        val safeTag = AppUpdateSecurity.sanitizeFileToken(release.tagName)
        val file = File(dir, "orbit-$safeTag.apk")
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        val sha = computeFileSha256(file) ?: return null
        val expected = release.expectedSha256?.lowercase(Locale.US)
        if (expected != null && sha != expected) {
            file.delete()
            return null
        }
        val check = verifyDownloadedApk(file) ?: run {
            file.delete()
            return null
        }
        return CachedApkMatch(
            file = file,
            sha256 = sha,
            signatureMatchesInstalled = check.signatureMatchesInstalled,
            sha256MatchedExpected = expected != null && sha == expected
        )
    }

    private fun verifyDownloadedApk(file: File): ApkVerification? {
        val pm = context.packageManager
        val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
        val archiveInfo = runCatching { pm.getPackageArchiveInfo(file.absolutePath, flags) }.getOrNull()
            ?: return null
        if (archiveInfo.packageName != context.packageName) return null
        val archiveVer = archiveInfo.versionName?.let { SemanticVersion.parse(it) }
        val installedVer = SemanticVersion.parse(currentVersionName)
        if (archiveVer != null && installedVer != null && archiveVer <= installedVer) {
            return null
        }
        val installedInfo = runCatching { pm.getPackageInfo(context.packageName, flags) }.getOrNull()
            ?: return ApkVerification(signatureMatchesInstalled = false)
        val archiveCerts = signingCertDigests(archiveInfo)
        val installedCerts = signingCertDigests(installedInfo)
        val eitherMultiSigner = archiveInfo.signingInfo?.hasMultipleSigners() == true ||
            installedInfo.signingInfo?.hasMultipleSigners() == true
        val matches = archiveCerts.isNotEmpty() && installedCerts.isNotEmpty() &&
            if (eitherMultiSigner) {
                archiveCerts == installedCerts
            } else {
                archiveCerts.intersect(installedCerts).isNotEmpty()
            }
        return ApkVerification(signatureMatchesInstalled = matches)
    }

    private fun signingCertDigests(info: PackageInfo): Set<String> {
        val signingInfo = info.signingInfo ?: return emptySet()
        val sigs: Array<Signature> = if (signingInfo.hasMultipleSigners()) {
            signingInfo.apkContentsSigners
        } else {
            signingInfo.signingCertificateHistory ?: signingInfo.apkContentsSigners
        } ?: return emptySet()
        return sigs.mapTo(HashSet(sigs.size)) { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).toHexLower()
        }
    }

    private fun openFollowingSafeRedirects(
        initialUrl: String,
        authToken: String?,
        acceptHeader: String,
        readTimeoutMs: Int = DOWNLOAD_READ_TIMEOUT_MS,
        ifNoneMatch: String? = null,
        includeApiVersion: Boolean = false
    ): HttpURLConnection? {
        var currentUrl = initialUrl
        var sendAuth = !authToken.isNullOrBlank()
        val initialHost = runCatching { URL(initialUrl).host.lowercase(Locale.US) }.getOrNull()

        repeat(MAX_REDIRECTS + 1) {
            if (!AppUpdateSecurity.isAllowedDownloadUrl(currentUrl)) return null
            val currentHost = runCatching { URL(currentUrl).host.lowercase(Locale.US) }.getOrNull()
            // Never forward the GitHub Bearer token to another host (e.g., S3/objects.githubusercontent.com).
            if (currentHost != initialHost) {
                sendAuth = false
            }
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "OrbitLauncher/$currentVersionName (Android)")
                setRequestProperty("Accept", acceptHeader)
                if (!ifNoneMatch.isNullOrBlank() && currentHost == initialHost) {
                    setRequestProperty("If-None-Match", ifNoneMatch)
                }
                if (includeApiVersion && currentHost == "api.github.com") {
                    setRequestProperty("X-GitHub-Api-Version", GITHUB_API_VERSION)
                }
                if (sendAuth && !authToken.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $authToken")
                }
            }
            val code = conn.responseCode
            if (code in REDIRECT_CODES) {
                val location = conn.getHeaderField("Location")?.trim().orEmpty()
                conn.disconnect()
                if (location.isEmpty()) return null
                currentUrl = runCatching { URL(URL(currentUrl), location).toString() }.getOrNull() ?: return null
                return@repeat
            }
            return conn
        }
        return null
    }

    internal fun readBoundedUtf8(conn: HttpURLConnection): Pair<String, Boolean> =
        readBoundedUtf8(conn.inputStream, MAX_API_RESPONSE_CHARS)

    internal fun readBoundedUtf8(stream: java.io.InputStream, maxChars: Int = MAX_API_RESPONSE_CHARS): Pair<String, Boolean> {
        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
            val sb = StringBuilder(4096)
            val buf = CharArray(2048)
            var total = 0
            while (true) {
                val read = reader.read(buf)
                if (read <= 0) return sb.toString() to false
                total += read
                if (total > maxChars) return sb.toString() to true
                sb.append(buf, 0, read)
            }
        }
    }

    private fun computeFileSha256(file: File): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        digest.digest().toHexLower()
    }.getOrNull()

    private fun hasValidatedInternet(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun apkUpdatesDir(): File = File(context.cacheDir, APK_CACHE_DIR)

    private fun deletePartFiles() {
        apkUpdatesDir().listFiles()?.forEach { f ->
            if (f.name.endsWith(".part")) f.delete()
        }
    }

    private fun ByteArray.toHexLower(): String {
        val chars = CharArray(size * 2)
        for (i in indices) {
            val v = this[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(chars)
    }

    companion object {
        private const val TAG = "AppUpdateEngine"
        private const val APK_CACHE_DIR = "apk_updates"
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        private const val GITHUB_API_VERSION = "2022-11-28"
        private const val CONNECT_TIMEOUT_MS = 6_000
        private const val READ_TIMEOUT_MS = 10_000
        private const val DOWNLOAD_READ_TIMEOUT_MS = 20_000
        private const val PROGRESS_EMIT_INTERVAL_MS = 150L
        private const val MAX_API_RESPONSE_CHARS = 512_000
        private const val MAX_APK_BYTES = 150L * 1024L * 1024L
        private const val MAX_REDIRECTS = 5
        private const val CACHE_MAX_AGE_MS = 7L * 24L * 60L * 60L * 1000L
        private const val ERROR_BACKOFF_MS = 15L * 60L * 1000L
        private const val AUTH_BACKOFF_MS = 60L * 60L * 1000L
        private const val DEFAULT_RATE_LIMIT_BACKOFF_MS = 30L * 60L * 1000L
        private const val MAX_RATE_LIMIT_BACKOFF_MS = 2L * 60L * 60L * 1000L
        const val CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val HEX_CHARS = "0123456789abcdef".toCharArray()
    }
}
