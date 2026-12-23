package com.biliwave.android.security

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.KeyStoreException
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Seam for AES-GCM encryption so [AndroidKeystoreCredentialStore] is fully unit-testable on JVM.
 */
interface CipherBackend {
    fun encrypt(plaintext: ByteArray): ByteArray
    fun decrypt(payload: ByteArray): ByteArray

    /**
     * Deletes/rotates any corrupted or invalidated master key so subsequent saves succeed.
     */
    fun resetKey() {}
}

/**
 * Seam for persistent encoded ciphertext storage.
 */
interface EncryptedKeyValueStorage {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
    fun clear()
    fun keyCount(): Int
}

/**
 * Production AES-256-GCM cipher backed by AndroidKeyStore.
 * Payload wire format: `[1-byte ivLen][iv bytes][ciphertext + 16-byte GCM tag]`.
 */
class AndroidKeystoreCipherBackend(
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) : CipherBackend {

    override fun encrypt(plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)
        return packIvAndCiphertext(iv, ciphertext)
    }

    override fun decrypt(payload: ByteArray): ByteArray {
        val (iv, ciphertext) = unpackIvAndCiphertext(payload)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    override fun resetKey() {
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(keyAlias)) {
                keyStore.deleteEntry(keyAlias)
            }
        }
        generateKey()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing
        return generateKey()
    }

    private fun generateKey(): SecretKey {
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val DEFAULT_KEY_ALIAS = "biliwave_credentials_aes256_gcm_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128

        internal fun packIvAndCiphertext(iv: ByteArray, ciphertext: ByteArray): ByteArray {
            require(iv.isNotEmpty() && iv.size <= 32) { "Invalid IV length: ${iv.size}" }
            return ByteBuffer.allocate(1 + iv.size + ciphertext.size)
                .put(iv.size.toByte())
                .put(iv)
                .put(ciphertext)
                .array()
        }

        internal fun unpackIvAndCiphertext(payload: ByteArray): Pair<ByteArray, ByteArray> {
            require(payload.size > 17) { "Ciphertext payload too short" }
            val ivLen = payload[0].toInt() and 0xFF
            require(ivLen in 12..32 && payload.size > 1 + ivLen) { "Invalid IV length header" }
            val iv = payload.copyOfRange(1, 1 + ivLen)
            val ciphertext = payload.copyOfRange(1 + ivLen, payload.size)
            return iv to ciphertext
        }
    }
}

/**
 * Software AES-256-GCM cipher for JVM unit tests (never used for Android production storage).
 */
