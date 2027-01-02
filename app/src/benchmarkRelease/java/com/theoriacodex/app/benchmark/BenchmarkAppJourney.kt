package com.theoriacodex.app.benchmark

import android.content.Context
import android.os.FileObserver
import android.os.Trace
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import com.theoriacodex.app.R
import com.theoriacodex.app.appshell.AppShellViewModel
import com.theoriacodex.app.appshell.ViewerSessionRetentionViewModel
import com.theoriacodex.app.codex.profileScopedCodexId
import com.theoriacodex.app.di.TheoriaAppContainer
import com.theoriacodex.app.fixtures.AgedStatistics
import com.theoriacodex.app.fixtures.JourneyAppContainer
import com.theoriacodex.app.fixtures.JourneyNoNetworkHttpClient
import com.theoriacodex.app.fixtures.series.FixtureSeries
import com.theoriacodex.app.media.MediaDurationState
import com.theoriacodex.app.media.mediaDurationKey
import com.theoriacodex.app.network.AppHttpClients
import com.theoriacodex.app.search.LAST_ACTIVE_QUERY_KEY
import com.theoriacodex.app.search.state.modeKey
import com.theoriacodex.app.ui.TheoriaAppContent
import com.theoriacodex.app.viewer.PixivUgoiraClient
import com.theoriacodex.app.viewer.TextResponse
import com.theoriacodex.app.viewer.videoPlaybackInfrastructure
import com.theoriacodex.data.repository.DATASTORE_STATISTICS_FILE_NAME
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PIXIV_UGOIRA_MIME
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.credentials.PixivAuthTokens
import com.theoriacodex.sources.http.SourceByteRange
import com.theoriacodex.sources.http.SourceByteResponse
import com.theoriacodex.sources.http.SourceHttpClient
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

internal class BenchmarkAppJourney private constructor(
    private val fixture: JourneyAppContainer,
    val container: TheoriaAppContainer,
    val posts: List<Post>,
    val transport: BenchmarkByteTransport,
    private val storage: File,
    val watched: Flow<Long>,
    private val statisticsWrites: FileObserver,
) : AutoCloseable {
    val sessionId = storage.name

    override fun close() {
        statisticsWrites.stopWatching()
        fixture.close()
        storage.deleteRecursively()
    }

    companion object {
        suspend fun create(
            context: Context,
            scope: CoroutineScope,
            agedStatistics: Boolean = false,
            withSeries: Boolean = false,
        ): BenchmarkAppJourney = withContext(Dispatchers.IO) {
            val storage = File(context.cacheDir, "benchmark-journey-${System.nanoTime()}").apply { mkdirs() }
            if (agedStatistics) AgedStatistics.write(storage)
            val mediaUri = "android.resource://${context.packageName}/${R.raw.benchmark_motion}"
            val motion = context.resources.openRawResource(R.raw.benchmark_motion).use { it.readBytes() }
            val transport = BenchmarkByteTransport(mediaUri, motion)
            val posts = journeyPosts(context, agedStatistics)
            val episodeVideo = if (withSeries) storage.resolve("series-episode.mp4").apply { writeBytes(motion) } else null
            val fixture = JourneyAppContainer(context, storage, mapOf(SourceKey.PIXIV to posts), scope,
                pageSize = 12, httpClient = transport, realWriteTimers = true, episodeVideo = episodeVideo)
            fixture.awaitReady()
            fixture.series?.repository?.setReadingMode(FixtureSeries.manga.id, GalleryReadingMode.VERTICAL)
            fixture.sources.accounts.savePixivTokens(PixivAuthTokens("offline-fixture", "offline-fixture", Long.MAX_VALUE))
            val ugoira = PixivUgoiraClient(
                fixture.sources.accounts, JourneyNoNetworkHttpClient, archiveDirectory = storage.resolve("ugoira"),
                metadataFetcher = { _, _ -> TextResponse(200,
                    """{"ugoira_metadata":{"zip_urls":{"medium":"https://fixture.invalid/ugoira.zip"},"frames":[{"file":"0.png","delay":120},{"file":"1.png","delay":120}]}}""") },
                downloadClient = fixedResponseClient { context.resources.openRawResource(R.raw.benchmark_ugoira).use { it.readBytes() } },
            )
            val container = object : TheoriaAppContainer by fixture {
                override val sources = fixture.sources.copy(pixivUgoiraClient = ugoira)
            }
            val settings = fixture.settings.observeSettings().first()
            val profile = settings.recommendationProfiles.first { it.profileId == settings.activeProfileId }
            fixture.workflows.likesCodexSync.toggle(profile, posts.first(), listOf("benchmark"))
            val codexId = profileScopedCodexId(profile.profileId, "benchmark")
            fixture.content.ensureCodex(codexId, BENCHMARK_COLLECTION_NAME)
            fixture.content.addItems(codexId, posts.map(::codexCopy))
            posts.asReversed().forEach { post ->
                fixture.data.recentsRepository.recordWatchedPost(post, ViewerStreamSource.SEARCH, "benchmark")
            }
            val query = Query(QueryMode.Source(SourceKey.PIXIV), emptyList<String>(), emptyList(), SortMode.NEWEST, null)
            fixture.data.queryRepository.upsertAppliedQuery(modeKey(query.mode), query)
            fixture.data.queryRepository.upsertAppliedQuery(LAST_ACTIVE_QUERY_KEY, query)
            val statistics = fixture.data.statisticsRepository.observeAllProfiles()
                .map { it[profile.profileId]?.lifetime?.activity?.watchedPostCount ?: 0L }
            val alreadyWatched = statistics.first()
            val statisticsWrites = statisticsWriteTrace(storage).apply { startWatching() }
            BenchmarkAppJourney(fixture, container, posts, transport, storage, statistics.map { it - alreadyWatched }, statisticsWrites)
        }
    }
}

