package com.biliwave.android.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.UnrecoverableKeyException

class AndroidKeystoreCredentialStoreTest {

    @Test
    fun encryptsRoundTripAndNeverStoresOrLogsPlaintext() {
        val storage = InMemoryEncryptedStorage()
        val store = AndroidKeystoreCredentialStore(
            storage = storage,
            cipher = InMemoryAesGcmCipherBackend(),
        )

        val secretPlaceholder = "placeholder-sessdata-value-12345"
        store.save(CredentialStore.KEY_SESSDATA, secretPlaceholder)

        val storedCiphertext = storage.rawCiphertext(CredentialStore.KEY_SESSDATA)
        assertNotNull(storedCiphertext)
        assertFalse("Ciphertext must not contain plaintext", storedCiphertext!!.contains(secretPlaceholder))

        assertEquals(secretPlaceholder, store.load(CredentialStore.KEY_SESSDATA))

        // Saving the same secret again must use a fresh random IV -> different ciphertext
        store.save(CredentialStore.KEY_SESSDATA, secretPlaceholder)
        val rotatedCiphertext = storage.rawCiphertext(CredentialStore.KEY_SESSDATA)
        assertNotEquals(storedCiphertext, rotatedCiphertext)
        assertEquals(secretPlaceholder, store.load(CredentialStore.KEY_SESSDATA))

        // toString must be redacted
        val debugStr = store.toString()
        assertFalse(debugStr.contains(secretPlaceholder))
        assertFalse(debugStr.contains(rotatedCiphertext!!))

        store.delete(CredentialStore.KEY_SESSDATA)
        assertNull(store.load(CredentialStore.KEY_SESSDATA))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBlankCredentialKeys() {
        val store = AndroidKeystoreCredentialStore(
            storage = InMemoryEncryptedStorage(),
            cipher = InMemoryAesGcmCipherBackend(),
        )
        store.save("   ", "placeholder-value")
    }

    @Test
    fun selfHealsCorruptedCiphertextOnLoad() {
        val storage = InMemoryEncryptedStorage()
        val cipher = InMemoryAesGcmCipherBackend()
        val store = AndroidKeystoreCredentialStore(storage = storage, cipher = cipher)

        storage.putString(CredentialStore.KEY_SESSDATA, "not-valid-base64-ciphertext!!!")
        assertNull(store.load(CredentialStore.KEY_SESSDATA))
        assertNull("Corrupted ciphertext entry must be purged", storage.rawCiphertext(CredentialStore.KEY_SESSDATA))

        // Saving new credential works cleanly afterwards
        store.save(CredentialStore.KEY_SESSDATA, "placeholder-recovered-cookie")
        assertEquals("placeholder-recovered-cookie", store.load(CredentialStore.KEY_SESSDATA))
    }

    @Test
    fun selfHealsKeystoreInvalidationOnLoadAndSave() {
        val storage = InMemoryEncryptedStorage()
        val delegate = InMemoryAesGcmCipherBackend()
        var failEncryptOnce = true
        var failDecryptOnce = true
        var resetCount = 0

        val flakyCipher = object : CipherBackend {
            override fun encrypt(plaintext: ByteArray): ByteArray {
                if (failEncryptOnce) {
                    failEncryptOnce = false
                    throw UnrecoverableKeyException("Simulated AndroidKeyStore invalidation on encrypt")
                }
                return delegate.encrypt(plaintext)
            }

            override fun decrypt(payload: ByteArray): ByteArray {
                if (failDecryptOnce) {
                    failDecryptOnce = false
                    throw UnrecoverableKeyException("Simulated AndroidKeyStore invalidation on decrypt")
                }
                return delegate.decrypt(payload)
            }

            override fun resetKey() {
                resetCount++
                delegate.resetKey()
            }
        }

        val store = AndroidKeystoreCredentialStore(storage = storage, cipher = flakyCipher)

        // 1. Save encounters UnrecoverableKeyException -> clears storage, resets key, retries once & succeeds
        storage.putString("stale_key", "old-ciphertext")
        store.save(CredentialStore.KEY_SESSDATA, "placeholder-fresh-sessdata")
        assertEquals(1, resetCount)
        assertNull("Stale entries must be cleared on key reset", storage.rawCiphertext("stale_key"))
        assertNotNull(storage.rawCiphertext(CredentialStore.KEY_SESSDATA))

        // 2. Load encounters UnrecoverableKeyException -> purges storage & resets key cleanly, returns null
        assertNull(store.load(CredentialStore.KEY_SESSDATA))
        assertEquals(2, resetCount)
        assertEquals(0, storage.keyCount())

        // 3. Subsequent save/load works normally with healed key
        store.save(CredentialStore.KEY_SESSDATA, "placeholder-after-heal")
        assertEquals("placeholder-after-heal", store.load(CredentialStore.KEY_SESSDATA))
        assertTrue(storage.keyCount() == 1)
    }
}
