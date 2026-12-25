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

    /**
     * Atomically replaces all Bilibili session credentials (`LD-06(b)` / `BW-049`), explicitly
     * deleting `bili_jct` or `DedeUserID` when absent in the new login session so stale values
     * from a previous account can never leak across account switches.
     *
     * Platform-backed stores (such as [AndroidKeystoreCredentialStore]) override this method to
     * encrypt all fields under a single lock and commit in one atomic batch so mid-save key
     * recovery can never wipe a just-written `SESSDATA`.
     */
    fun replaceBilibiliCredentials(
        sessdata: String,
        biliJct: String,
        dedeUserId: String,
    ) {
        val cleanSess = sessdata.trim()
        if (cleanSess.isNotEmpty()) save(KEY_SESSDATA, cleanSess) else delete(KEY_SESSDATA)
        val cleanJct = biliJct.trim()
        if (cleanJct.isNotEmpty()) save(KEY_BILI_JCT, cleanJct) else delete(KEY_BILI_JCT)
        val cleanUid = dedeUserId.trim()
        if (cleanUid.isNotEmpty()) save(KEY_DEDE_USER_ID, cleanUid) else delete(KEY_DEDE_USER_ID)
    }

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
