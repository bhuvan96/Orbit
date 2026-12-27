package com.orbit.launcher

import com.orbit.launcher.core.AesGcmVaultFraming
import com.orbit.launcher.core.InMemoryVaultCipher
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitStorageBackend
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.QuickNote
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeOrbitStorageBackend(
    initial: Map<String, String> = emptyMap()
) : OrbitStorageBackend {
    val data = LinkedHashMap<String, String>(initial)
    override suspend fun readAll(): Map<String, String> = LinkedHashMap(data)
    override suspend fun write(entries: Map<String, String>) {
        data.putAll(entries)
    }
}

class VaultCryptoAndMigrationTest {

    @Test
    fun aesGcmFraming_roundTripsAndRejectsTamperingAndWrongKey() {
        val cipherA = InMemoryVaultCipher()
        val cipherB = InMemoryVaultCipher()

        val enc1 = cipherA.encrypt("Top secret gate code 1234")
        val enc2 = cipherA.encrypt("Top secret gate code 1234")

        assertTrue(enc1.startsWith(AesGcmVaultFraming.PREFIX))
        assertNotEquals("Each encryption must use a fresh random IV", enc1, enc2)
        assertEquals("Top secret gate code 1234", cipherA.decrypt(enc1))
        assertNull("Wrong key must fail authentication", cipherB.decrypt(enc1))

        val tampered = enc1.dropLast(2) + if (enc1.endsWith("AA")) "BB" else "AA"
        assertNull("Tampered ciphertext must fail GCM tag verification", cipherA.decrypt(tampered))
    }

    @Test
    fun orbitStore_migratesLegacyPlaintextPrivateNotesAndEncryptsNewOnes() = runBlocking {
        val json = Json { encodeDefaults = true }
        val legacyNotes = listOf(
            QuickNote(id = "pub1", text = "Buy milk", isTask = true, createdAtMs = 100L, isPrivate = false),
            QuickNote(id = "priv1", text = "Passport pin 9876", isTask = false, createdAtMs = 200L, isPrivate = true)
        )
        val backend = FakeOrbitStorageBackend(
            mapOf(OrbitStore.KEY_NOTES to json.encodeToString(legacyNotes))
        )
        val cipher = InMemoryVaultCipher()
        val store = OrbitStore(
            backend = backend,
            defaultLayoutProvider = { OrbitLayout() },
            vaultCipher = cipher
        )
        store.awaitLoaded()

        // Both notes are available in memory
        assertEquals(2, store.notes.value.size)
        assertTrue(store.notes.value.any { it.id == "pub1" && !it.isPrivate })
        assertTrue(store.notes.value.any { it.id == "priv1" && it.isPrivate && it.text == "Passport pin 9876" })

        // Legacy plaintext private note must have been wiped from KEY_NOTES and encrypted in KEY_PRIVATE_NOTES_ENC
        val persistedPublic = backend.data[OrbitStore.KEY_NOTES].orEmpty()
        val persistedEnc = backend.data[OrbitStore.KEY_PRIVATE_NOTES_ENC].orEmpty()
        assertFalse("KEY_NOTES must no longer contain private note text", persistedPublic.contains("Passport pin 9876"))
        assertTrue("KEY_NOTES must retain public note text", persistedPublic.contains("Buy milk"))
        assertTrue("KEY_PRIVATE_NOTES_ENC must use v1 AES-GCM framing", persistedEnc.startsWith(AesGcmVaultFraming.PREFIX))
        assertFalse("Ciphertext must not expose plaintext", persistedEnc.contains("Passport pin 9876"))

        // Reloading with the same cipher restores both notes intact
        val reloaded = OrbitStore(
            backend = backend,
            defaultLayoutProvider = { OrbitLayout() },
            vaultCipher = cipher
        )
        reloaded.awaitLoaded()
        assertEquals(2, reloaded.notes.value.size)
        assertEquals("Passport pin 9876", reloaded.notes.value.first { it.isPrivate }.text)
    }
}
