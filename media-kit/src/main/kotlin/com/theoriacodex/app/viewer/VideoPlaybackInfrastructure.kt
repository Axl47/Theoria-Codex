@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.source.MediaSource
import com.theoriacodex.app.diagnostics.MediaStartListener
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.NetworkUsage
import com.theoriacodex.app.diagnostics.SniffingDataSource
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.media.isMediaNetworkMetered
import com.theoriacodex.app.media.mediaNetworkMeteredChanges
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient

internal const val VIDEO_PLAYBACK_CACHE_MAX_BYTES = 256L * 1024L * 1024L

const val VIEWER_VIDEO_PREFETCH_BYTES = 4L * 1024L * 1024L
internal const val FEED_PREVIEW_TARGET_BUFFER_BYTES = 1 * 1024 * 1024
internal const val FEED_PREVIEW_MIN_BUFFER_MS = 1_000
internal const val FEED_PREVIEW_MAX_BUFFER_MS = 12_000
internal const val FEED_PREVIEW_PLAYBACK_BUFFER_MS = 750
internal const val FEED_PREVIEW_REBUFFER_MS = 1_000
private const val FEED_PREVIEW_PLAYBACK_BUFFER_US = FEED_PREVIEW_PLAYBACK_BUFFER_MS * 1_000L

internal const val VIEWER_START_BUFFER_MS = 500

internal enum class VideoPlaybackProfile(val usesPlatformDiagnostics: Boolean) {
    FEED_PREVIEW(usesPlatformDiagnostics = false),
    VIEWER(usesPlatformDiagnostics = true),
}

internal object VideoLoadControlFactory {
    fun create(profile: VideoPlaybackProfile): LoadControl {
        return when (profile) {
            VideoPlaybackProfile.FEED_PREVIEW -> FeedPreviewLoadControl()
            VideoPlaybackProfile.VIEWER -> ViewerLoadControl()
        }
    }
}

private class FeedPreviewLoadControl : DefaultLoadControl(
    DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    FEED_PREVIEW_MIN_BUFFER_MS,
    FEED_PREVIEW_MIN_BUFFER_MS,
    FEED_PREVIEW_MAX_BUFFER_MS,
    FEED_PREVIEW_MAX_BUFFER_MS,
    FEED_PREVIEW_PLAYBACK_BUFFER_MS,
    FEED_PREVIEW_PLAYBACK_BUFFER_MS,
    FEED_PREVIEW_REBUFFER_MS,
    FEED_PREVIEW_REBUFFER_MS,
    FEED_PREVIEW_TARGET_BUFFER_BYTES,
    false,
    false,
    0,
    false,
    emptyMap(),
) {
    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean =
        (parameters.playWhenReady || parameters.bufferedDurationUs < FEED_PREVIEW_PLAYBACK_BUFFER_US) &&
            super.shouldContinueLoading(parameters)
}

private class ViewerLoadControl : DefaultLoadControl(
    DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    DEFAULT_MIN_BUFFER_MS,
    DEFAULT_MIN_BUFFER_FOR_LOCAL_PLAYBACK_MS,
    DEFAULT_MAX_BUFFER_MS,
    DEFAULT_MAX_BUFFER_FOR_LOCAL_PLAYBACK_MS,
    VIEWER_START_BUFFER_MS,
    DEFAULT_BUFFER_FOR_PLAYBACK_FOR_LOCAL_PLAYBACK_MS,
    DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
    DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_FOR_LOCAL_PLAYBACK_MS,
    DEFAULT_TARGET_BUFFER_BYTES,
    DEFAULT_PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS,
    DEFAULT_PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS_FOR_LOCAL_PLAYBACK,
    DEFAULT_BACK_BUFFER_DURATION_MS,
    DEFAULT_RETAIN_BACK_BUFFER_FROM_KEYFRAME,
    emptyMap(),
) {
    private var stalled = false

    override fun onPrepared(playerId: PlayerId) {
        stalled = false
        super.onPrepared(playerId)
    }

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        if (parameters.rebuffering) stalled = true
        return super.shouldStartPlayback(parameters) && (
            parameters.rebuffering || !stalled ||
                Util.getPlayoutDurationForMediaDuration(parameters.bufferedDurationUs, parameters.playbackSpeed) >=
                Util.msToUs(DEFAULT_BUFFER_FOR_PLAYBACK_MS.toLong())
            )
    }
}

