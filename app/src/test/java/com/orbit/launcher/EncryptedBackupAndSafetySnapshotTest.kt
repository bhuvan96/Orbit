package com.orbit.launcher

import com.orbit.launcher.core.BackupCrypto
import com.orbit.launcher.core.LocalSafetyBackupStore
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.core.TextSnippet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EncryptedBackupAndSafetySnapshotTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun encryptedBackupRoundTripAndVaultInclusion() {
        val prefs = OrbitPrefs(
            gridColumns = 5,
            gridRows = 6,
            hiddenApps = setOf("com.secret.app/.Main@0")
        )
        val notes = listOf(
            QuickNote("pub1", "Public groceries", isTask = false, done = false, createdAtMs = 1L, isPrivate = false),
            QuickNote("priv1", "Private secret", isTask = false, done = false, createdAtMs = 2L, isPrivate = true)
        )
        val snippets = listOf(
            TextSnippet("s1", "addr", "Home", "123 Main St")
        )

        val passWithoutVault = "strong-pass-1".toCharArray()
        val envWithoutVault = OrbitBackupManager.encodeEncryptedBackup(
            prefs = prefs,
            layout = OrbitLayout(),
            notes = notes,
            snippets = snippets,
            passphrase = passWithoutVault,
            includePrivateVault = false,
            iterations = BackupCrypto.MIN_ITERATIONS
        )
        assertTrue(OrbitBackupManager.isEncryptedBackup(envWithoutVault))
        assertFalse(envWithoutVault.contains("Public groceries"))
        assertFalse(envWithoutVault.contains("Private secret"))

        val decodedWithoutVault = OrbitBackupManager.decodeEncryptedBackup(envWithoutVault, passWithoutVault)
        assertNotNull(decodedWithoutVault)
        assertEquals(5, decodedWithoutVault!!.prefs.gridColumns)
        assertEquals(1, decodedWithoutVault.notes.size)
        assertEquals("pub1", decodedWithoutVault.notes.first().id)
        assertTrue(decodedWithoutVault.prefs.hiddenApps.isEmpty())

        val passWithVault = "vault-pass-99".toCharArray()
        val envWithVault = OrbitBackupManager.encodeEncryptedBackup(
            prefs = prefs,
            layout = OrbitLayout(),
            notes = notes,
            snippets = snippets,
            passphrase = passWithVault,
            includePrivateVault = true,
            iterations = BackupCrypto.MIN_ITERATIONS
        )
        val decodedWithVault = OrbitBackupManager.decodeEncryptedBackup(envWithVault, passWithVault)
        assertNotNull(decodedWithVault)
        assertEquals(2, decodedWithVault!!.notes.size)
        assertTrue(decodedWithVault.notes.any { it.isPrivate && it.id == "priv1" })
        assertEquals(setOf("com.secret.app/.Main@0"), decodedWithVault.prefs.hiddenApps)
    }

    @Test
    fun wrongPassphraseAndTamperedCiphertextReturnNull() {
        val plain = OrbitBackupManager.encodeBackup(
            prefs = OrbitPrefs(gridColumns = 4, gridRows = 5),
            layout = OrbitLayout(),
            notes = emptyList()
        )
        assertFalse(OrbitBackupManager.isEncryptedBackup(plain))

        val envelope = BackupCrypto.encrypt(
            plaintext = plain,
            passphrase = "correct-horse".toCharArray(),
            iterations = BackupCrypto.MIN_ITERATIONS
        )
        assertNull(OrbitBackupManager.decodeEncryptedBackup(envelope, "wrong-horse".toCharArray()))

        // Tamper one base64 character inside ciphertextB64
        val key = "\"ciphertextB64\": \""
        val idx = envelope.indexOf(key)
        assertTrue(idx > 0)
        val pos = idx + key.length + 2
        val chars = envelope.toCharArray()
        chars[pos] = if (chars[pos] == 'A') 'B' else 'A'
        val tampered = String(chars)
        assertNull(OrbitBackupManager.decodeEncryptedBackup(tampered, "correct-horse".toCharArray()))
    }

    @Test
    fun localSafetyBackupStoreKeepsLatestThreeNewestFirstAndRejectsTraversal() {
        val store = LocalSafetyBackupStore(tempFolder.newFolder("safety_backups"))

        val m1 = store.capture("First", "{\"v\":1}", nowMs = 1_000L)
        val m2 = store.capture("Second", "{\"v\":2}", nowMs = 2_000L)
        val m3 = store.capture("Third", "{\"v\":3}", nowMs = 3_000L)
        val m4 = store.capture("Fourth", "{\"v\":4}", nowMs = 4_000L)
        assertNotNull(m1)
        assertNotNull(m2)
        assertNotNull(m3)
        assertNotNull(m4)

        val list = store.list()
        assertEquals(3, list.size)
        assertEquals(listOf("Fourth", "Third", "Second"), list.map { it.reason })
        assertNull(store.readJson(m1!!.id))
        assertEquals("{\"v\":4}", store.readJson(m4!!.id))
        assertNull(store.readJson("../meta"))
        assertNull(store.readJson("a/b"))
    }
}
