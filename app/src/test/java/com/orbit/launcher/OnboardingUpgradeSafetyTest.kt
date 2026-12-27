package com.orbit.launcher

import com.orbit.launcher.core.InMemoryVaultCipher
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitStorageBackend
import com.orbit.launcher.core.OrbitStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class OnboardingMapBackend(
    initial: Map<String, String> = emptyMap()
) : OrbitStorageBackend {
    val data = LinkedHashMap<String, String>(initial)
    override suspend fun readAll(): Map<String, String> = LinkedHashMap(data)
    override suspend fun write(entries: Map<String, String>) {
        data.putAll(entries)
    }
}

class OnboardingUpgradeSafetyTest {

    @Test
    fun legacyPrefsWithoutOnboardingCompletedAutoMigratesToTrueAndPersists() = runBlocking {
        val backend = OnboardingMapBackend(
            mapOf(OrbitStore.KEY_PREFS to """{"gridColumns":5,"gridRows":4}""")
        )
        val store = OrbitStore(
            backend = backend,
            defaultLayoutProvider = { OrbitLayout() },
            vaultCipher = InMemoryVaultCipher()
        )
        store.awaitLoaded()
        delay(50L)

        assertTrue(store.prefs.value.onboardingCompleted)
        assertEquals(5, store.prefs.value.gridColumns)
        assertTrue(
            backend.data[OrbitStore.KEY_PREFS].orEmpty().contains("\"onboardingCompleted\":true") ||
                backend.data[OrbitStore.KEY_PREFS].orEmpty().contains("\"onboardingCompleted\": true")
        )
    }

    @Test
    fun legacyLayoutOnlyInstallAutoMigratesOnboardingCompletedToTrue() = runBlocking {
        val backend = OnboardingMapBackend(
            mapOf(OrbitStore.KEY_LAYOUT to """{"dock":[],"homeItems":[]}""")
        )
        val store = OrbitStore(
            backend = backend,
            defaultLayoutProvider = { OrbitLayout() },
            vaultCipher = InMemoryVaultCipher()
        )
        store.awaitLoaded()
        delay(50L)

        assertTrue(store.prefs.value.onboardingCompleted)
    }

    @Test
    fun freshEmptyStorageDefaultsOnboardingCompletedToFalse() = runBlocking {
        val backend = OnboardingMapBackend()
        val store = OrbitStore(
            backend = backend,
            defaultLayoutProvider = { OrbitLayout() },
            vaultCipher = InMemoryVaultCipher()
        )
        store.awaitLoaded()

        assertFalse(store.prefs.value.onboardingCompleted)
    }

    @Test
    fun restoringLegacyBackupPreservesOnboardingCompletedTrue() = runBlocking {
        val backend = OnboardingMapBackend(
            mapOf(OrbitStore.KEY_PREFS to """{"gridColumns":4,"onboardingCompleted":true}""")
        )
        val store = OrbitStore(
            backend = backend,
            defaultLayoutProvider = { OrbitLayout() },
            vaultCipher = InMemoryVaultCipher()
        )
        store.awaitLoaded()
        assertTrue(store.prefs.value.onboardingCompleted)

        val legacyBackupJson = """
            {
              "version": 1,
              "exportedAtMs": 1730000000000,
              "prefs": { "gridColumns": 5, "gridRows": 5 },
              "layout": { "dock": [], "homeItems": [] },
              "notes": []
            }
        """.trimIndent()
        val parsed = OrbitBackupManager.decodeBackup(legacyBackupJson)
        assertNotNull(parsed)
        assertFalse(parsed!!.prefs.onboardingCompleted)

        store.restoreFromBackup(parsed)
        delay(50L)
        assertTrue(store.prefs.value.onboardingCompleted)
        assertEquals(5, store.prefs.value.gridColumns)
    }
}
