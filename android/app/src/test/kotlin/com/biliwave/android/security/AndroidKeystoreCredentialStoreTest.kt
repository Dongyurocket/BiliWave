package com.biliwave.android.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.ProviderException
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

    @Test
    fun selfHealsOemProviderExceptionAndCommitsReplaceBilibiliCredentialsAtomically() {
        val storage = InMemoryEncryptedStorage()
        val delegate = InMemoryAesGcmCipherBackend()
        var encryptCalls = 0
        var failSecondEncrypt = true
        var failNextDecryptWithProvider = true
        var resetCount = 0

        val oemFlakyCipher = object : CipherBackend {
            override fun encrypt(plaintext: ByteArray): ByteArray {
                encryptCalls++
                if (failSecondEncrypt && encryptCalls == 2) {
                    failSecondEncrypt = false
                    throw ProviderException("Simulated OEM AndroidKeyStore failure on bili_jct")
                }
                return delegate.encrypt(plaintext)
            }

            override fun decrypt(payload: ByteArray): ByteArray {
                if (failNextDecryptWithProvider) {
                    failNextDecryptWithProvider = false
                    throw ProviderException("Simulated OEM AndroidKeyStore decrypt failure")
                }
                return delegate.decrypt(payload)
            }

            override fun resetKey() {
                resetCount++
                delegate.resetKey()
            }
        }

        val store = AndroidKeystoreCredentialStore(storage = storage, cipher = oemFlakyCipher)
        storage.putString("legacy_stale_entry", "old-cipher")

        // BW-049: mid-batch ProviderException on bili_jct must reset key once, re-encrypt ALL 3
        // credentials, and commit atomically in ONE batch without wiping SESSDATA.
        store.replaceBilibiliCredentials(
            sessdata = "placeholder-sess-atomic",
            biliJct = "placeholder-jct-atomic",
            dedeUserId = "10086",
        )

        assertEquals(1, resetCount)
        assertEquals(1, storage.batchCommitCount)
        assertNull("Stale entries must be cleared during key-reset batch commit", storage.rawCiphertext("legacy_stale_entry"))
        assertNotNull(storage.rawCiphertext(CredentialStore.KEY_SESSDATA))
        assertNotNull(storage.rawCiphertext(CredentialStore.KEY_BILI_JCT))
        assertNotNull(storage.rawCiphertext(CredentialStore.KEY_DEDE_USER_ID))

        // First load hits OEM ProviderException -> self-heals by clearing unreadable storage & rotating key
        assertNull(store.load(CredentialStore.KEY_SESSDATA))
        assertEquals(2, resetCount)
        assertEquals(0, storage.keyCount())

        // Subsequent atomic replacement succeeds cleanly and decrypts all 3 fields
        store.replaceBilibiliCredentials(
            sessdata = "placeholder-sess-healed",
            biliJct = "placeholder-jct-healed",
            dedeUserId = "20001",
        )
        assertEquals(2, storage.batchCommitCount)
        assertEquals("placeholder-sess-healed", store.load(CredentialStore.KEY_SESSDATA))
        assertEquals("placeholder-jct-healed", store.load(CredentialStore.KEY_BILI_JCT))
        assertEquals("20001", store.load(CredentialStore.KEY_DEDE_USER_ID))
    }
}