@Composable
internal fun BenchmarkAppJourneyContent(
    journey: BenchmarkAppJourney,
    context: Context,
    viewer: ViewerSessionRetentionViewModel,
    shell: AppShellViewModel,
    durationEnabled: Boolean,
) {
    val states by journey.container.features.mediaDurationCoordinator.states.collectAsState()
    val keys = remember(journey) { journey.posts.map(::mediaDurationKey) }
    val settled = keys.count { key -> states[key].let { it is MediaDurationState.Known || it is MediaDurationState.Unsupported } }
    var requested by remember(journey) { mutableStateOf(false) }
    LaunchedEffect(journey, durationEnabled) {
        if (durationEnabled) {
            BenchmarkDurationStartSignal.generation.collect { generation ->
                if (generation > 0 && !requested) {
                    requested = true
                    Trace.beginAsyncSection(TRACE_JOURNEY_DURATION_BATCH, 1)
                    journey.container.data.settingsRepository.updateSettings { it.copy(contentFilters = it.contentFilters.copy(resolveUnknownAnimatedDurations = true)) }
                }
            }
        }
    }
    LaunchedEffect(settled, requested) {
        if (requested && settled == keys.size) {
            Trace.endAsyncSection(TRACE_JOURNEY_DURATION_BATCH, 1)
        }
    }
    val pool = remember(context) { context.videoPlaybackInfrastructure().feedPreviewPlayerPool }
    var activePlayers by remember { mutableStateOf(0) }
    LaunchedEffect(pool) {
        while (true) {
            activePlayers = pool.activePlayerCount()
            delay(200)
        }
    }
    val watched by journey.watched.collectAsState(0L)
    val status = "Journey v2 id=${journey.sessionId} settled=$settled/${keys.size} ranges=${journey.transport.requests.get()} " +
        "bytes=${journey.transport.bytes.get()} cancelled=${journey.transport.cancelled.get()} watched=$watched active=$activePlayers"
    Box(Modifier.fillMaxSize().semantics {
        testTagsAsResourceId = true
        contentDescription = status
    }.testTag(BENCHMARK_JOURNEY_STATUS)) {
        TheoriaAppContent(journey.container, viewer, shell)
    }
}

