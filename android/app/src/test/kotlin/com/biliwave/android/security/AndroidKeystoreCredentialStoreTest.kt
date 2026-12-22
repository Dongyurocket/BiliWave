package com.biliwave.android.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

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
}
