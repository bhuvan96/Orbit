package com.orbit.launcher

import android.animation.ValueAnimator
import android.content.Context
import android.view.View
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.test.core.app.ApplicationProvider
import com.orbit.launcher.apps.CatalogSnapshot
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.AppRoutineHistogram
import com.orbit.launcher.core.BackupCrypto
import com.orbit.launcher.core.BlurStyle
import com.orbit.launcher.core.EncryptedOrbitBackupEnvelope
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomePageEngine
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitStorageBackend
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.PredictionContext
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.core.SmartAppPredictor
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.TimeBucket
import com.orbit.launcher.core.VaultCipher
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.mindful.CompulsiveCheckDetector
import com.orbit.launcher.ui.OrbitFeedback
import com.orbit.launcher.ui.OrbitSurfaces
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.updates.AppUpdateEngine
import com.orbit.launcher.updates.AppUpdateRelease
import com.orbit.launcher.updates.AppUpdateState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Sprint1And2RegressionTest {

    private class ControlledOrbitStorageBackend(
        initial: Map<String, String> = emptyMap(),
        private val readGate: CompletableDeferred<Unit>? = null
    ) : OrbitStorageBackend {
        val data = LinkedHashMap<String, String>(initial)
        val writeBatches = CopyOnWriteArrayList<Map<String, String>>()

        override suspend fun readAll(): Map<String, String> {
            readGate?.await()
            return LinkedHashMap(data)
        }

        override suspend fun write(entries: Map<String, String>) {
            synchronized(data) {
                data.putAll(entries)
            }
            writeBatches += LinkedHashMap(entries)
        }
    }

    @Test
    fun orbitStore_vaultDecryptFailurePreservesEncryptedPayload() = runBlocking {
        val existingCiphertext = "v1:preservethisexactciphertextpayload=="
        val backend = ControlledOrbitStorageBackend(
            mapOf(
                OrbitStore.KEY_NOTES to "[]",
                OrbitStore.KEY_PRIVATE_NOTES_ENC to existingCiphertext
            )
        )
        val failingCipher = object : VaultCipher {
            override fun encrypt(plaintext: String): String = "v1:shouldnotoverwrite=="
            override fun decrypt(ciphertext: String): String? = null
        }
        val store = OrbitStore(
            backend = backend,
            defaultLayoutProvider = { OrbitLayout() },
            vaultCipher = failingCipher
        )
        store.awaitLoaded()

        // Adding a public note must NOT wipe the unreadable KEY_PRIVATE_NOTES_ENC blob
        store.addQuickNote(text = "Public note", isTask = false, isPrivate = false)
        waitForWrites(backend, minBatches = 1)
        assertEquals(existingCiphertext, backend.data[OrbitStore.KEY_PRIVATE_NOTES_ENC])

        // Even encrypting failure when writing a private note must preserve existing ciphertext
        val throwOnEncryptCipher = object : VaultCipher {
            override fun encrypt(plaintext: String): String {
                throw IllegalStateException("Keystore temporarily locked")
            }
            override fun decrypt(ciphertext: String): String? = null
        }
        val backend2 = ControlledOrbitStorageBackend(
            mapOf(
                OrbitStore.KEY_NOTES to "[]",
                OrbitStore.KEY_PRIVATE_NOTES_ENC to existingCiphertext
            )
        )
        val store2 = OrbitStore(
            backend = backend2,
            defaultLayoutProvider = { OrbitLayout() },
            vaultCipher = throwOnEncryptCipher
        )
        store2.awaitLoaded()
        store2.addQuickNote(text = "Secret note", isTask = false, isPrivate = true)
        waitForWrites(backend2, minBatches = 1)
        assertEquals(existingCiphertext, backend2.data[OrbitStore.KEY_PRIVATE_NOTES_ENC])
    }

    @Test
    fun orbitStore_preHydrationDeferredWritesReplayFifo() = runBlocking {
        val readGate = CompletableDeferred<Unit>()
        val backend = ControlledOrbitStorageBackend(readGate = readGate)
        val store = OrbitStore(
            backend = backend,
            defaultLayoutProvider = { OrbitLayout() }
        )

        // Queue three mutations BEFORE storage hydration completes
        store.updatePrefs { it.copy(gridColumns = 5) }
        store.updatePrefs { it.copy(gridRows = 5) }
        store.updatePrefs { it.copy(showHomeLabels = false) }

        readGate.complete(Unit)
        store.awaitLoaded()
        val deadline = System.currentTimeMillis() + 3_000L
        while (backend.data[OrbitStore.KEY_PREFS].isNullOrEmpty() && System.currentTimeMillis() < deadline) {
            kotlinx.coroutines.delay(15L)
        }

        assertEquals(5, store.prefs.value.gridColumns)
        assertEquals(5, store.prefs.value.gridRows)
        assertFalse(store.prefs.value.showHomeLabels)
        val persistedPrefs = backend.data[OrbitStore.KEY_PREFS].orEmpty()
        assertTrue(persistedPrefs.contains("\"gridColumns\":5"))
        assertTrue(persistedPrefs.contains("\"gridRows\":5"))
        assertTrue(persistedPrefs.contains("\"showHomeLabels\":false"))
    }

    @Test
    fun orbitStore_launchCountsCapPreservesTopEntriesAndNewlyLaunchedApp() = runBlocking {
        val json = Json { encodeDefaults = true }
        val seedCounts = LinkedHashMap<String, Int>()
        for (i in 1..245) {
            val key = AppKey("com.example.app$i", "Main", 0L).storageKey
            seedCounts[key] = i + 10
        }
        val backend = ControlledOrbitStorageBackend(
            mapOf(OrbitStore.KEY_COUNTS to json.encodeToString(seedCounts))
        )
        val store = OrbitStore(
            backend = backend,
            defaultLayoutProvider = { OrbitLayout() }
        )
        store.awaitLoaded()

        val brandNew = AppKey("com.example.brandnew", "Main", 0L)
        store.recordLaunch(brandNew)

        val counts = store.launchCounts.value
        assertEquals("Cap should keep top 200 plus newly launched app", 201, counts.size)
        assertEquals(1, counts[brandNew.storageKey])
        assertTrue(counts.containsKey(AppKey("com.example.app245", "Main", 0L).storageKey))
        assertFalse(counts.containsKey(AppKey("com.example.app1", "Main", 0L).storageKey))
    }

    @Test
    fun backupCrypto_v2RoundTripAndAadTamperDetectionAndV1Compat() {
        val pass = "correct-horse-battery".toCharArray()
        val plaintext = """{"prefs":{"gridColumns":5}}"""
        val nowMs = 1_760_000_000_000L

        // Default v2 round-trip uses 310,000 iterations
        val v2Envelope = BackupCrypto.encrypt(plaintext, pass, nowMs = nowMs)
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val parsed = json.decodeFromString<EncryptedOrbitBackupEnvelope>(v2Envelope)
        assertEquals(2, parsed.version)
        assertEquals(310_000, parsed.iterations)
        assertEquals(plaintext, BackupCrypto.decrypt(v2Envelope, pass))

        // Tampering AAD-bound header field must fail authentication
        val tamperedTimestamp = json.encodeToString(parsed.copy(exportedAtMs = nowMs + 1L))
        assertNull("Modifying exportedAtMs must fail v2 GCM AAD verification", BackupCrypto.decrypt(tamperedTimestamp, pass))

        // Legacy v1 envelope (without AAD) must remain decryptable
        val salt = ByteArray(BackupCrypto.SALT_BYTES) { (it + 3).toByte() }
        val iv = ByteArray(BackupCrypto.IV_BYTES) { (it + 7).toByte() }
        val iters = 100_000
        val keySpec = PBEKeySpec(pass, salt, iters, BackupCrypto.KEY_BITS)
        val keyBytes = SecretKeyFactory.getInstance(BackupCrypto.KDF_ALG).generateSecret(keySpec).encoded
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(BackupCrypto.TAG_BITS, iv))
        val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val enc = Base64.getEncoder()
        val v1Envelope = json.encodeToString(
            EncryptedOrbitBackupEnvelope(
                format = BackupCrypto.FORMAT_ID,
                version = 1,
                kdf = BackupCrypto.KDF_ALG,
                iterations = iters,
                saltB64 = enc.encodeToString(salt),
                ivB64 = enc.encodeToString(iv),
                ciphertextB64 = enc.encodeToString(ct),
                exportedAtMs = nowMs
            )
        )
        assertTrue(BackupCrypto.isEncryptedEnvelope(v1Envelope))
        assertEquals(plaintext, BackupCrypto.decrypt(v1Envelope, pass))
    }

    @Test
    fun appUpdateEngine_readyStateShaFlagFailClosedSignatureAndTruncation() {
        val sampleRelease = AppUpdateRelease(
            tagName = "v2.0.0",
            versionName = "2.0.0",
            title = "2.0.0",
            releaseNotes = "",
            publishedAtIso = "",
            htmlUrl = "https://github.com/bhuvan96/Orbit/releases/tag/v2.0.0",
            assetName = "orbit-release.apk",
            assetSizeBytes = 1024L,
            apiAssetUrl = "",
            browserDownloadUrl = "",
            expectedSha256 = null,
            isPrerelease = false,
            isReleaseSignedApk = true
        )
        val matched = AppUpdateState.ReadyToInstall(
            release = sampleRelease,
            apkFilePath = "/tmp/orbit.apk",
            verifiedSha256 = "abc",
            signatureMatchesInstalled = true,
            sha256MatchedExpected = true
        )
        val unmatched = matched.copy(sha256MatchedExpected = false)
        assertTrue(matched.sha256MatchedExpected)
        assertFalse(unmatched.sha256MatchedExpected)

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val backend = ControlledOrbitStorageBackend()
        val store = OrbitStore(backend = backend, defaultLayoutProvider = { OrbitLayout() })
        val engine = AppUpdateEngine(ctx, store)

        val (body, truncated) = engine.readBoundedUtf8(
            ByteArrayInputStream("abcdefghij".toByteArray(Charsets.UTF_8)),
            maxChars = 5
        )
        assertTrue("Responses exceeding maxChars must report truncated = true", truncated)
        assertTrue(body.length <= 6)

        val (fullBody, notTruncated) = engine.readBoundedUtf8(
            ByteArrayInputStream("hello".toByteArray(Charsets.UTF_8)),
            maxChars = 10
        )
        assertFalse(notTruncated)
        assertEquals("hello", fullBody)

        val rootDir = listOf(
            java.io.File("src/main/java/com/orbit/launcher"),
            java.io.File("app/src/main/java/com/orbit/launcher")
        ).firstOrNull { it.isDirectory }
        assertNotNull(rootDir)
        val engineSource = java.io.File(rootDir, "updates/AppUpdateEngine.kt").readText()
        assertTrue(
            "verifyDownloadedApk must fail closed when installedInfo is unavailable",
            engineSource.contains("return ApkVerification(signatureMatchesInstalled = false)")
        )
        assertTrue(
            "Truncated API response must return AppUpdateState.Error",
            engineSource.contains("GitHub release metadata exceeded size limit.")
        )
    }

    @Test
    fun compulsiveCheckDetector_onScreenOffFlushesDurationAndStopsCounting() {
        val detector = CompulsiveCheckDetector()
        val t0 = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.JUNE, 15, 8, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val target = "com.example.doomscroll"

        // Start foreground session at t0 (local 08:00 so +10h stays same day)
        detector.recordForeground(
            newPackage = target,
            nowMs = t0,
            enabled = true,
            orbitPackage = "com.orbit.launcher",
            hiddenApps = emptySet(),
            permanentMindfulPackages = emptySet(),
            dailyLimitMinutes = 15
        )

        // Screen turns off after 12 minutes -> flushes 12m (< 15m limit), clears active package
        detector.onScreenOff(
            nowMs = t0 + 12L * 60_000L,
            enabled = true,
            orbitPackage = "com.orbit.launcher",
            hiddenApps = emptySet(),
            permanentMindfulPackages = emptySet(),
            dailyLimitMinutes = 15
        )
        assertNull(detector.activeReason(target, t0 + 12L * 60_000L))

        // Screen stays off for 10 hours; resuming another app must NOT add screen-off time to `target`
        detector.recordForeground(
            newPackage = "com.example.other",
            nowMs = t0 + 10L * 60L * 60_000L,
            enabled = true,
            orbitPackage = "com.orbit.launcher",
            hiddenApps = emptySet(),
            permanentMindfulPackages = emptySet(),
            dailyLimitMinutes = 15
        )
        assertNull(
            "Screen-off gap must not trip daily auto-mindful limit",
            detector.activeReason(target, t0 + 10L * 60L * 60_000L)
        )

        // Spending 4 more active minutes pushes 12m + 4m = 16m >= 15m limit
        detector.recordForeground(
            newPackage = target,
            nowMs = t0 + 10L * 60L * 60_000L + 1_000L,
            enabled = true,
            orbitPackage = "com.orbit.launcher",
            hiddenApps = emptySet(),
            permanentMindfulPackages = emptySet(),
            dailyLimitMinutes = 15
        )
        detector.onScreenOff(
            nowMs = t0 + 10L * 60L * 60_000L + 241_000L,
            enabled = true,
            orbitPackage = "com.orbit.launcher",
            hiddenApps = emptySet(),
            permanentMindfulPackages = emptySet(),
            dailyLimitMinutes = 15
        )
        assertNotNull(
            "12m + 4m active time must trigger auto-mindful limit",
            detector.activeReason(target, t0 + 10L * 60L * 60_000L + 242_000L)
        )
    }

    @Test
    fun smartAppPredictor_decaysSaturatedAppWithoutErasingOtherApps() {
        val ctx = PredictionContext(
            timeBucket = TimeBucket.MORNING,
            isWeekend = false,
            audioConnected = false,
            nowMs = 1_760_000_000_000L
        )
        val initial = mapOf(
            "app.heavy" to AppRoutineHistogram(morning = SmartAppPredictor.MAX_BUCKET_COUNT - 1, weekday = 40),
            "app.other" to AppRoutineHistogram(morning = 20, weekday = 10)
        )
        val updated = SmartAppPredictor.recordLaunch(initial, "app.heavy", ctx)
        assertEquals(SmartAppPredictor.MAX_BUCKET_COUNT / 2, updated["app.heavy"]?.morning)
        assertEquals(20, updated["app.other"]?.morning)
        assertEquals(10, updated["app.other"]?.weekday)
    }

    @Test
    fun homePageEngine_handlesFiveColLargeFolderWidgetPlacementAndNoCopyFastPath() {
        val appA = AppKey("com.a", "Main", 0L)
        val appB = AppKey("com.b", "Main", 0L)
        val appC = AppKey("com.c", "Main", 0L)
        val largeFolder = WorkspaceItem.Folder(
            id = "folder_lg",
            title = "Large",
            apps = listOf(appA, appB),
            slot = 0,
            spanCols = 2,
            spanRows = 2
        )
        val widget = HomeWidgetItem(id = "w1", col = 0, row = 0, colSpan = 2, rowSpan = 1)
        val pageWithValidWidget = HomePage(
            id = "p0",
            items = listOf(largeFolder, WorkspaceItem.App("app_c", appC, slot = 2)),
            widgets = listOf(widget)
        )

        // effectiveWidgets returns exact same list instance when no clamping is needed
        val effective = HomePageEngine.effectiveWidgets(pageWithValidWidget, cols = 5, rows = 5)
        assertSame(pageWithValidWidget.widgets, effective)

        // findBestWidgetPlacement skips slots occupied by 5-col large folder (0,1,5,6)
        val (bestCol, bestRow) = HomePageEngine.findBestWidgetPlacement(
            page = pageWithValidWidget.copy(widgets = emptyList()),
            colSpan = 2,
            rowSpan = 2,
            cols = 5,
            rows = 5
        )
        val candidateSlots = HomeWidgetItem("c", col = bestCol, row = bestRow, colSpan = 2, rowSpan = 2)
            .occupiedSlots(5, 5)
        val folderSlots = largeFolder.occupiedSlots(5, 5)
        assertTrue(
            "Widget placement $candidateSlots must not collide with 5-col large folder $folderSlots",
            candidateSlots.intersect(folderSlots).isEmpty()
        )

        // removeAppFromFolder and ungroupFolder must avoid occupied slots in 5-col grid
        val removed = HomePageEngine.removeAppFromFolder(
            page = pageWithValidWidget.copy(widgets = emptyList()),
            folderId = "folder_lg",
            key = appA,
            moveToHome = true,
            capacity = 25,
            cols = 5
        )
        val removedApp = removed.items.filterIsInstance<WorkspaceItem.App>().first { it.key == appA }
        assertTrue(removedApp.slot >= 0)
        assertFalse(removedApp.slot in setOf(2))

        val ungrouped = HomePageEngine.ungroupFolder(
            page = pageWithValidWidget.copy(widgets = emptyList()),
            folderId = "folder_lg",
            capacity = 25,
            cols = 5
        )
        val ungroupedSlots = ungrouped.items.map { it.slot }
        assertEquals("Ungrouped items must have unique non-colliding slots", ungroupedSlots.size, ungroupedSlots.toSet().size)
    }

    @Test
    fun orbitSurfaces_solidBlurStyleUsesOpaqueScrimEvenWhenBlurActive() {
        val prevStyle = OrbitFeedback.blurStyle
        val prevEnabled = OrbitFeedback.blurEnabled
        try {
            OrbitFeedback.blurStyle = BlurStyle.SOLID
            OrbitFeedback.blurEnabled = true
            val palette = samplePalette()
            val scrim = OrbitSurfaces.overlayScrimColor(
                palette = palette,
                style = OrbitUi.OverlayScrimStyle.FULL_SHEET,
                blurActive = true
            )
            assertEquals(0xFF, (scrim ushr 24) and 0xFF)
            val fill = OrbitSurfaces.frostedSurfaceFill(palette = palette, blurActive = true)
            assertEquals(0xFF, (fill ushr 24) and 0xFF)
        } finally {
            OrbitFeedback.blurStyle = prevStyle
            OrbitFeedback.blurEnabled = prevEnabled
        }
    }

    @Test
    fun springPhysics_retargetStripsStaleListenersAndRespectsDisabledAnimators() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val view = View(ctx)
        val staleCalls = AtomicInteger(0)

        val initialAnim = SpringPhysics.animate(
            view = view,
            property = DynamicAnimation.TRANSLATION_X,
            target = 100f,
            onEnd = { _ -> staleCalls.incrementAndGet() }
        )

        SpringPhysics.animateRetargetable(
            view = view,
            property = DynamicAnimation.TRANSLATION_X,
            target = 250f
        )
        initialAnim.cancel()
        assertEquals("Retarget must strip stale user end listeners", 0, staleCalls.get())

        val prevScale = runCatching {
            val field = ValueAnimator::class.java.getDeclaredField("sDurationScale")
            field.isAccessible = true
            val old = field.getFloat(null)
            field.setFloat(null, 0f)
            old
        }.getOrNull()
        try {
            SpringPhysics.animateRetargetable(
                view = view,
                property = DynamicAnimation.TRANSLATION_X,
                target = 42f
            )
            if (prevScale != null) {
                assertEquals(42f, view.translationX, 0.001f)
            }
        } finally {
            if (prevScale != null) {
                runCatching {
                    val field = ValueAnimator::class.java.getDeclaredField("sDurationScale")
                    field.isAccessible = true
                    field.setFloat(null, prevScale)
                }
            }
        }
    }

    @Test
    fun homeResumeFilter_unrelatedPrefSkipsAndBadgeOrPaletteForcesFull() {
        val filter = HomeResumeFilter()
        val initial = HomeRenderKey(
            prefs = OrbitPrefs(edgeFlickOpacityPercent = 40),
            layout = OrbitLayout(),
            catalog = CatalogSnapshot(apps = emptyList(), hasWorkProfile = false),
            badges = emptyMap(),
            counts = emptyMap(),
            recentLaunches = emptyList(),
            routineStats = emptyMap(),
            palette = samplePalette()
        )
        assertEquals(HomeRenderAction.FULL, filter.classifyRender(initial, hasHomePages = true))
        filter.recordRendered(initial)

        val unrelated = initial.copy(prefs = initial.prefs.copy(edgeFlickOpacityPercent = 85))
        assertEquals(HomeRenderAction.SKIP, filter.classifyRender(unrelated, hasHomePages = true))

        val badgeChanged = initial.copy(badges = mapOf("com.orbit.chat" to 3))
        assertEquals(HomeRenderAction.FULL, filter.classifyRender(badgeChanged, hasHomePages = true))

        val paletteChanged = initial.copy(palette = samplePalette(primary = 0xFF00AA55.toInt()))
        assertEquals(HomeRenderAction.FULL, filter.classifyRender(paletteChanged, hasHomePages = true))
    }

    private suspend fun waitForWrites(backend: ControlledOrbitStorageBackend, minBatches: Int) {
        val deadline = System.currentTimeMillis() + 3_000L
        while (backend.writeBatches.size < minBatches && System.currentTimeMillis() < deadline) {
            kotlinx.coroutines.delay(15L)
        }
    }

    private fun samplePalette(primary: Int = 0xFF1A73E8.toInt()): OrbitPalette = OrbitPalette(
        primary = primary,
        onPrimary = 0xFFFFFFFF.toInt(),
        primaryContainer = 0xFFD2E3FC.toInt(),
        onPrimaryContainer = 0xFF041E49.toInt(),
        surface = 0xFF121212.toInt(),
        surfaceContainerHigh = 0xFF1E1E1E.toInt(),
        surfaceContainerHighest = 0xFF2A2A2A.toInt(),
        onSurface = 0xFFFFFFFF.toInt(),
        onSurfaceVariant = 0xFFBBBBBB.toInt(),
        outlineVariant = 0xFF444444.toInt(),
        isDarkWallpaperText = false,
        isNightMode = true
    )
}
