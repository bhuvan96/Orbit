package com.orbit.launcher.updates

import android.content.Context
import android.content.SharedPreferences
import com.orbit.launcher.BuildConfig
import com.orbit.launcher.core.VaultCipher
import com.orbit.launcher.core.VaultCrypto

/**
 * Device-local secure storage for the optional read-only GitHub token (encrypted with
 * Android Keystore AES-256-GCM) and lightweight update-check metadata.
 * Excluded from Android Auto Backup and never included in `.orbit.json` exports.
 */
class UpdateTokenStore internal constructor(
    private val prefs: SharedPreferences,
    private val cipher: VaultCipher,
    private val defaultRepo: String
) {
    constructor(context: Context) : this(
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        cipher = VaultCrypto.defaultCipher(),
        defaultRepo = BuildConfig.ORBIT_UPDATE_REPO
    )

    fun hasToken(): Boolean = !prefs.getString(KEY_PAT_ENC, null).isNullOrBlank()

    fun readToken(): String? {
        val encrypted = prefs.getString(KEY_PAT_ENC, null)?.takeIf { it.isNotBlank() } ?: return null
        return cipher.decrypt(encrypted)?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun saveToken(raw: String): Boolean {
        val clean = raw.trim()
        if (clean.isEmpty() || clean.length > MAX_TOKEN_CHARS || clean.any { it.isWhitespace() || it.code < 32 }) {
            return false
        }
        val encrypted = cipher.encrypt(clean)
        val preview = buildMaskedPreview(clean)
        prefs.edit()
            .putString(KEY_PAT_ENC, encrypted)
            .putString(KEY_PAT_HINT, preview)
            .remove(KEY_LAST_ETAG)
            .remove(KEY_BACKOFF_UNTIL_MS)
            .apply()
        return true
    }

    fun clearToken() {
        prefs.edit()
            .remove(KEY_PAT_ENC)
            .remove(KEY_PAT_HINT)
            .remove(KEY_LAST_ETAG)
            .remove(KEY_BACKOFF_UNTIL_MS)
            .apply()
    }

    fun maskedTokenPreview(): String? =
        if (hasToken()) prefs.getString(KEY_PAT_HINT, null)?.takeIf { it.isNotBlank() } ?: "••••" else null

    fun repoSlug(): String {
        val saved = prefs.getString(KEY_UPDATE_REPO, null)?.trim().orEmpty()
        return if (AppUpdateSecurity.isValidRepoSlug(saved)) saved else defaultRepo
    }

    fun saveRepoSlug(raw: String): Boolean {
        val clean = raw.trim()
        if (!AppUpdateSecurity.isValidRepoSlug(clean)) return false
        prefs.edit()
            .putString(KEY_UPDATE_REPO, clean)
            .remove(KEY_LAST_CHECK_MS)
            .remove(KEY_DISMISSED_TAG)
            .remove(KEY_LAST_ETAG)
            .remove(KEY_BACKOFF_UNTIL_MS)
            .apply()
        return true
    }

    fun lastCheckAtMs(): Long = prefs.getLong(KEY_LAST_CHECK_MS, 0L)

    fun recordCheckNow(nowMs: Long) {
        prefs.edit()
            .putLong(KEY_LAST_CHECK_MS, nowMs)
            .remove(KEY_BACKOFF_UNTIL_MS)
            .apply()
    }

    fun lastEtag(): String? =
        prefs.getString(KEY_LAST_ETAG, null)?.takeIf { it.isNotBlank() }

    fun saveEtag(etag: String?) {
        val clean = etag?.trim()?.takeIf { it.isNotEmpty() }
        if (clean != null) {
            prefs.edit().putString(KEY_LAST_ETAG, clean).apply()
        } else {
            prefs.edit().remove(KEY_LAST_ETAG).apply()
        }
    }

    fun backoffUntilMs(): Long = prefs.getLong(KEY_BACKOFF_UNTIL_MS, 0L)

    fun setBackoffUntilMs(untilMs: Long) {
        prefs.edit().putLong(KEY_BACKOFF_UNTIL_MS, untilMs.coerceAtLeast(0L)).apply()
    }

    fun clearBackoff() {
        prefs.edit().remove(KEY_BACKOFF_UNTIL_MS).apply()
    }

    fun dismissedBannerTag(): String? =
        prefs.getString(KEY_DISMISSED_TAG, null)?.takeIf { it.isNotBlank() }

    fun dismissBannerForTag(tag: String) {
        prefs.edit().putString(KEY_DISMISSED_TAG, tag.trim()).apply()
    }

    private fun buildMaskedPreview(token: String): String {
        val prefix = when {
            token.startsWith("github_pat_") -> "github_pat_"
            token.startsWith("ghp_") -> "ghp_"
            token.startsWith("gho_") -> "gho_"
            else -> ""
        }
        val suffix = if (token.length > prefix.length + 4) token.takeLast(4) else ""
        return (prefix + "••••" + suffix).take(20)
    }

    companion object {
        const val PREFS_NAME = "orbit_updater_secure"
        private const val KEY_PAT_ENC = "github_pat_enc"
        private const val KEY_PAT_HINT = "github_pat_hint"
        private const val KEY_UPDATE_REPO = "update_repo"
        private const val KEY_LAST_CHECK_MS = "last_check_ms"
        private const val KEY_LAST_ETAG = "last_etag"
        private const val KEY_BACKOFF_UNTIL_MS = "backoff_until_ms"
        private const val KEY_DISMISSED_TAG = "dismissed_banner_tag"
        private const val MAX_TOKEN_CHARS = 512
    }
}
