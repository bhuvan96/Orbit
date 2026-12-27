package com.orbit.launcher

import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitStorageBackend
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.appearanceView
import com.orbit.launcher.core.edgeView
import com.orbit.launcher.core.focusView
import com.orbit.launcher.core.gestureView
import com.orbit.launcher.core.layoutView
import com.orbit.launcher.core.searchView
import com.orbit.launcher.core.smartspaceView
import com.orbit.launcher.core.InMemoryVaultCipher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class MapStorageBackend(
    initial: Map<String, String> = emptyMap()
) : OrbitStorageBackend {
    val data = LinkedHashMap<String, String>(initial)
    override suspend fun readAll(): Map<String, String> = LinkedHashMap(data)
    override suspend fun write(entries: Map<String, String>) {
        data.putAll(entries)
    }
}

class SmartStackStoreMigrationTest {

    @Test
    fun migratesLegacySharedPrefsOverridesOnceAndPersistsUpdates() = runBlocking {
        var migrationCalls = 0
        val backend = MapStorageBackend()
        val store = OrbitStore(
            backend = backend,
            defaultLayoutProvider = { OrbitLayout() },
            vaultCipher = InMemoryVaultCipher(),
            legacySmartStackOverridesMigration = {
                migrationCalls += 1
                """{"stack_1":{"manualIndex":2,"expiresAtMs":9999999999}}"""
            }
        )
        store.awaitLoaded()

        assertEquals(1, migrationCalls)
        assertTrue(store.smartStackOverridesRaw.value.contains("stack_1"))
        assertEquals(
            store.smartStackOverridesRaw.value,
            backend.data[OrbitStore.KEY_SMART_STACK_OVERRIDES]
        )

        // Updating overrides persists into OrbitStore backend
        val updated = """{"stack_1":{"manualIndex":0,"expiresAtMs":1234567890}}"""
        store.setSmartStackOverridesRaw(updated)
        delay(50L)
        assertEquals(updated, store.smartStackOverridesRaw.value)
        assertEquals(updated, backend.data[OrbitStore.KEY_SMART_STACK_OVERRIDES])

        // Second cold load reads from store directly without calling legacy migration
        val store2 = OrbitStore(
            backend = backend,
            defaultLayoutProvider = { OrbitLayout() },
            vaultCipher = InMemoryVaultCipher(),
            legacySmartStackOverridesMigration = {
                migrationCalls += 1
                """{"stale":true}"""
            }
        )
        store2.awaitLoaded()
        assertEquals(1, migrationCalls)
        assertEquals(updated, store2.smartStackOverridesRaw.value)
    }

    @Test
    fun orbitPrefsViewSlicesReflectUnderlyingFlatPrefs() {
        val prefs = OrbitPrefs(gridColumns = 5, edgeFlickEnabled = true, onlineFeaturesEnabled = true)
        assertEquals(5, prefs.layoutView.gridColumns)
        assertTrue(prefs.edgeView.enabled)
        assertTrue(prefs.searchView.onlineFeaturesEnabled)
        assertEquals(prefs.blurEnabled, prefs.appearanceView.blurEnabled)
        assertEquals(prefs.smartspacePosition, prefs.smartspaceView.position)
        assertEquals(prefs.focusMode, prefs.focusView.focusMode)
        assertEquals(prefs.doubleTapLock, prefs.gestureView.doubleTapLock)
    }
}