class VideoPlaybackInfrastructure(
    context: Context,
    httpClient: OkHttpClient = OkHttpClient(),
) {
    val feedPositionHandoff = FeedVideoPositionHandoff()
    private val appContext = context.applicationContext
    private val feedPlayers = lazy { FeedPreviewPlayerPool(this) }
    val feedPreviewPlayerPool: FeedPreviewPlayerPool
        get() = feedPlayers.value
    private val viewerPlayers = lazy { ViewerVideoPlayerPool(this) }
    val viewerVideoPlayerPool: ViewerVideoPlayerPool
        get() = viewerPlayers.value
    internal val hasActiveViewerPlayer: Boolean
        get() = viewerPlayers.isInitialized() && viewerPlayers.value.activePlayerCount() > 0
    @Volatile
    private var viewerStreamActive: Boolean = false
    private val hostConnections = VideoHostConnections()
    private val videoClient = videoHttpClient(httpClient, hostConnections.listener)
    private val warmer = VideoConnectionWarmer(videoClient)
    private val fileTailClient = fileTailOnly(videoClient)
    private val prefetchHeadClient = rangeHonouringOnly(videoClient)
    private val earlyHeadClient = Call.Factory { request ->
        prefetchHeadClient.newCall(request.newBuilder().tag(EarlyHeadCallTag::class.java, EarlyHeadCallTag).build())
    }
    private val speculative = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefetchedVideos = RecentKeys(PREFETCHED_VIDEOS_REMEMBERED)
    private val feedLoad = FeedPlaybackLoad()
    private val cache = SimpleCache(
        File(appContext.cacheDir, VIDEO_PLAYBACK_CACHE_DIRECTORY),
        LeastRecentlyUsedCacheEvictor(VIDEO_PLAYBACK_CACHE_MAX_BYTES),
        VideoCacheDatabaseProvider(appContext),
    )
    private val earlyHeads = EarlyVideoHeads(
        cache = cache,
        scope = speculative,
        allowSpeculative = { !viewerStreamActive && !appContext.isMediaNetworkMetered() },
        meteredChanges = appContext.mediaNetworkMeteredChanges(),
        fetchHead = { request, maxBytes ->
            prefetch(request, maxBytes, waitForWriters = false, trailingMovie = false, headClient = earlyHeadClient).outcome ==
                ViewerPrefetchOutcome.WARMED
        },
        onHeadCached = { request, cacheKey ->
            val spec = DataSpec.Builder()
                .setUri(videoLocationToUri(request.location))
                .setKey(cacheKey)
                .setLength(FIRST_SCREEN_HEAD_BYTES)
                .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
                .build()
            prefetchTrailingMovie(spec, request.headers, yieldToWriters = true)
        },
        warm = ::warmConnection,
        awaitReusableSlot = { location, adopted -> hostConnections.awaitReusableSlot(location, adopted) },
    )
    private val idleDrainer = IdleChunkDrainer(
        scope = speculative,
        allowDrain = { !viewerStreamActive && !appContext.isMediaNetworkMetered() },
    )
    private val sharedFactories = SharedVideoFactories(
        http = AbandoningHttpDataSourceFactory(videoClient),
        local = DefaultDataSource.Factory(appContext),
        cache = cache,
    )
    private val feedHttpFactory = IdleCompletingHttpDataSourceFactory(videoClient, idleDrainer, FEED_INITIAL_CACHE_CHUNK_BYTES)

    private val lookahead = lazy {
        FeedVideoLookahead(
            scope = speculative,
            admission = MediaAdmission.shared,
            playersIdle = feedLoad.idle,
            metered = appContext.mediaNetworkMeteredChanges(),
            prefetch = { request -> prefetch(request, FEED_VIDEO_PREFETCH_BYTES, waitForWriters = false) },
            warm = ::warmConnection,
        )
    }
    val feedVideoLookahead: FeedVideoLookahead
        get() = lookahead.value

    internal fun onViewerStreamAcquired() {
        viewerStreamActive = true
        earlyHeads.cancelAll()
        idleDrainer.cancelAll()
        if (lookahead.isInitialized()) lookahead.value.stop()
        if (feedPlayers.isInitialized()) feedPlayers.value.stopForViewer()
    }

    internal fun onViewerStreamReleased(activeCount: Int) {
        viewerStreamActive = activeCount > 0
    }

    internal fun nudgeIdleFeedChunks(owner: Any) {
        idleDrainer.nudge(owner)
    }

    fun prefetchFirstScreen(requests: List<VideoPlaybackRequest>) {
        earlyHeads.start(requests)
    }

    fun prefetchVisibleFeedVideos(owner: Any, requests: List<VideoPlaybackRequest>) {
        earlyHeads.startForFeed(owner, requests)
    }

    fun stopVisibleFeedVideoPrefetch(owner: Any) {
        earlyHeads.stopForFeed(owner)
    }

    internal fun prefetchFirstScreen(requests: List<VideoPlaybackRequest>, maxBytes: Long) {
        earlyHeads.start(requests, maxBytes)
    }

    internal fun cancelFirstScreenPrefetch() {
        earlyHeads.cancelAll()
    }

    internal fun isEarlyHeadAdopted(request: VideoPlaybackRequest): Boolean =
        earlyHeads.isAdopted(videoCacheKey(request.location, request.headers))

    internal fun activeEarlySpeculativeCount(): Int = earlyHeads.activeSpeculativeCount()

    internal fun activeIdleDrainCount(): Int = idleDrainer.drainingSessionCount()

    fun bind(
        request: VideoPlaybackRequest,
        boundedLocks: Boolean = false,
        transfers: MediaStartListener.Transfers? = null,
        idleDrainOwner: Any? = null,
    ): BoundVideoPlaybackRequest {
        val cacheKey = if (request.usesSharedCache()) videoCacheKey(request.location, request.headers) else null
        val playbackSources = playbackDataSourceFactory(request, boundedLocks, idleDrainOwner)
        val dataSourceFactory = transfers?.let { listener ->
            DataSource.Factory {
                SniffingDataSource(playbackSources.createDataSource(), listener::capturingResponse, listener::noteResponse).apply { addTransferListener(listener) }
            }
        } ?: playbackSources
        val separateAudio = request.audioTracks.filter { it.url.isNotBlank() }
        val mediaItem = MediaItem.Builder()
            .setUri(videoLocationToUri(request.location))
            .setMimeType(streamMimeType(request.mime))
            .setCustomCacheKey(cacheKey)
            .setTag(separateAudio.takeIf { it.isNotEmpty() }?.let { tracks -> SeparateAudioLabels(tracks.map { it.label }) })
            .build()
        return BoundVideoPlaybackRequest(
            request = request,
            mediaSourceFactory = StreamMediaSourceFactory(
                dataSourceFactory = dataSourceFactory,
                audio = separateAudio,
                subtitles = request.subtitles.filter { it.url.isNotBlank() },
                continueLoadingCheckIntervalBytes = FEED_CONTINUATION_CACHE_CHUNK_BYTES.toInt().takeIf { boundedLocks },
            ),
            mediaItem = mediaItem,
        )
    }

    internal fun playbackDataSourceFactory(
        request: VideoPlaybackRequest,
        boundedLocks: Boolean = false,
        idleDrainOwner: Any? = null,
    ): DataSource.Factory {
        val cacheKey = if (request.usesSharedCache()) videoCacheKey(request.location, request.headers) else null
        val httpFactory = when {
            !boundedLocks -> sharedFactories.http
            idleDrainOwner != null ->
                IdleCompletingHttpDataSourceFactory(videoClient, idleDrainer, FEED_INITIAL_CACHE_CHUNK_BYTES, idleDrainOwner)
            else -> feedHttpFactory
        }
        val upstream = requestScopedHttp(request.headers, httpFactory)
        return if (cacheKey != null) {
            videoCacheDataSourceFactory(
                sharedFactories.cache,
                upstream,
                lockChunkBytes = FEED_CONTINUATION_CACHE_CHUNK_BYTES.takeIf { boundedLocks },
                initialLockChunkBytes = FEED_INITIAL_CACHE_CHUNK_BYTES.takeIf { boundedLocks },
                handOver = { key ->
                    earlyHeads.handOver(key)
                        ?: if (lookahead.isInitialized()) lookahead.value.handOver(key) else null
                },
            )
        } else {
            DefaultDataSource.Factory(appContext, upstream)
        }
    }

    internal fun buildPlayer(profile: VideoPlaybackProfile, surface: MediaSurface, configure: ExoPlayer.Builder.() -> Unit = {}): ExoPlayer =
        playerBuilder(profile).apply(configure).build().apply {
            addAnalyticsListener(MediaStartListener(this, surface, prefetchedVideos::contains))
            if (surface == MediaSurface.FEED) addAnalyticsListener(feedLoad.listener())
        }

    internal fun playerBuilder(profile: VideoPlaybackProfile): ExoPlayer.Builder {
        val renderers = SideLoadedSubtitleRenderersFactory(appContext)
            .setEnableDecoderFallback(true)
        return ExoPlayer.Builder(appContext, renderers)
            .setTrackSelector(SubtitleReloadingTrackSelector(appContext))
            .setLoadControl(VideoLoadControlFactory.create(profile))
            .setUsePlatformDiagnostics(profile.usesPlatformDiagnostics)
    }

    fun warm(request: VideoPlaybackRequest): Job = speculative.launch { warmConnection(request) }

    private suspend fun warmConnection(request: VideoPlaybackRequest) {
        if (!isHttpVideoLocation(request.location) || appContext.isMediaNetworkMetered()) return
        if (request.usesSharedCache() && sharedFactories.cache.isFullyCached(videoCacheKey(request.location, request.headers))) return
        warmer.warm(request.location, request.headers)
    }

    suspend fun prefetch(
        request: VideoPlaybackRequest,
        maxBytes: Long = VIEWER_VIDEO_PREFETCH_BYTES,
        waitForWriters: Boolean = true,
        trailingMovie: Boolean = true,
        headClient: Call.Factory = prefetchHeadClient,
    ): ViewerPrefetchResult {
        if (!request.usesSharedCache()) {
            return ViewerPrefetchResult(ViewerPrefetchOutcome.SKIPPED)
        }
        val (location, headers) = request
        return withContext(Dispatchers.IO) {
            val cacheKey = videoCacheKey(location, headers)
            val cachedFromStart = sharedFactories.cache.getCachedLength(cacheKey, 0L, maxBytes).coerceAtLeast(0L)
            val head = DataSpec.Builder()
                .setUri(videoLocationToUri(location))
                .setKey(cacheKey)
                .setLength(maxBytes)
                .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
                .build()
            val yieldToWriters = !waitForWriters
            val resumeRefetchesPrefix = cachedFromStart > 0L && sharedFactories.cache.getContentMetadata(cacheKey).get(RANGES_IGNORED_METADATA, 0L) != 0L
            val headWritten = try {
                if (cachedFromStart < maxBytes && !resumeRefetchesPrefix) {
                    readThroughCache(head.subrange(cachedFromStart), headers, headClient, yieldToWriters) { prefetchedVideos.add(cacheKey) }
                }
                true
            } catch (_: RangeHeldByAnotherWriter) {
                false
            }
            currentCoroutineContext().ensureActive()
            if (headWritten && trailingMovie) prefetchTrailingMovie(head, headers, yieldToWriters)
            val cachedBytes = sharedFactories.cache.getCachedBytes(cacheKey, 0L, maxBytes)
            if (cachedBytes > 0L) {
                ViewerPrefetchResult(
                    outcome = ViewerPrefetchOutcome.WARMED,
                    bytesCached = cachedBytes,
                )
            } else {
                ViewerPrefetchResult(ViewerPrefetchOutcome.FAILED)
            }
        }
    }

    private suspend fun prefetchTrailingMovie(head: DataSpec, headers: Map<String, String>, yieldToWriters: Boolean) {
        val key = checkNotNull(head.key)
        val tail = cachedTrailingMovieSpan(sharedFactories.cache, key) ?: return
        val tailSpec = head.buildUpon().setPosition(tail.first).setLength(tail.last - tail.first + 1).build()
        runCatchingPreservingCancellation { readThroughCache(tailSpec, headers, fileTailClient, yieldToWriters) { prefetchedVideos.add(key) } }
    }

    private suspend fun readThroughCache(
        spec: DataSpec,
        headers: Map<String, String>,
        client: Call.Factory,
        yieldToWriters: Boolean,
        onNetworkBytes: () -> Unit = {},
    ) {
        val calls = CancellableCalls(client)
        val source = cacheDataSourceFactory(
            headers, lockChunkBytes = VIDEO_CACHE_CHUNK_BYTES, http = AbandoningHttpDataSourceFactory(calls), yieldToWriters = yieldToWriters,
        ).createDataSource()
        source.addTransferListener(NetworkBytes(onNetworkBytes))
        runCancellable(calls::cancel) { readThrough(source, spec) }
    }

    suspend fun copyFullyCached(
        location: String,
        headers: Map<String, String>,
        destination: File,
    ): Boolean {
        if (!isHttpVideoLocation(location)) return false
        return withContext(Dispatchers.IO) {
            copyFullyCachedVideo(sharedFactories.cache, videoCacheKey(location, headers), destination)
        }
    }

    suspend fun sampleFrames(
        location: String,
        headers: Map<String, String>,
        count: Int,
        sizePx: Int,
        budget: NetworkBudget,
    ): FrameSample = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext().job
        val uri = videoLocationToUri(location)
        if (!isHttpVideoLocation(location)) {
            return@withContext sampleVideoFrames(sharedFactories.local.createDataSource(), uri, key = null, count, sizePx, job)
        }
        val immutableHeaders = headers.toMap()
        val http = AbandoningHttpDataSourceFactory(videoClient.newBuilder().addNetworkInterceptor(budget.interceptor).build())
        val upstream = ResolvingDataSource.Factory(http) { it.withAdditionalHeaders(immutableHeaders) }
        val source = CacheDataSource.Factory()
            .setCache(sharedFactories.cache)
            .setUpstreamDataSourceFactory(upstream)
            .setCacheWriteDataSinkFactory(null)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .createDataSource()
        sampleVideoFrames(source, uri, videoCacheKey(location, headers), count, sizePx, job)
    }

    internal suspend fun clearDisposableCache() = withContext(Dispatchers.IO) {
        sharedFactories.cache.keys.toList().forEach(sharedFactories.cache::removeResource)
    }

    suspend fun cachedBytes(location: String, headers: Map<String, String>): Long = withContext(Dispatchers.IO) {
        sharedFactories.cache.getCachedBytes(videoCacheKey(location, headers), 0L, Long.MAX_VALUE)
    }

    suspend fun removeCached(location: String, headers: Map<String, String>) = withContext(Dispatchers.IO) {
        sharedFactories.cache.removeResource(videoCacheKey(location, headers))
    }

    internal suspend fun disposableCacheBytes(): Long = withContext(Dispatchers.IO) {
        sharedFactories.cache.cacheSpace
    }

    private fun cacheDataSourceFactory(
        headers: Map<String, String>,
        lockChunkBytes: Long,
        http: DataSource.Factory,
        yieldToWriters: Boolean,
    ): CacheDataSource.Factory =
        videoCacheDataSourceFactory(
            sharedFactories.cache, requestScopedHttp(headers, http), blockOnCache = true, lockChunkBytes = lockChunkBytes, yieldToWriters = yieldToWriters,
        )

    internal fun dataSourceFactory(headers: Map<String, String>): DataSource.Factory =
        DefaultDataSource.Factory(appContext, requestScopedHttp(headers))

    private fun requestScopedHttp(headers: Map<String, String>, http: DataSource.Factory = sharedFactories.http): DataSource.Factory {
        val immutableHeaders = headers.toMap()
        return ResolvingDataSource.Factory(http) { dataSpec -> dataSpec.withAdditionalHeaders(immutableHeaders) }
    }
}

