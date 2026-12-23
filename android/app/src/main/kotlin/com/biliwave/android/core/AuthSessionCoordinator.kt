package com.biliwave.android.core

import com.biliwave.android.playback.StreamHeaderRegistry
import com.biliwave.android.playback.StreamResolutionRegistry
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Owns Bilibili credential validity transitions (`L-05`).
 *
 * A cookie can expire server-side (`-101`) while the local Keystore copy still exists. The old
 * flow only wiped the UI snapshot (`hasCookie`) and left the credential on disk/Rust, so the next
 * `patchSettings` write resurrected a zombie "logged-in" state. This coordinator confirms
 * server-side expiry, then atomically calls `gateway.logout()` (Keystore + Rust creds) and clears
 * every stream header/resolution cache before the ViewModel reflects the signed-out state.
 */
class AuthSessionCoordinator(
    private val gateway: BiliWaveCoreGateway,
    private val clearCredentials: () -> Unit = {},
    private val clearStreamCaches: () -> Unit = {
        StreamHeaderRegistry.clear()
        StreamResolutionRegistry.clear()
    },
    private val authMutex: Mutex = Mutex(),
) {
    data class RefreshOutcome(
        val status: AuthStatusData,
        val expired: Boolean,
        val loggedOutSettings: SettingsViewData?,
    )

    /** Serialized server-side auth refresh (`/x/web-interface/nav`). Throws on network errors. */
    suspend fun refresh(refresh: Boolean = true): RefreshOutcome {
        val status = authMutex.withLock { gateway.refreshAuthStatus(refresh) }
        if (!isCredentialExpiry(status, refresh)) {
            return RefreshOutcome(status = status, expired = false, loggedOutSettings = null)
        }
        val settings = authMutex.withLock { gateway.logout() }
        clearStreamCaches()
        clearCredentials()
        return RefreshOutcome(status = status, expired = true, loggedOutSettings = settings)
    }

    /** User-initiated logout: clears credentials and caches under the same auth mutex. */
    suspend fun logout(): SettingsViewData {
        val settings = authMutex.withLock { gateway.logout() }
        clearStreamCaches()
        clearCredentials()
        return settings
    }

    companion object {
        /**
         * Only a successful authoritative refresh that still carries a cookie but reports
         * `loggedIn == false` counts as `-101` expiry. `hasCookie == false` means already
         * signed out (no zombie to clean), and network failures never reach this path because
         * they throw before a status is produced.
         */
        fun isCredentialExpiry(status: AuthStatusData, refresh: Boolean): Boolean =
            refresh && status.hasCookie && !status.loggedIn
    }
}
