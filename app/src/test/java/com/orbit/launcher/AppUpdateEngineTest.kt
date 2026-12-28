package com.orbit.launcher

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.orbit.launcher.core.InMemoryVaultCipher
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.updates.AppUpdateSecurity
import com.orbit.launcher.updates.GitHubReleaseParser
import com.orbit.launcher.updates.SemanticVersion
import com.orbit.launcher.updates.UpdateTokenStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppUpdateEngineTest {

    @Test
    fun semanticVersionParsesAndComparesCorrectly() {
        val v103 = SemanticVersion.parse("v1.0.3-modernized")!!
        val v103NoPrefix = SemanticVersion.parse("1.0.3-modernized")!!
        val v104Pre = SemanticVersion.parse("v1.0.4-modernized")!!
        val v104Stable = SemanticVersion.parse("1.0.4")!!
        val v1099 = SemanticVersion.parse("v1.0.99")!!
        val v110 = SemanticVersion.parse("v1.1.0")!!

        assertEquals(0, v103.compareTo(v103NoPrefix))
        assertTrue(v104Pre > v103)
        assertTrue(v104Stable > v104Pre)
        assertTrue(v110 > v1099)
        assertEquals(SemanticVersion(2, 1, 0, ""), SemanticVersion.parse("v2.1+build.7"))
        assertNull(SemanticVersion.parse("not-a-version"))
        assertNull(SemanticVersion.parse("1"))
        assertNull(SemanticVersion.parse("v1.2.3.4"))
        assertNull(SemanticVersion.parse("-1.0.0"))

        assertTrue(GitHubReleaseParser.isNewerVersion("1.0.4-modernized", "1.0.3-modernized"))
        assertFalse(GitHubReleaseParser.isNewerVersion("1.0.3-modernized", "1.0.3-modernized"))
        assertTrue(GitHubReleaseParser.isNewerVersion("1.0.4", "1.0.4-modernized"))
    }

    @Test
    fun gitHubReleaseParserSkipsDraftsPrefersSignedApkAndExtractsSha256() {
        val digestHex = "a".repeat(64)
        val bodyHex = "b".repeat(64)
        val payload = """
            [
              {
                "tag_name": "v9.9.9",
                "name": "Draft Release",
                "draft": true,
                "prerelease": false,
                "published_at": "2026-12-28T01:00:00Z",
                "html_url": "https://github.com/bhuvan96/Orbit/releases/tag/v9.9.9",
                "body": "",
                "assets": [
                  {
                    "name": "Orbit-v9.9.9-release.apk",
                    "size": 5000000,
                    "url": "https://api.github.com/repos/bhuvan96/Orbit/releases/assets/99",
                    "browser_download_url": "https://github.com/bhuvan96/Orbit/releases/download/v9.9.9/Orbit-v9.9.9-release.apk"
                  }
                ]
              },
              {
                "tag_name": "v1.0.4-modernized",
                "name": "Orbit v1.0.4-modernized",
                "draft": false,
                "prerelease": true,
                "published_at": "2026-12-27T20:00:00Z",
                "html_url": "https://github.com/bhuvan96/Orbit/releases/tag/v1.0.4-modernized",
                "body": "Notes with SHA-256 checksum: `$bodyHex`",
                "assets": [
                  {
                    "name": "Orbit-v1.0.4-modernized-debug.apk",
                    "size": 22000000,
                    "url": "https://api.github.com/repos/bhuvan96/Orbit/releases/assets/10",
                    "browser_download_url": "https://github.com/bhuvan96/Orbit/releases/download/v1.0.4-modernized/Orbit-v1.0.4-modernized-debug.apk",
                    "digest": "sha256:$digestHex"
                  },
                  {
                    "name": "Orbit-v1.0.4-modernized-release.apk",
                    "size": 5000000,
                    "url": "https://api.github.com/repos/bhuvan96/Orbit/releases/assets/11",
                    "browser_download_url": "https://github.com/bhuvan96/Orbit/releases/download/v1.0.4-modernized/Orbit-v1.0.4-modernized-release.apk"
                  }
                ]
              },
              {
                "tag_name": "v1.0.3-modernized",
                "name": "Orbit v1.0.3-modernized",
                "draft": false,
                "prerelease": true,
                "published_at": "2026-12-27T18:00:00Z",
                "html_url": "https://github.com/bhuvan96/Orbit/releases/tag/v1.0.3-modernized",
                "body": "Older release",
                "assets": [
                  {
                    "name": "Orbit-v1.0.3-modernized-debug.apk",
                    "size": 21900000,
                    "url": "https://api.github.com/repos/bhuvan96/Orbit/releases/assets/5",
                    "browser_download_url": "https://github.com/bhuvan96/Orbit/releases/download/v1.0.3-modernized/Orbit-v1.0.3-modernized-debug.apk"
                  }
                ]
              },
              {
                "tag_name": "v2.0.0",
                "name": "Bad Host",
                "draft": false,
                "prerelease": false,
                "published_at": "2026-12-28T02:00:00Z",
                "html_url": "https://evil.example.com/v2",
                "body": "",
                "assets": [
                  {
                    "name": "Orbit-v2.0.0-release.apk",
                    "size": 5000000,
                    "url": "http://api.github.com/repos/bhuvan96/Orbit/releases/assets/20",
                    "browser_download_url": "https://evil.example.com/Orbit-v2.0.0-release.apk"
                  }
                ]
              }
            ]
        """.trimIndent()

        val release = GitHubReleaseParser.parseNewestApkRelease(payload)
        assertNotNull(release)
        assertEquals("v1.0.4-modernized", release!!.tagName)
        assertEquals("Orbit-v1.0.4-modernized-release.apk", release.assetName)
        assertTrue(release.isReleaseSignedApk)
        assertEquals(bodyHex, release.expectedSha256)

        // Asset digest takes precedence over release body checksum
        val digestPayload = payload.replace(
            """"name": "Orbit-v1.0.4-modernized-release.apk",""",
            """"name": "Orbit-v1.0.4-modernized-release.apk", "digest": "sha256:${"c".repeat(64)}","""
        )
        val withDigest = GitHubReleaseParser.parseNewestApkRelease(digestPayload)
        assertEquals("c".repeat(64), withDigest!!.expectedSha256)
    }

    @Test
    fun appUpdateSecurityValidatesRepoSlugsAndDownloadUrls() {
        assertTrue(AppUpdateSecurity.isValidRepoSlug("bhuvan96/Orbit"))
        assertTrue(AppUpdateSecurity.isValidRepoSlug("my-org/orbit_launcher.app"))
        assertFalse(AppUpdateSecurity.isValidRepoSlug(""))
        assertFalse(AppUpdateSecurity.isValidRepoSlug("../evil/repo"))
        assertFalse(AppUpdateSecurity.isValidRepoSlug("bhuvan96/Orbit/extra"))
        assertFalse(AppUpdateSecurity.isValidRepoSlug("bhuvan96/Orb it"))

        assertTrue(AppUpdateSecurity.isAllowedDownloadUrl("https://api.github.com/repos/bhuvan96/Orbit/releases/assets/1"))
        assertTrue(AppUpdateSecurity.isAllowedDownloadUrl("https://github.com/bhuvan96/Orbit/releases/download/v1/app.apk"))
        assertTrue(AppUpdateSecurity.isAllowedDownloadUrl("https://objects.githubusercontent.com/some/path/app.apk"))
        assertTrue(AppUpdateSecurity.isAllowedDownloadUrl("https://release-assets.githubusercontent.com/app.apk"))
        assertFalse(AppUpdateSecurity.isAllowedDownloadUrl("http://github.com/bhuvan96/Orbit/releases/download/v1/app.apk"))
        assertFalse(AppUpdateSecurity.isAllowedDownloadUrl("https://evil.com/app.apk"))
        assertFalse(AppUpdateSecurity.isAllowedDownloadUrl("https://github.com.evil.com/app.apk"))
    }

    @Test
    fun updateTokenStoreEncryptsTokenNeverStoresPlaintextAndPersistsMetadata() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("test_updater_secure", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val store = UpdateTokenStore(prefs, InMemoryVaultCipher(), "bhuvan96/Orbit")

        assertFalse(store.hasToken())
        assertNull(store.readToken())
        assertEquals("bhuvan96/Orbit", store.repoSlug())

        val secret = "github_pat_11ABCDEFGHIJ_secretToken9876"
        assertTrue(store.saveToken(secret))
        assertTrue(store.hasToken())
        assertEquals(secret, store.readToken())
        // Raw plaintext must never appear in SharedPreferences XML
        assertFalse(prefs.all.values.any { it.toString().contains(secret) })
        assertEquals("github_pat_••••9876", store.maskedTokenPreview())

        assertFalse(store.saveRepoSlug("bad slug"))
        assertTrue(store.saveRepoSlug("other/Orbit-Mirror"))
        assertEquals("other/Orbit-Mirror", store.repoSlug())

        store.recordCheckNow(123_456L)
        assertEquals(123_456L, store.lastCheckAtMs())
        store.dismissBannerForTag("v1.0.4-modernized")
        assertEquals("v1.0.4-modernized", store.dismissedBannerTag())

        store.clearToken()
        assertFalse(store.hasToken())
        assertNull(store.readToken())
        assertNull(store.maskedTokenPreview())
    }

    @Test
    fun backupRoundTripPreservesAutoCheckPrefAndNeverContainsToken() {
        val prefs = OrbitPrefs(autoCheckUpdatesEnabled = false)
        val encoded = OrbitBackupManager.encodeBackup(
            prefs = prefs,
            layout = OrbitLayout(),
            notes = emptyList(),
            includePrivateVault = true
        )
        assertFalse(encoded.contains("github_pat"))
        assertFalse(encoded.contains("orbit_updater_secure"))
        val decoded = OrbitBackupManager.decodeBackup(encoded)
        assertNotNull(decoded)
        assertFalse(decoded!!.prefs.autoCheckUpdatesEnabled)
    }
}