private fun readThrough(source: DataSource, spec: DataSpec) {
    try {
        source.open(spec)
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (source.read(buffer, 0, buffer.size) != C.RESULT_END_OF_INPUT) Unit
    } finally {
        source.close()
    }
}

internal fun Cache.isFullyCached(key: String): Boolean {
    val length = ContentMetadata.getContentLength(getContentMetadata(key))
    return length > 0L && isCached(key, 0L, length)
}

suspend fun copyFullyCachedVideo(cache: Cache, cacheKey: String, destination: File): Boolean {
    val length = ContentMetadata.getContentLength(cache.getContentMetadata(cacheKey))
    if (length <= 0L || !cache.isCached(cacheKey, 0L, length)) return false
    val cacheOnly = CacheDataSource(cache, null)
    return runCatchingPreservingCancellation {
        try {
            cacheOnly.open(DataSpec.Builder().setUri(cacheKey).setKey(cacheKey).build())
            destination.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = cacheOnly.read(buffer, 0, buffer.size)
                    if (read == C.RESULT_END_OF_INPUT) break
                    output.write(buffer, 0, read)
                }
            }
            destination.length() == length
        } finally {
            cacheOnly.close()
        }
    }.getOrDefault(false)
}

fun videoCacheDataSourceFactory(
    cache: Cache,
    upstream: DataSource.Factory,
    blockOnCache: Boolean = false,
    lockChunkBytes: Long? = null,
    initialLockChunkBytes: Long? = lockChunkBytes,
    yieldToWriters: Boolean = false,
    handOver: ((String) -> Job?)? = null,
): CacheDataSource.Factory = CacheDataSource.Factory()
    .setCache(
        (lockChunkBytes?.let { BoundedLockCache(cache, it, initialLockChunkBytes ?: it) } ?: cache)
            .let { locks -> if (yieldToWriters) YieldingCache(locks) else locks }
            .let { locks -> handOver?.let { HandOverCache(locks, it) } ?: locks },
    )
    .setUpstreamDataSourceFactory(RangeRecordingDataSource.Factory(upstream, cache))
    .setFlags(
        CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR or
            (if (blockOnCache || yieldToWriters) CacheDataSource.FLAG_BLOCK_ON_CACHE else 0),
    )
    .apply { if (NetworkUsage.enabled) setEventListener(NetworkUsage.videoCacheListener) }