class InMemoryAesGcmCipherBackend(
    @Volatile private var key: SecretKey = generateEphemeralAesKey(),
    private val random: SecureRandom = SecureRandom(),
) : CipherBackend {

    override fun encrypt(plaintext: ByteArray): ByteArray {
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance(AndroidKeystoreCipherBackend.TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(AndroidKeystoreCipherBackend.GCM_TAG_BITS, iv))
        val ciphertext = cipher.doFinal(plaintext)
        return AndroidKeystoreCipherBackend.packIvAndCiphertext(iv, ciphertext)
    }

    override fun decrypt(payload: ByteArray): ByteArray {
        val (iv, ciphertext) = AndroidKeystoreCipherBackend.unpackIvAndCiphertext(payload)
        val cipher = Cipher.getInstance(AndroidKeystoreCipherBackend.TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(AndroidKeystoreCipherBackend.GCM_TAG_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    override fun resetKey() {
        key = generateEphemeralAesKey()
    }

    companion object {
        private fun generateEphemeralAesKey(): SecretKey {
            val gen = KeyGenerator.getInstance("AES")
            gen.init(256)
            return gen.generateKey()
        }
    }
}

@SuppressLint("ApplySharedPref")
class SharedPreferencesEncryptedStorage(
    private val prefs: SharedPreferences,
) : EncryptedKeyValueStorage {
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).commit()
    }
    override fun remove(key: String) {
        prefs.edit().remove(key).commit()
    }
    override fun clear() {
        prefs.edit().clear().commit()
    }
    override fun keyCount(): Int = prefs.all.size
}

class InMemoryEncryptedStorage : EncryptedKeyValueStorage {
    private val entries = LinkedHashMap<String, String>()
    override fun getString(key: String): String? = entries[key]
    override fun putString(key: String, value: String) {
        entries[key] = value
    }
    override fun remove(key: String) {
        entries.remove(key)
    }
    override fun clear() {
        entries.clear()
    }
    override fun keyCount(): Int = entries.size
    fun rawCiphertext(key: String): String? = entries[key]
}

/**
 * Android Keystore AES-256-GCM implementation of [CredentialStore] with automatic self-healing.
 *
 * Encrypts sensitive Bilibili credentials (`SESSDATA`, `bili_jct`, `DedeUserID`) before storing
 * them in private SharedPreferences. Guarantees zero plaintext storage, redacted `toString()`,
 * and automatic key regeneration + bad ciphertext purge when Keystore keys are invalidated
 * (e.g. after OS update or lockscreen/biometric reset).
 */
class AndroidKeystoreCredentialStore(
    private val storage: EncryptedKeyValueStorage,
    private val cipher: CipherBackend,
) : CredentialStore {

    private val lock = Any()

    override fun load(key: String): String? = synchronized(lock) {
        val cleanKey = validateKey(key)
        val encoded = storage.getString(cleanKey) ?: return null
        return try {
            val payload = Base64.getDecoder().decode(encoded)
            String(cipher.decrypt(payload), Charsets.UTF_8)
        } catch (err: Throwable) {
            if (isUnrecoverableKeyError(err)) {
                storage.clear()
                runCatching { cipher.resetKey() }
            } else {
                // Corrupted single ciphertext entry (bad base64, truncated IV, GCM tag mismatch)
                storage.remove(cleanKey)
            }
            null
        }
    }

    override fun save(key: String, secret: String) {
        synchronized(lock) {
            val cleanKey = validateKey(key)
            if (secret.isEmpty()) {
                storage.remove(cleanKey)
                return
            }
            val plaintext = secret.toByteArray(Charsets.UTF_8)
            val encrypted = try {
                cipher.encrypt(plaintext)
            } catch (err: Throwable) {
                if (!isKeystoreRecoverableOnSave(err)) throw err
                // Keystore key invalidated or corrupted: clear unreadable legacy entries, rebuild key, retry once.
                storage.clear()
                cipher.resetKey()
                cipher.encrypt(plaintext)
            }
            val encoded = Base64.getEncoder().encodeToString(encrypted)
            storage.putString(cleanKey, encoded)
        }
    }

    override fun delete(key: String) = synchronized(lock) {
        val cleanKey = validateKey(key)
        storage.remove(cleanKey)
    }

    override fun clearAll() = synchronized(lock) {
        storage.clear()
    }

    override fun toString(): String = "AndroidKeystoreCredentialStore(entries=${storage.keyCount()})"

    private fun validateKey(key: String): String {
        val trimmed = key.trim()
        require(trimmed.isNotEmpty()) { "Credential key must not be blank" }
        return trimmed
    }

    private fun isUnrecoverableKeyError(err: Throwable): Boolean {
        var cur: Throwable? = err
        while (cur != null) {
            if (cur is KeyPermanentlyInvalidatedException ||
                cur is UnrecoverableKeyException ||
                cur is InvalidKeyException ||
                cur is KeyStoreException
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    private fun isKeystoreRecoverableOnSave(err: Throwable): Boolean {
        var cur: Throwable? = err
        while (cur != null) {
            if (cur is GeneralSecurityException ||
                cur is KeyPermanentlyInvalidatedException ||
                cur is UnrecoverableKeyException ||
                cur is InvalidKeyException ||
                cur is KeyStoreException
            ) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    companion object {
        const val PREFS_NAME = "biliwave_secure_credentials"

        fun create(context: Context): AndroidKeystoreCredentialStore {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return AndroidKeystoreCredentialStore(
                storage = SharedPreferencesEncryptedStorage(prefs),
                cipher = AndroidKeystoreCipherBackend(),
            )
        }
    }
}
