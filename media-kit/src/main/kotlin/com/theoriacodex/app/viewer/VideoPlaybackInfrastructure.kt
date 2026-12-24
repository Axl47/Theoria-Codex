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
import com.theoriacodex.app.media.allowsVideoPrefetch
import com.theoriacodex.app.media.mediaNetworkMeteredChanges
import com.theoriacodex.app.network.CancellableCalls
import com.theoriacodex.app.network.withCancellableCalls
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.sources.http.RateLimitInterceptor.Companion.withoutRateLimitRecording
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

internal const val VIDEO_PLAYBACK_CACHE_MAX_BYTES = 256L * 1024L * 1024L

const val VIEWER_VIDEO_PREFETCH_BYTES = 4L * 1024L * 1024L
internal const val FEED_PREVIEW_TARGET_BUFFER_BYTES = 1 * 1024 * 1024
internal const val FEED_PREVIEW_MAX_BUFFER_MS = 12_000
internal const val FEED_PREVIEW_PLAYBACK_BUFFER_MS = 750
internal const val FEED_PREVIEW_REBUFFER_MS = 1_000
private const val FEED_LOAD_CHECK_INTERVAL_BYTES = 512 * 1024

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
    FEED_PREVIEW_REBUFFER_MS,
    FEED_PREVIEW_REBUFFER_MS,
    FEED_PREVIEW_MAX_BUFFER_MS,
    FEED_PREVIEW_MAX_BUFFER_MS,
    FEED_PREVIEW_PLAYBACK_BUFFER_MS,
    FEED_PREVIEW_PLAYBACK_BUFFER_MS,
    FEED_PREVIEW_REBUFFER_MS,
    FEED_PREVIEW_REBUFFER_MS,
    FEED_PREVIEW_TARGET_BUFFER_BYTES,
    true,
    true,
    0,
    false,
    emptyMap(),
) {
    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        val loading = super.shouldContinueLoading(parameters)
        return (parameters.playWhenReady && loading) || !shouldStartPlayback(parameters)
    }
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
    private val rateLimited: (url: String) -> Boolean = { false },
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
    private val hostConnections = VideoHostConnections()
    private val videoClient = videoHttpClient(httpClient, hostConnections.listener)
    private val warmer = VideoConnectionWarmer(videoClient)
    private val speculative = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefetchedVideos = RecentKeys(PREFETCHED_VIDEOS_REMEMBERED)
    private val feedLoad = FeedPlaybackLoad()
    internal val cache = SimpleCache(
        File(appContext.cacheDir, VIDEO_PLAYBACK_CACHE_DIRECTORY),
        LeastRecentlyUsedCacheEvictor(VIDEO_PLAYBACK_CACHE_MAX_BYTES),
        VideoCacheDatabaseProvider(appContext),
    )
    internal val transfers = VideoTransfers(
        speculative, appContext::allowsVideoPrefetch, appContext.mediaNetworkMeteredChanges(), runTransfer = ::runTransfer,
    )
    private val sharedFactories = SharedVideoFactories(
        http = AbandoningHttpDataSourceFactory(videoClient),
        local = DefaultDataSource.Factory(appContext),
        cache = cache,
    )
    init {
        FeedVideoLookahead(transfers, MediaAdmission.shared, feedLoad.idle)
    }

    fun isRateLimited(url: String): Boolean = rateLimited(url)

    internal fun onViewerStreamAcquired() {
        transfers.viewer(playing = true)
        if (feedPlayers.isInitialized()) feedPlayers.value.stopForViewer()
    }

    internal fun onViewerStreamReleased(activeCount: Int) = transfers.viewer(playing = activeCount > 0)
    fun viewerCovering(covered: Boolean) = transfers.viewer(route = covered)
    fun feedWindow() = FeedVideoWindow(transfers)
    fun captureFeedPress() = transfers.press()
    internal fun nudgeIdleFeedChunks(owner: Any) = transfers.nudge(owner)

    fun prefetchFirstScreen(requests: List<VideoPlaybackRequest>) = transfers.predict(requests)
    fun stopStartupFeedPrefetch() = transfers.stopStartup()

    internal fun prefetchFirstScreen(requests: List<VideoPlaybackRequest>, maxBytes: Long) = transfers.predict(requests, maxBytes)
    internal fun isEarlyHeadAdopted(request: VideoPlaybackRequest) = transfers.isAdopted(request.transferKey)
    internal fun activeEarlySpeculativeCount() = transfers.activeSpeculativeCount()
    internal fun activeIdleDrainCount() = transfers.drainingSessionCount()

    fun bind(
        request: VideoPlaybackRequest,
        boundedLocks: Boolean = false,
        transfers: MediaStartListener.Transfers? = null,
        idleDrainOwner: Any? = null,
        viewerLease: VideoPlayerLease? = null,
        isCardRetry: Boolean = false,
    ): BoundVideoPlaybackRequest {
        val cacheKey = if (request.usesSharedCache()) videoCacheKey(request.location, request.headers) else null
        val playbackSources = playbackDataSourceFactory(request, boundedLocks, idleDrainOwner, viewerLease, isCardRetry)
        val dataSourceFactory = transfers?.let { listener ->
            DataSource.Factory {
                SniffingDataSource(playbackSources.createDataSource(), listener::capturingResponse, listener::delivery, listener::noteResponse)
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
            mediaSourceFactory = StreamMediaSourceFactory(
                dataSourceFactory = dataSourceFactory,
                audio = separateAudio,
                subtitles = request.subtitles.filter { it.url.isNotBlank() },
                continueLoadingCheckIntervalBytes = FEED_LOAD_CHECK_INTERVAL_BYTES.takeIf { boundedLocks },
                subtitleDelay = viewerLease?.player?.delayedTextRenderer()?.clock,
            ),
            mediaItem = mediaItem,
        )
    }

    internal fun playbackDataSourceFactory(
        request: VideoPlaybackRequest,
        boundedLocks: Boolean = false,
        idleDrainOwner: Any? = null,
        viewerLease: VideoPlayerLease? = null,
        isCardRetry: Boolean = false,
    ): DataSource.Factory {
        val client = if (isCardRetry) videoClient.withoutRateLimitRecording() else videoClient
        val key = request.transferKey
        if (!request.usesSharedCache()) {
            val sources = localOrHttp(request.headers, AbandoningHttpDataSourceFactory(client))
            val uri = videoLocationToUri(request.location)
            return DataSource.Factory { PlaybackClaim(transfers, key, viewerLease).wrap(sources.createDataSource(), uri) }
        }
        val fallback = AbandoningHttpDataSourceFactory { call ->
            client.newCall(call.newBuilder().progressiveHeaders().build())
        }
        val http = if (boundedLocks) IdleCompletingHttpDataSourceFactory(client, transfers, owner = idleDrainOwner)
        else VideoChunkSource.Factory { ProgressiveVideoHttp(client) }
        return requestScopedHttp(request.headers, DataSource.Factory {
            val claim = PlaybackClaim(transfers, key, viewerLease)
            val playback = videoCacheDataSourceFactory(
                cache, VideoChunkSource.Factory { AdoptingHttpDataSource(claim, http.createDataSource()) },
                lockChunkBytes = FEED_MAX_CACHE_CHUNK_BYTES.takeIf { boundedLocks },
                initialLockChunkBytes = FEED_INITIAL_CACHE_CHUNK_BYTES.takeIf { boundedLocks },
            )
            claim.wrap(OpenFallbackDataSource(playback.createDataSource(), fallback))
        })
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

    suspend fun warmViewerConnection(request: VideoPlaybackRequest) {
        transfers.fetch(request, VideoDemand.VIEWER_WARM, 1L, waitForWriters = true)
    }

    suspend fun prefetch(
        request: VideoPlaybackRequest,
        maxBytes: Long = VIEWER_VIDEO_PREFETCH_BYTES,
        waitForWriters: Boolean = true,
    ): ViewerPrefetchResult = if (request.usesSharedCache()) {
        transfers.fetch(request, VideoDemand.VIEWER, maxBytes, waitForWriters)
    } else {
        ViewerPrefetchResult(ViewerPrefetchOutcome.SKIPPED)
    }

    private suspend fun runTransfer(work: VideoTransfers.Transfer): ViewerPrefetchResult {
        val request = work.request
        val key = work.key
        if (!request.usesSharedCache() || work.reason.warmOnly) {
            val ready = (request.usesSharedCache() && cache.isFullyCached(key)) ||
                warmer.warm(request.location, request.headers, work, rateLimited = work.reason != VideoDemand.NEXT_ROW_WARM)
            return ViewerPrefetchResult(if (ready) ViewerPrefetchOutcome.WARMED else ViewerPrefetchOutcome.SKIPPED)
        }
        val spec = DataSpec.Builder()
            .setUri(videoLocationToUri(request.location)).setKey(key).setLength(work.bytes)
            .setHttpRequestHeaders(request.headers).setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION).build()
        val headRead = readHead(work, spec)
        val tailRead = if (headRead == CacheRead.READ && work.job.isActive) readMovieTail(work, spec) else null
        val bytes = cache.getCachedBytes(key, 0L, work.bytes)
        val complete = headRead != CacheRead.YIELDED && tailRead != CacheRead.YIELDED
        return if (bytes > 0L) ViewerPrefetchResult(ViewerPrefetchOutcome.WARMED, bytes, complete = complete)
        else ViewerPrefetchResult(ViewerPrefetchOutcome.FAILED)
    }

    private suspend fun readHead(work: VideoTransfers.Transfer, spec: DataSpec): CacheRead {
        work.head?.let { head ->
            return if (head.fetchAndCommit(videoClient, cache, prefetchedVideos::add, hostConnections)) CacheRead.READ else CacheRead.SKIPPED
        }
        val cached = cache.getCachedLength(work.key, 0L, work.bytes).coerceAtLeast(0L)
        val ignored = cached > 0L && cache.getContentMetadata(work.key).get(RANGES_IGNORED_METADATA, 0L) != 0L
        return if (cached == work.bytes || ignored) CacheRead.READ else readThroughCache(work, spec.subrange(cached))
    }

    private fun readMovieTail(work: VideoTransfers.Transfer, spec: DataSpec): CacheRead? {
        val tail = cachedTrailingMovieSpan(cache, work.key) ?: return null
        val tailSpec = spec.buildUpon().setCustomData(MovieTail).setPosition(tail.first).setLength(tail.last - tail.first + 1).build()
        return runCatchingPreservingCancellation { readThroughCache(work, tailSpec) }.getOrNull()
    }

    private fun readThroughCache(work: VideoTransfers.Transfer, spec: DataSpec): CacheRead {
        if (!work.job.isActive) return CacheRead.SKIPPED
        val source = videoCacheDataSourceFactory(
            cache, VideoChunkSource.Factory { ProgressiveVideoHttp(videoClient, speculative = true, transfer = work) },
            blockOnCache = true, lockChunkBytes = VIDEO_CACHE_CHUNK_BYTES, yieldToWriters = !work.wait,
        ).createDataSource()
        source.addTransferListener(NetworkBytes { prefetchedVideos.add(work.key) })
        return try {
            readThrough(source, spec)
            CacheRead.READ
        } catch (_: RangeHeldByAnotherWriter) {
            CacheRead.YIELDED
        } catch (_: UnusableVideoHead) {
            CacheRead.SKIPPED
        }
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
        withCancellableCalls { calls ->
            val client = videoClient.newBuilder().addNetworkInterceptor(budget.interceptor).build()
            val source = CacheDataSource.Factory()
                .setCache(sharedFactories.cache)
                .setUpstreamDataSourceFactory(requestScopedHttp(headers, AbandoningHttpDataSourceFactory(calls.over(client))))
                .setCacheWriteDataSinkFactory(null)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .createDataSource()
            sampleVideoFrames(source, uri, videoCacheKey(location, headers), count, sizePx, job)
        }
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

    internal fun dataSourceFactory(headers: Map<String, String>, calls: CancellableCalls? = null): DataSource.Factory {
        val http = calls?.let { AbandoningHttpDataSourceFactory(it.over(videoClient)) } ?: sharedFactories.http
        return localOrHttp(headers, http)
    }

    private fun localOrHttp(headers: Map<String, String>, http: DataSource.Factory): DataSource.Factory =
        DefaultDataSource.Factory(appContext, requestScopedHttp(headers, http))

    private fun requestScopedHttp(headers: Map<String, String>, http: DataSource.Factory = sharedFactories.http): DataSource.Factory {
        val immutableHeaders = headers.toMap()
        return ResolvingDataSource.Factory(http) { dataSpec -> dataSpec.withAdditionalHeaders(immutableHeaders) }
    }
}

internal fun readThrough(source: DataSource, spec: DataSpec) {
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

internal fun videoCacheDataSourceFactory(
    cache: Cache,
    upstream: VideoChunkSource.Factory,
    blockOnCache: Boolean = false,
    lockChunkBytes: Long? = null,
    initialLockChunkBytes: Long? = lockChunkBytes,
    yieldToWriters: Boolean = false,
): CacheDataSource.Factory = CacheDataSource.Factory()
    .setCache(
        (lockChunkBytes?.let { BoundedLockCache(cache, it, initialLockChunkBytes ?: it) } ?: cache)
            .let { locks -> if (yieldToWriters) YieldingCache(locks) else locks }
            .let { locks -> DeclaredLengthCache(locks) },
    )
    .setUpstreamDataSourceFactory { RangeRecordingDataSource(upstream.createDataSource(), cache) }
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

data class BoundVideoPlaybackRequest(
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

suspend fun Context.warmVideoConnection(request: VideoPlaybackRequest) {
    (applicationContext as? VideoPlaybackInfrastructureOwner)?.videoPlaybackInfrastructure?.warmViewerConnection(request)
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

private enum class CacheRead { READ, YIELDED, SKIPPED }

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