private class NetworkBytes(private val onFirst: () -> Unit) : TransferListener {
    @Volatile private var seen = false

    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

    override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
        if (isNetwork && bytesTransferred > 0 && !seen) {
            seen = true
            onFirst()
        }
    }

    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
}

private suspend fun runCancellable(cancel: () -> Unit, block: () -> Unit) {
    suspendCancellableCoroutine<Unit> { continuation ->
        continuation.invokeOnCancellation { cancel() }
        try {
            block()
            if (continuation.isActive) continuation.resumeWith(Result.success(Unit))
        } catch (error: Throwable) {
            if (continuation.isActive) continuation.resumeWith(Result.failure(error))
        }
    }
}

data class BoundVideoPlaybackRequest(
    val request: VideoPlaybackRequest,
    val mediaSourceFactory: MediaSource.Factory,
    val mediaItem: MediaItem,
)

interface VideoPlaybackInfrastructureOwner {
    val videoPlaybackInfrastructure: VideoPlaybackInfrastructure
}

fun Context.videoPlaybackInfrastructure(): VideoPlaybackInfrastructure {
    val owner = applicationContext as? VideoPlaybackInfrastructureOwner
        ?: error("Application must own VideoPlaybackInfrastructure")
    return owner.videoPlaybackInfrastructure
}

