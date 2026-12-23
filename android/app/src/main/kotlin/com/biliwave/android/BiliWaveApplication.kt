package com.biliwave.android

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.biliwave.android.core.BiliWaveCoreGateway
import com.biliwave.android.core.LibrarySnapshot
import com.biliwave.android.core.LocalDemoCoreGateway
import com.biliwave.android.core.PlayMode
import com.biliwave.android.core.UniffiCoreGateway
import com.biliwave.android.playback.BiliImageHeaders
import com.biliwave.android.playback.CollectionProgressStore
import com.biliwave.android.playback.SharedPreferencesProgressBackend
import com.biliwave.android.playback.MediaCacheManager
import com.biliwave.android.playback.PlaybackController
import com.biliwave.android.security.AndroidKeystoreCredentialStore
import com.biliwave.android.security.CredentialStore
import com.biliwave.android.ui.theme.ThemePreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Cold-start initialization state of the process-scoped Rust/UniFFI core.
 */
sealed interface CoreInitState {
    data object Loading : CoreInitState
    /**
     * [initialSnapshot] is the single cold-start `library.json` load (`F-03`): the ViewModel
     * consumes it directly instead of issuing a second `loadLibrary()`.
     */
    data class Ready(
        val backendName: String,
        val initialSnapshot: LibrarySnapshot? = null,
    ) : CoreInitState
    data class Error(val message: String) : CoreInitState
}

/**
 * Process-level Application container (A-02).
 *
 * Holds exactly ONE [CredentialStore], ONE [BiliWaveCoreGateway] (`BiliWaveFfiCore` + Tokio Runtime),
 * ONE [MediaCacheManager] (`SimpleCache`), and ONE [PlaybackController] per Android process,
 * preventing Activity recreation from leaking Tokio runtimes or racing on `library.json`.
 *
 * All native `.so` loading, `initPaths`, `library.json` reads, and Keystore reads are executed
 * asynchronously on [Dispatchers.IO] to avoid main-thread cold-start blocking / ANR.
 */
class BiliWaveApplication : Application(), ImageLoaderFactory {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val initMutex = Mutex()

    val themePreferences: ThemePreferencesStore by lazy {
        ThemePreferencesStore(this)
    }

    val credentialStore: CredentialStore by lazy {
        AndroidKeystoreCredentialStore.create(this)
    }

    val mediaCacheManager: MediaCacheManager by lazy {
        MediaCacheManager(this)
    }

    /** Process-scoped collection resume progress shared by the ViewModel and cold-wake service. */
    val collectionProgressStore: CollectionProgressStore by lazy {
        CollectionProgressStore(
            backend = SharedPreferencesProgressBackend(this),
            deferInitialLoad = true,
        )
    }

    private val localFallbackGateway by lazy {
        LocalDemoCoreGateway(credentialStore = credentialStore)
    }

    val gateway: BiliWaveCoreGateway by lazy {
        UniffiCoreGateway(
            credentialStore = credentialStore,
            fallback = localFallbackGateway,
        )
    }

    val playbackController: PlaybackController by lazy {
        PlaybackController(
            context = this,
            gateway = gateway,
            mediaCacheManager = mediaCacheManager,
        )
    }

    private val _initState = MutableStateFlow<CoreInitState>(CoreInitState.Loading)
    val initState: StateFlow<CoreInitState> = _initState.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        startInitializationAsync()
    }

    /**
     * Global Coil [ImageLoader] with Bilibili anti-hotlink Referer/User-Agent headers,
     * RGB_565 decode savings, 20% RAM cache, and 128 MB disk cache (A-06 / Batch V6).
     */
    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .okHttpClient { BiliImageHeaders.createBiliOkHttpClient() }
            .allowRgb565(true)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(COIL_MEMORY_CACHE_PERCENT)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(128L * 1024L * 1024L)
                    .build()
            }
            .crossfade(220)
            .respectCacheHeaders(false)
            .build()
    }

    fun startInitializationAsync() {
        if (_initState.value is CoreInitState.Ready) return
        appScope.launch {
            ensureCoreReady()
        }
    }

    fun retryInitialization() {
        appScope.launch {
            _initState.value = CoreInitState.Loading
            ensureCoreReady(forceRetry = true)
        }
    }

    suspend fun ensureCoreReady(forceRetry: Boolean = false): CoreInitState {
        if (!forceRetry && _initState.value is CoreInitState.Ready) {
            return _initState.value
        }
        return initMutex.withLock {
            if (!forceRetry && _initState.value is CoreInitState.Ready) {
                return@withLock _initState.value
            }
            _initState.value = CoreInitState.Loading
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val dataDir = filesDir.absolutePath
                    val cacheDir = cacheDir.absolutePath
                    gateway.initPaths(dataDir = dataDir, cacheDir = cacheDir)
                    val snapshot = gateway.loadLibrary()
                    mediaCacheManager.updateSettings(
                        autoCache = snapshot.settings.autoCache,
                        maxCacheMB = snapshot.settings.maxCacheMB,
                    )
                    // L-06: Media3/queue objects are main-thread confined: never mutate them from
                    // the IO dispatcher that loaded the library.
                    withContext(Dispatchers.Main.immediate) {
                        playbackController.setPlayMode(PlayMode.fromWire(snapshot.settings.playMode))
                        playbackController.syncLibraryTracks(snapshot.tracks)
                    }
                    CoreInitState.Ready(
                        backendName = gateway.backendName,
                        initialSnapshot = snapshot,
                    )
                }.getOrElse { err ->
                    CoreInitState.Error(err.message ?: "核心引擎初始化失败")
                }
            }
            _initState.value = result
            result
        }
    }

    /**
     * Blocking helper intended ONLY for ExoPlayer's background loader thread (never main thread)
     * when [com.biliwave.android.playback.BiliWavePlaybackService] starts cold before the Activity.
     */
    fun ensureCoreReadyBlocking() {
        if (_initState.value is CoreInitState.Ready) return
        runBlocking(Dispatchers.IO) {
            ensureCoreReady()
        }
    }

    internal companion object {
        const val COIL_MEMORY_CACHE_PERCENT = 0.20
    }
}