internal class BenchmarkByteTransport(
    private val mediaUri: String,
    private val media: ByteArray,
) : SourceHttpClient by JourneyNoNetworkHttpClient {
    val requests = AtomicInteger()
    val cancelled = AtomicInteger()
    val bytes = AtomicLong()

    override suspend fun getBytes(
        url: String,
        query: Map<String, String>,
        headers: Map<String, String>,
        range: SourceByteRange?,
        maxBodyBytes: Int,
    ): SourceByteResponse {
        require(url == mediaUri) { "Only the bundled duration fixture can be requested" }
        requireNotNull(range)
        require(maxBodyBytes <= 256 * 1024)
        requests.incrementAndGet()
        Trace.beginSection("TheoriaFixtureByteRange")
        Trace.endSection()
        var completed = false
        try {
            delay(250)
            val start = range.startInclusive.toInt()
            val end = minOf(range.endInclusive + 1, media.size.toLong()).toInt()
            require(start in 0 until end && end - start <= maxBodyBytes)
            val body = media.copyOfRange(start, end)
            val responseBytes = bytes.addAndGet(body.size.toLong())
            Trace.setCounter("TheoriaFixtureResponseBytes", responseBytes)
            completed = true
            return SourceByteResponse(206, body, mapOf("Content-Range" to listOf("bytes $start-${end - 1}/${media.size}")))
        } finally {
            if (!completed) cancelled.incrementAndGet()
        }
    }
}

private fun statisticsWriteTrace(directory: File) = object : FileObserver(directory, MOVED_TO) {
    override fun onEvent(event: Int, path: String?) {
        if (path != DATASTORE_STATISTICS_FILE_NAME) return
        Trace.beginSection("TheoriaStatisticsWrite")
        Trace.endSection()
    }
}

private fun journeyPosts(context: Context, agedStatistics: Boolean): List<Post> {
    val agedTags = if (agedStatistics) AgedStatistics.postTags(JOURNEY_POSTS) else null
    return List(JOURNEY_POSTS) { index ->
        val kind = if (agedStatistics) "video" else listOf("video", "gif", "webp", "ugoira")[index % 4]
        val tags = agedTags?.get(index) ?: listOf("benchmark")
        val resource = when (kind) {
            "video" -> R.raw.benchmark_motion
            "gif" -> R.raw.benchmark_two_frame_gif
            "webp" -> R.raw.benchmark_two_frame_webp
            else -> R.raw.benchmark_ugoira
        }
        val mime = when (kind) {
            "video" -> "video/mp4"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            else -> PIXIV_UGOIRA_MIME
        }
        val media = ImageRef("android.resource://${context.packageName}/$resource", null, mime, isAnimated = true)
        Post(
            id = PostId(SourceKey.PIXIV, "benchmark_${kind}_$index"),
            preview = if (kind == "video" || kind == "ugoira") ImageRef(null, null, "image/jpeg") else media,
            full = media, media = listOf(media), pageUrl = null, width = 640, height = 360,
            canonicalTags = tags, rawTags = tags, authorName = "Benchmark creator",
            createdAtEpochMs = index.toLong(), title = "Benchmark $kind ${index + 1}", mediaCount = 1,
            creatorProfile = CreatorProfile(SourceKey.PIXIV, "Benchmark creator", profileId = "benchmark-creator", uploadsQuery = "benchmark"),
        )
    }
}

private fun codexCopy(post: Post): Post =
    post.copy(id = post.id.copy(sourcePostId = "${post.id.sourcePostId}_codex"), durationMs = BENCHMARK_MEDIA_DURATION_MS)

private const val JOURNEY_POSTS = 24

internal const val BENCHMARK_JOURNEY_STATUS = "benchmark_journey_status"
internal const val BENCHMARK_COLLECTION_NAME = "Benchmark collection"
internal const val TRACE_JOURNEY_DURATION_BATCH = "TheoriaJourneyDurationBatch"

private fun fixedResponseClient(bytes: () -> ByteArray): OkHttpClient = AppHttpClients(CookieJar.NO_COOKIES).shared.newBuilder().addInterceptor { chain ->
    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        .body(bytes().toResponseBody("application/zip".toMediaType())).build()
}.build()