fun Context.videoPlaybackInfrastructureOrNull(): VideoPlaybackInfrastructure? =
    (applicationContext as? VideoPlaybackInfrastructureOwner)?.videoPlaybackInfrastructure

fun Context.feedVideoLookahead(): FeedVideoLookahead? =
    (applicationContext as? VideoPlaybackInfrastructureOwner)?.videoPlaybackInfrastructure?.feedVideoLookahead

fun Context.warmVideoConnection(request: VideoPlaybackRequest) {
    (applicationContext as? VideoPlaybackInfrastructureOwner)?.videoPlaybackInfrastructure?.warm(request)
}

internal fun videoCacheKey(
    location: String,
    headers: Map<String, String>,
): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.updateLengthPrefixed(location)
    headers.entries
        .sortedWith(compareBy<Map.Entry<String, String>> { entry -> entry.key.lowercase() }
            .thenBy { entry -> entry.key })
        .forEach { (name, value) ->
            digest.updateLengthPrefixed(name.lowercase())
            digest.updateLengthPrefixed(value)
        }
    return "theoria-video-v1-${digest.digest().toHexString()}"
}

private class RecentKeys(private val capacity: Int) {
    private val keys = LinkedHashSet<String>()

    @Synchronized
    fun add(key: String) {
        keys.remove(key)
        keys.add(key)
        if (keys.size > capacity) keys.remove(keys.first())
    }

    @Synchronized
    fun contains(key: String): Boolean = key in keys
}

internal class VideoCacheDatabaseProvider(context: Context) : StandaloneDatabaseProvider(context) {
    init {
        setOpenParams(
            SQLiteDatabase.OpenParams.Builder()
                .setJournalMode("WAL")
                .setSynchronousMode("NORMAL")
                .build(),
        )
    }
}

private data class SharedVideoFactories(
    val http: DataSource.Factory,
    val local: DataSource.Factory,
    val cache: SimpleCache,
)

private fun MessageDigest.updateLengthPrefixed(value: String) {
    val bytes = value.toByteArray(Charsets.UTF_8)
    update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(bytes.size).array())
    update(bytes)
}

private fun ByteArray.toHexString(): String = joinToString(separator = "") { byte ->
    (byte.toInt() and 0xff).toString(16).padStart(2, '0')
}

private const val PREFETCHED_VIDEOS_REMEMBERED = 64

private const val VIDEO_PLAYBACK_CACHE_DIRECTORY = "theoria_codex/media3/previews"
