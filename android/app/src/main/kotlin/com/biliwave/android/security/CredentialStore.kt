package com.biliwave.android.security

/**
 * Platform-independent credential storage seam matching `biliwave-core::CredentialStore`.
 *
 * Keys follow domain field names (`SESSDATA`, `bili_jct`, `DedeUserID`).
 * Implementations MUST NOT log or expose raw secret values in `toString()`.
 */
interface CredentialStore {
    fun load(key: String): String?
    fun save(key: String, secret: String)
    fun delete(key: String)
    fun clearAll()

    companion object {
        const val KEY_SESSDATA = "SESSDATA"
        const val KEY_BILI_JCT = "bili_jct"
        const val KEY_DEDE_USER_ID = "DedeUserID"

        val BILIBILI_CREDENTIAL_KEYS = listOf(
            KEY_SESSDATA,
            KEY_BILI_JCT,
            KEY_DEDE_USER_ID,
        )
    }
}
