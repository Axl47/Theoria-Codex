package com.theoriacodex.app

import android.app.Activity
import android.net.ConnectivityManager
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import com.theoriacodex.app.network.ConnectionMemory
import com.theoriacodex.app.network.SharedPreferencesRecentHostStore
import android.app.Application
import java.util.concurrent.atomic.AtomicReference
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.ImageDecoderDecoder
import coil.disk.DiskCache
import com.theoriacodex.app.network.AndroidBrowserCookieStore
import com.theoriacodex.app.customsites.SiteCookieBridge
import com.theoriacodex.app.customsites.SiteCookieBridgeOwner
import com.theoriacodex.app.di.DefaultTheoriaAppContainer
import com.theoriacodex.app.extensions.ExtensionSourceHost
import com.theoriacodex.app.series.addExtensionIcons
import com.theoriacodex.app.di.TheoriaAppContainer
import com.theoriacodex.app.di.TheoriaAppContainerOwner
import com.theoriacodex.app.diagnostics.DiagnosticLogStore
import com.theoriacodex.app.diagnostics.DiagnosticReporter
import com.theoriacodex.app.diagnostics.MediaTimings
import com.theoriacodex.app.diagnostics.installCrashCapture
import com.theoriacodex.app.diagnostics.installDebugStrictMode
import com.theoriacodex.app.diagnostics.installOffMainChecker
import com.theoriacodex.app.diagnostics.NetworkUsage
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.app.media.AnimatedWebPDecoder
import com.theoriacodex.app.media.FileBackedGifDecoder
import com.theoriacodex.app.media.spool.SpoolGifFetcher
import com.theoriacodex.app.media.UndecodableImageEviction
import com.theoriacodex.app.network.AppHttpClients
import com.theoriacodex.app.network.AppHttpClientsOwner
import com.theoriacodex.app.network.WebViewChallengeBrowser
import com.theoriacodex.app.media.MediaNetworkOwner
import com.theoriacodex.app.media.NetworkMonitor
import com.theoriacodex.sources.http.ChallengeBrowsers
import com.theoriacodex.sources.http.ChallengePass
import com.theoriacodex.sources.http.siteRoot
import okhttp3.Request
import com.theoriacodex.sources.http.HostOutageTracker
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructure
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructureOwner
import com.theoriacodex.data.storage.ApplicationDataReadiness
import com.theoriacodex.data.storage.ApplicationDataState
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class TheoriaApplication :
    Application(),
    ImageLoaderFactory,
    TheoriaAppContainerOwner,
    AppHttpClientsOwner,
    VideoPlaybackInfrastructureOwner,
    SiteCookieBridgeOwner,
    MediaNetworkOwner {
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var readiness: ApplicationDataReadiness<TheoriaAppContainer>
    private var initializingContainer: DefaultTheoriaAppContainer? = null

    override val siteCookieBridge = SiteCookieBridge(AndroidBrowserCookieStore)

    private val networkMonitor = lazy { NetworkMonitor(this) }

    private val networkOnline by lazy { networkMonitor.value.online }

    override val mediaNetworkMetered: Boolean
        get() = networkMonitor.value.metered ?: true

    override val mediaNetworkMeteredChanges: Flow<Boolean>
        get() = networkMonitor.value.meteredChanges.map { it ?: true }.distinctUntilChanged()

    private val hostOutages by lazy { HostOutageTracker(isOnline = { networkOnline.value }) }

    val challengeBrowsers = ChallengeBrowsers(AndroidBrowserCookieStore, WebViewChallengeBrowser(this))

    private val extensionHost = ExtensionSourceHost().also { it.attach(this, challengeBrowsers) { hostOutages } }

    override val httpClients = AppHttpClients(
        siteCookieBridge.cookieJar,
        ConnectionMemory(
            SharedPreferencesRecentHostStore(this),
            activeNetwork = { getSystemService(ConnectivityManager::class.java).activeNetwork },
        ),
        siteCookieBridge::userAgentFor,
        siteCookieBridge::isAllowed,
        siteCookieBridge::mediaAuthorizationFor,
        extensionHost.mediaInterceptor,
        ChallengePass(challengeBrowsers, { hostOutages.holdsOffChallengePass(it) }, siteCookieBridge::keepsCookies, Request::siteRoot),
        hostOutages,
    )

    override val videoPlaybackInfrastructure: VideoPlaybackInfrastructure by lazy {
        VideoPlaybackInfrastructure(this, httpClients.video)
    }

    override val appContainerState: StateFlow<ApplicationDataState<TheoriaAppContainer>>
        get() = readiness.state

    internal var diagnosticReporter: DiagnosticReporter? = null
        private set

    @Volatile
    var createdAtElapsedMs: Long = 0L
        private set

    private val startupHostState = AtomicReference(StartupHostState.PENDING)
    private val pendingStartupFeedPrefetch = AtomicReference<(() -> Unit)?>(null)

    internal fun runWhenStartupFeedHostCreated(action: () -> Unit) {
        when (startupHostState.get()) {
            StartupHostState.FEED_HOST -> {
                action()
                return
            }
            StartupHostState.OTHER -> return
            StartupHostState.PENDING -> {
                pendingStartupFeedPrefetch.set(action)
                when (startupHostState.get()) {
                    StartupHostState.FEED_HOST -> pendingStartupFeedPrefetch.getAndSet(null)?.invoke()
                    StartupHostState.OTHER -> pendingStartupFeedPrefetch.set(null)
                    StartupHostState.PENDING -> Unit
                }
            }
        }
    }

    override fun onCreate() {
        createdAtElapsedMs = SystemClock.elapsedRealtime()
        super.onCreate()
        registerStartupFeedHostCallbacks()
        if (getProcessName() == packageName) startDiagnostics()
        readiness = ApplicationDataReadiness(
            applicationScope = applicationScope,
            initializationDispatcher = Dispatchers.IO,
        ) {
            val container = initializingContainer
                ?: DefaultTheoriaAppContainer(this@TheoriaApplication, siteCookieBridge, httpClients, hostOutages, networkOnline, extensionHost).also { created ->
                    initializingContainer = created
                }
            container.awaitDurableStores()
            container
        }
        startAppContainerIfAllowed(
            benchmarkFixturesEnabled = BuildConfig.BENCHMARK_FIXTURES_ENABLED,
            developerCopyEnabled = BuildConfig.DEVELOPER_COPY_ENABLED,
            packageName = packageName,
            processName = getProcessName(),
            start = ::startAppContainer,
        )
    }

    private fun registerStartupFeedHostCallbacks() {
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
                val next = if (isStartupFeedHostActivity(activity, savedInstanceState)) {
                    StartupHostState.FEED_HOST
                } else {
                    StartupHostState.OTHER
                }
                if (startupHostState.compareAndSet(StartupHostState.PENDING, next)) {
                    val pending = pendingStartupFeedPrefetch.getAndSet(null)
                    if (next == StartupHostState.FEED_HOST) pending?.invoke()
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    private fun startDiagnostics() {
        val store = DiagnosticLogStore(filesDir.resolve("theoria_codex/diagnostics"))
        Diagnostics.install(store)
        installOffMainChecker()
        installDebugStrictMode()
        installCrashCapture(store)
        MediaTimings.log.useMeteredCheck { networkMonitor.takeIf { it.isInitialized() }?.value?.metered }
        diagnosticReporter = DiagnosticReporter(
            this,
            store,
            "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) ${BuildConfig.BUILD_TYPE}",
        )
        Diagnostics.report("app", "Started ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
    }

    override fun startAppContainer() = readiness.start()

    override suspend fun awaitAppContainer(): TheoriaAppContainer = readiness.awaitReady()

    override suspend fun retryAppContainer(): TheoriaAppContainer = readiness.retry()

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) releaseMemoryCaches()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        releaseMemoryCaches()
    }

    private fun releaseMemoryCaches() {
        val state = readiness.state.value as? ApplicationDataState.Ready ?: return
        state.value.sources.pixivUgoiraClient.releaseMemoryCaches()
        state.value.pictures?.let { pictures -> state.value.applicationScope.launch { pictures.releaseModels() } }
    }

    override fun newImageLoader(): ImageLoader {
        val diskCache = DiskCache.Builder()
            .directory(cacheDir.resolve(IMAGE_DISK_CACHE_DIRECTORY))
            .maxSizeBytes(IMAGE_DISK_CACHE_MAX_BYTES)
            .build()
        return ImageLoader.Builder(this)
            .components {
                add(SpoolGifFetcher.Factory(this@TheoriaApplication))
                add(AnimatedWebPDecoder.Factory())
                add(FileBackedGifDecoder.Factory())
                add(ImageDecoderDecoder.Factory())
                addExtensionIcons()
            }
            .diskCache(diskCache)
            .respectCacheHeaders(false)
            .eventListenerFactory(UndecodableImageEviction.factory(diskCache, NetworkUsage::countingImageResults))
            .okHttpClient { httpClients.images }
            .build()
    }
}

private const val IMAGE_DISK_CACHE_DIRECTORY = "image_cache"
private const val IMAGE_DISK_CACHE_MAX_BYTES = 512L * 1024L * 1024L

private enum class StartupHostState { PENDING, FEED_HOST, OTHER }

internal fun isStartupFeedHostActivity(activity: Activity, savedInstanceState: Bundle?): Boolean = when {
    activity is MainActivity -> savedInstanceState != null || activity.intent?.hasIncomingPayload() != true
    BuildConfig.DEBUG && activity.javaClass == ComponentActivity::class.java -> true
    else -> false
}

internal fun shouldStartAppContainer(
    benchmarkFixturesEnabled: Boolean,
    packageName: String,
    processName: String?,
    developerCopyEnabled: Boolean = false,
): Boolean {
    if (developerCopyEnabled && (processName == null || processName == "$packageName:developerCopy")) return false
    val benchmarkFixtureProcess = "$packageName:benchmarkFixture"
    return !benchmarkFixturesEnabled || processName != benchmarkFixtureProcess
}

internal inline fun startAppContainerIfAllowed(
    benchmarkFixturesEnabled: Boolean,
    packageName: String,
    processName: String?,
    developerCopyEnabled: Boolean = false,
    start: () -> Unit,
) {
    if (shouldStartAppContainer(benchmarkFixturesEnabled, packageName, processName, developerCopyEnabled)) {
        start()
    }
}
