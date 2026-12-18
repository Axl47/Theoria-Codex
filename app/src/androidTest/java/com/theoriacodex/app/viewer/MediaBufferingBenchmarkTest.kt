package com.theoriacodex.app.viewer

import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil.imageLoader
import com.theoriacodex.app.media.isMediaNetworkMetered
import com.theoriacodex.app.diagnostics.MediaDebugRef
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimings
import com.theoriacodex.app.diagnostics.mediaDebugRef
import com.theoriacodex.app.diagnostics.noteMediaDemand
import com.theoriacodex.app.search.FEED_PLAYER_RELEASE_GRACE_MS
import com.theoriacodex.app.source.requestHeaders
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoQuality
import com.theoriacodex.domain.model.ViewerPlaybackMode
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaBufferingBenchmarkTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val nonce = UUID.randomUUID().toString().take(8)
    private val headers = SourceKey.GELBOORU.requestHeaders()
    private lateinit var server: BenchMediaServer

    @Before
    fun startServer() {
        assumeTrue("Pass -e mediaBench true to run the media benchmark", arguments.getString("mediaBench") == "true")
        check(context.packageName == "com.theoriacodex.debug")
        val media = File(context.cacheDir, "media-bench")
        check(File(media, "long_1.mp4").isFile) { "Push the benchmark media with scripts/media_bench_device.py" }
        server = BenchMediaServer.fromArguments(media, arguments)
    }

    @After
    fun stopServer() {
        if (::server.isInitialized) server.close()
    }

    @Test
    fun feedToViewer() = runBlocking {
        val clips = (1..FEED_CARDS).map { url("clip_$it.mp4") }
        val infrastructure = context.videoPlaybackInfrastructure()
        warmUpVideo()
        resetServer()
        val surfaces = List(FEED_CARDS + 1) { BenchSurface() }
        val window = infrastructure.feedWindow().apply { show() }
        val feed = onMain {
            clips.mapIndexed { index, clip ->
                val lease = infrastructure.feedPreviewPlayerPool.acquire(clip, headers)
                PlayerProbe(lease.player, surfaces[index].surface).also { probe ->
                    probe.attach()
                    lease.player.playWhenReady = true
                } to lease
            }
        }
        val feedFirstFrames = feed.map { (probe, _) -> probe.awaitFirstFrame() }
        delay(FEED_WATCH_MS)

        val atOpen = serverStats()
        val viewer = onMain {
            feed.forEach { (probe, _) -> probe.player.playWhenReady = false }
            val lease = infrastructure.viewerVideoPlayerPool.acquire(VideoPlaybackRequest(clips.first(), headers))
            PlayerProbe(lease.player, surfaces.last().surface).also { probe ->
                probe.attach()
                lease.player.playWhenReady = true
            } to lease
        }
        delay(FEED_PLAYER_RELEASE_GRACE_MS)
        val feedAtRecycle = onMain {
            feed.map { (probe, lease) ->
                val state = JSONObject()
                    .put("bufferedMs", probe.player.totalBufferedDuration)
                    .put("loading", probe.player.isLoading)
                probe.detach()
                infrastructure.feedPreviewPlayerPool.recycle(lease, retainBinding = true)
                state
            }
        }
        val (probe, lease) = viewer
        val viewerFirstFrame = probe.awaitFirstFrame()
        val viewerPlaying = probe.awaitPlaying()
        delay(CLIP_WATCH_MS)
        val end = serverStats()
        val feedAtEnd = onMain {
            feed.map { (feedProbe, _) ->
                JSONObject().put("state", feedProbe.player.playbackState).put("loading", feedProbe.player.isLoading)
                    .put("bufferedMs", feedProbe.player.totalBufferedDuration)
            }
        }
        onMain {
            probe.detach()
            infrastructure.viewerVideoPlayerPool.recycle(lease)
        }
        val cached = clips.map { infrastructure.cachedBytes(it, headers) }
        val returned = returnToFeed(clips, surfaces)
        window.hide()
        surfaces.forEach(BenchSurface::close)
        val clip = end.path("/clip_1.mp4")
        val otherClipsAfterOpen = (2..FEED_CARDS).sumOf { index ->
            end.path("/clip_$index.mp4").optLong("bytes") - atOpen.path("/clip_$index.mp4").optLong("bytes")
        }
        clips.forEach { infrastructure.removeCached(it, headers) }
        report(
            "feedToViewer",
            JSONObject()
                .put("feed_preview_ttff_ms", median(feedFirstFrames))
                .put("viewer_ttff_from_feed_ms", viewerFirstFrame)
                .put("viewer_time_to_playing_from_feed_ms", viewerPlaying)
                .put("viewer_rebuffer_count", probe.rebufferCount)
                .put("viewer_rebuffer_ms", probe.rebufferMs)
                .put("clip_bytes_per_view_mb", megabytes(clip.optLong("bytes")))
                .put("clip_duplicate_mb", megabytes(clip.optLong("duplicateBytes")))
                .put("clip_requests", clip.optInt("requests"))
                .put("feed_bytes_after_viewer_open_mb", megabytes(otherClipsAfterOpen))
                .put("feed_return_all_playing_ms", returned.first)
                .put("feed_resume_after_short_viewer_ms", returned.second)
                .put("server", end.json)
                .put(
                    "diagnostics",
                    JSONObject().put("feedAtRecycle", JSONArray(feedAtRecycle)).put("feedAtEnd", JSONArray(feedAtEnd))
                        .put("cachedBytes", JSONArray(cached)),
                ),
        )
    }

    @Test
    fun viewerHttpSeek() = runBlocking {
        warmUpVideo()
        val infrastructure = context.videoPlaybackInfrastructure()
        val metrics = JSONObject()
        val diagnostics = JSONObject()
        val root = File(context.cacheDir, "media-bench")
        for (host in listOf(VideoHost.IGNORED, VideoHost.SHIFTED)) {
            server.close()
            server = BenchMediaServer.fromArguments(root, arguments, videoHost = host)
            val location = url("long_1.mp4")
            val key = host.name.lowercase()
            BenchSurface().use { surface ->
                val (probe, lease) = onMain { viewerProbe(location, surface, play = true) }
                try {
                    probe.awaitFirstFrame()
                    probe.awaitPlaying()
                    val started = SystemClock.elapsedRealtime()
                    val ms = withTimeoutOrNull(PLAYER_TIMEOUT_MS) { probe.seekAndAwaitPlaying(HTTP_SEEK_MS) }
                    val responses = server.timeline("/long_1.mp4", started)
                    delay(500)
                    val playing = onMain { probe.player.isPlaying && probe.player.currentPosition >= HTTP_SEEK_MS + 250 }
                    metrics.put("viewer_http_${key}_seek_ms", ms ?: -1)
                    metrics.put("viewer_http_${key}_playing", if (playing) 1 else 0)
                    diagnostics.put(key, JSONObject().put("responses", responses).put("affected", server.affectedCards))
                } finally {
                    onMain {
                        probe.detach()
                        infrastructure.viewerVideoPlayerPool.recycle(lease)
                    }
                    infrastructure.removeCached(location, headers)
                }
            }
        }
        report("viewerHttpSeek", metrics.put("diagnostics", diagnostics))
    }

    @Test
    fun viewerSeekAndScrub() = runBlocking {
        val video = url("long_1.mp4")
        val infrastructure = context.videoPlaybackInfrastructure()
        warmUpVideo()
        resetServer()
        val surface = BenchSurface()
        val (probe, lease) = onMain {
            val lease = infrastructure.viewerVideoPlayerPool.acquire(VideoPlaybackRequest(video, headers))
            PlayerProbe(lease.player, surface.surface).also { probe ->
                probe.attach()
                lease.player.playWhenReady = true
            } to lease
        }
        val firstFrame = probe.awaitFirstFrame()
        val coldPlaying = probe.awaitPlaying()
        delay(SEEK_SETTLE_MS)
        val duration = onMain { probe.player.duration }
        val seeks = SEEK_FRACTIONS.map { fraction ->
            probe.seekAndAwaitReady((duration * fraction).toLong()).also { delay(SEEK_SETTLE_MS) }
        }

        val beforeScrub = serverStats()
        val scrubStartedAt = SystemClock.elapsedRealtime()
        val density = context.resources.displayMetrics.density
        val frameSize = viewerScrubFrameSize(16f / 9f)
        val previews = onMain {
            ViewerScrubPreviews(
                context, probe.player, VideoPlaybackRequest(video, headers),
                (frameSize.width.value * density).roundToInt() and 1.inv(),
                (frameSize.height.value * density).roundToInt() and 1.inv(),
            )
        }
        val frameLog = PreviewFrameLog(File(context.cacheDir, "media-bench-preview.png"))
        var afterScrub: ServerStats? = null
        var release: TimedSeek? = null
        val firstDrag = previews.drag(SCRUB_FRACTIONS.map { (duration * it).toLong() }, frameLog) { target ->
            afterScrub = serverStats()
            release = probe.startSeek { previews.seekReleased(target) }
        }
        val scrubFrames = firstDrag.map(DragFrame::elapsedMs)
        val releaseSeek = probe.awaitReady(checkNotNull(release))
        val releasedAt = checkNotNull(release).startedAt - scrubStartedAt
        val releaseLanding = onMain { probe.seekReadyPositionMs }
        delay(SEEK_SETTLE_MS)
        val secondDrag = previews.drag(listOf((duration * SECOND_DRAG_FRACTION).toLong()), frameLog)
        frameLog.saveLatest()
        delay(SEEK_SETTLE_MS)
        var coldRelease: TimedSeek? = null
        val thirdDrag = previews.drag(listOf((duration * COLD_RELEASE_FRACTION).toLong()), frameLog) { target ->
            coldRelease = probe.startSeek { previews.seekReleased(target) }
        }
        val coldReleaseSeek = probe.awaitReady(checkNotNull(coldRelease))
        val coldLanding = onMain { probe.seekReadyPositionMs }
        delay(SEEK_SETTLE_MS)
        val dragEvents = JSONArray(
            (firstDrag + secondDrag + thirdDrag).map { "${it.movedAt - scrubStartedAt}->${it.publishedAt - scrubStartedAt}" },
        )
        val scrubTimeline = server.timeline("/long_1.mp4", scrubStartedAt)
        val seekTimeline = server.timeline("/long_1.mp4", probe.attachedAt)
        val (seekEvents, stalls) = onMain { JSONArray(probe.seekEvents.map(::JSONArray)) to (probe.rebufferCount to probe.rebufferMs) }
        val stallLog = onMain { JSONArray(probe.stalls) }
        val end = serverStats()
        onMain {
            previews.close()
            probe.detach()
            infrastructure.viewerVideoPlayerPool.recycle(lease)
        }
        surface.close()
        infrastructure.removeCached(video, headers)
        val path = end.path("/long_1.mp4")
        report(
            "viewerSeekAndScrub",
            JSONObject()
                .put("viewer_ttff_cold_ms", firstFrame)
                .put("viewer_time_to_playing_cold_ms", coldPlaying)
                .put("seek_to_resume_ms", median(seeks))
                .put("seek_to_resume_max_ms", seeks.max())
                .put("seeks_ms", JSONArray(seeks))
                .put("seek_rebuffer_count", stalls.first)
                .put("seek_rebuffer_ms", stalls.second)
                .put("scrub_first_frame_ms", scrubFrames.first())
                .put("scrub_frame_ms", median(scrubFrames))
                .put("scrub_frames_ms", JSONArray(scrubFrames))
                .put(
                    "scrub_bytes_mb",
                    megabytes(checkNotNull(afterScrub).path("/long_1.mp4").optLong("bytes") - beforeScrub.path("/long_1.mp4").optLong("bytes")),
                )
                .put("seek_after_scrub_ms", releaseSeek)
                .put("scrub_second_drag_first_frame_ms", secondDrag.first().elapsedMs)
                .put("seek_after_cold_scrub_ms", coldReleaseSeek)
                .put("long_bytes_mb", megabytes(path.optLong("bytes")))
                .put("long_duplicate_mb", megabytes(path.optLong("duplicateBytes")))
                .put("server", end.json)
                .put(
                    "diagnostics",
                    JSONObject().put("scrubTimeline", scrubTimeline).put("dragEvents", dragEvents).put("releasedAt", releasedAt)
                        .put("scrubStartedAt", scrubStartedAt - probe.attachedAt).put("stalls", stallLog)
                        .put("releaseTargetMs", (duration * SCRUB_FRACTIONS.last()).toLong()).put("releaseLandedMs", releaseLanding)
                        .put("coldReleaseTargetMs", (duration * COLD_RELEASE_FRACTION).toLong()).put("coldReleaseLandedMs", coldLanding)
                        .put("seekEvents", seekEvents).put("seekTimeline", seekTimeline).put("frames", JSONArray(frameLog.frames)),
                ),
        )
    }

    @Test
    fun viewerInstantDrag() = runBlocking {
        val video = url("long_1.mp4")
        warmUpVideo()
        resetServer()
        val surface = BenchSurface()
        val frames = FrameTimes()
        val (probe, lease) = onMain { viewerProbe(video, surface, play = true).also { (probe, _) -> frames.attach(probe.player) } }
        probe.awaitPlaying()
        val metrics = instantDrags(probe.player, frames) { serverStats().path("/long_1.mp4").optLong("bytes") }
        val end = serverStats()
        onMain {
            frames.detach(probe.player)
            probe.detach()
            context.videoPlaybackInfrastructure().viewerVideoPlayerPool.recycle(lease)
        }
        surface.close()
        context.videoPlaybackInfrastructure().removeCached(video, headers)
        report("viewerInstantDrag", metrics.put("server", end.json))
    }

    @Test
    fun viewerSwipe() = runBlocking {
        val videos = SWIPE_VIDEOS.map { name -> ImageRef(url(name), null, "video/mp4") }
        val post = Post(
            id = PostId(SourceKey.NHENTAI, "media-bench-swipe-$nonce"), preview = videos[1], full = videos[1],
            media = videos, pageUrl = null, width = 1920, height = 1080, canonicalTags = emptyList(),
            rawTags = emptyList(), authorName = null, createdAtEpochMs = 1L, mediaCount = videos.size,
        )
        val swipeHeaders = post.id.source.requestHeaders()
        val infrastructure = context.videoPlaybackInfrastructure()
        warmUpVideo()
        resetServer()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val viewer = ViewerViewModel(
            SavedStateHandle(),
            postResolver = { _, _ -> flowOf(null) },
            mediaPrefetcher = viewerMediaPrefetcher(context) { VideoQuality.AUTO },
            playbackModeProvider = { ViewerPlaybackMode.LOOP },
            scopeOverride = scope,
        )
        scope.launch { viewer.effects.collect { } }
        val surfaces = List(2) { BenchSurface() }
        val current = onMain {
            viewer.replaceSession(
                ViewerSession(
                    listOf(post), ViewerLaunchContext("media-bench", 0, ViewerStreamSource.SEARCH, 0),
                    initialMediaIndices = mapOf(post.id to 1),
                ),
            )
            viewer.queueAdjacentPrefetch()
            viewerProbe(requireNotNull(videos[1].url), surfaces[0], play = true, swipeHeaders)
        }
        current.first.awaitFirstFrame()
        onMain { viewer.markShown(1) }
        delay(arguments.getString("mediaBenchSwipeWatchMs")?.toLong() ?: SWIPE_WATCH_MS)

        val beforeSwipe = serverStats()
        val swipeStarted = SystemClock.elapsedRealtime()
        val target = onMain {
            viewer.onAction(viewerPrefetchAction(viewer.state.value.pages, viewer.state.value.currentMedia?.key,
                viewer.state.value.pages.first().media[2].key, metered = context.isMediaNetworkMetered()))
            viewerProbe(requireNotNull(videos[2].url), surfaces[1], play = false, swipeHeaders)
        }
        delay(SWIPE_SETTLE_MS)
        onMain {
            current.first.detach()
            infrastructure.viewerVideoPlayerPool.recycle(current.second)
            viewer.selectAndPrefetch(2)
            target.first.player.playWhenReady = true
        }
        val swipeFirstFrame = target.first.awaitFirstFrameAt() - swipeStarted
        val swipePlaying = target.first.awaitPlayingAt() - swipeStarted
        onMain { viewer.markShown(2) }
        delay(SWIPE_AFTER_MS)
        val end = serverStats()
        onMain {
            target.first.detach()
            infrastructure.viewerVideoPlayerPool.recycle(target.second)
        }
        scope.cancel()
        surfaces.forEach(BenchSurface::close)
        videos.forEach { infrastructure.removeCached(requireNotNull(it.url), swipeHeaders) }
        val bytes = SWIPE_VIDEOS.map { end.path("/$it").optLong("bytes") }
        report(
            "viewerSwipe",
            JSONObject()
                .put("swipe_ttff_ms", swipeFirstFrame)
                .put("swipe_time_to_playing_ms", swipePlaying)
                .put("swipe_rebuffer_count", target.first.rebufferCount)
                .put("swipe_target_bytes_before_mb", megabytes(beforeSwipe.path("/${SWIPE_VIDEOS[2]}").optLong("bytes")))
                .put("swipe_unvisited_neighbour_mb", megabytes(bytes[0]))
                .put("swipe_session_mb", megabytes(bytes.sum()))
                .put("server", end.json),
        )
    }

    @Test
    fun feedScroll() = feedScroll("feedScroll", "feed_scroll") { "clip_$it.mp4" }

    @Test
    fun feedScrollTrailingMoov() = feedScroll("feedScrollTrailingMoov", "feed_tail_scroll") { "tail/clip_$it.mp4" }

    private fun feedScroll(scenario: String, prefix: String, clipPath: (Int) -> String) = runBlocking {
        val clips = (1..FEED_SCROLL_CLIPS).map { url(clipPath(it)) }
        val ahead = FEED_LOOKAHEAD_ONLY.map { url(clipPath(it)) }
        val infrastructure = context.videoPlaybackInfrastructure()
        val feed = infrastructure.feedWindow()
        val lookahead = feed.takeIf { arguments.getString("mediaBenchFeedLookahead") != "false" }
        feed.show()
        fun window(cards: List<String>) = cards.map { VideoPlaybackRequest(it, headers) }
        warmUpVideo()
        resetServer()
        val startedAt = System.currentTimeMillis()
        val surfaces = List(FEED_SCROLL_CLIPS) { BenchSurface() }
        val openedAt = SystemClock.elapsedRealtime()
        val shown = onMain {
            (0 until FEED_CARDS).associateWith { feedCard(clips[it], surfaces[it]) }.toMutableMap()
                .also { lookahead?.adjacent(window(SCROLLED_ON.map(clips::get) + ahead)) }
        }
        val visibleFirstFrames = shown.values.map { it.first.awaitFirstFrameAt() - openedAt }
        shown.values.forEach { it.first.awaitPlaying() }
        delay(arguments.getString("mediaBenchFeedWatchMs")?.toLong() ?: FEED_SCROLL_WATCH_MS)

        val scrolledAt = SystemClock.elapsedRealtime()
        val atScroll = serverStats()
        val visibleRebuffers = onMain { shown.values.sumOf { it.first.rebufferCount } }
        onMain { SCROLLED_OFF.forEach { shown.getValue(it).first.player.playWhenReady = false } }
        delay(FEED_SCROLL_OFF_MS)
        val (enteredAt, entered) = onMain {
            lookahead?.adjacent(window(ahead))
            SCROLLED_OFF.forEach { index -> shown.remove(index)?.let { (probe, lease) -> returnFeedCard(probe, lease) } }
            val activeAt = SystemClock.elapsedRealtime()
            activeAt to SCROLLED_ON.associateWith { feedCard(clips[it], surfaces[it]) }.also(shown::putAll)
                .onEach { (_, card) -> card.second.player.noteMediaDemand(demandedAtMs = activeAt, debug = mediaDebugRef { ENTERED_CARD }) }
        }
        val enteredFramesAt = entered.values.map { it.first.awaitFirstFrameAt() }
        val enteredFirstFrames = enteredFramesAt.map { it - scrolledAt }
        val enteredActiveFirstFrames = enteredFramesAt.map { it - enteredAt }
        shown.values.forEach { it.first.awaitPlaying() }
        val allPlaying = SystemClock.elapsedRealtime() - scrolledAt
        delay(FEED_SCROLL_AWAY_MS)
        val away = serverStats()
        val scrolledPast = SCROLLED_OFF.sumOf { index ->
            val path = clips[index].toPath()
            away.path(path).optLong("bytes") - atScroll.path(path).optLong("bytes")
        }

        val backAt = SystemClock.elapsedRealtime()
        onMain { SCROLLED_ON.forEach { shown.getValue(it).first.player.playWhenReady = false } }
        delay(FEED_SCROLL_OFF_MS)
        val returned = onMain {
            SCROLLED_ON.forEach { index -> shown.remove(index)?.let { (probe, lease) -> returnFeedCard(probe, lease) } }
            SCROLLED_OFF.associateWith { feedCard(clips[it], surfaces[it]) }.also(shown::putAll)
        }
        returned.values.forEach { it.first.awaitPlaying() }
        val backPlaying = SystemClock.elapsedRealtime() - backAt
        withTimeoutOrNull(PLAYER_TIMEOUT_MS) { while (!onMain { shown.values.all { it.first.player.isPlaying } }) delay(AUTOPLAY_POLL_MS) }
            ?: error("Every visible card must autoplay")
        feed.hide()
        onMain {
            shown.values.forEach { (probe, lease) -> returnFeedCard(probe, lease) }
            infrastructure.feedPreviewPlayerPool.stopForViewer()
        }
        delay(FEED_SCROLL_OFF_MS)
        val starts = MediaTimings.log.snapshot().filter { it.atEpochMs >= startedAt && it.event.surface == MediaSurface.FEED }
        val enteredStarts = starts.filter { it.debug == ENTERED_CARD }.map { it.event }
        val end = serverStats()
        surfaces.forEach(BenchSurface::close)
        (clips + ahead).forEach { infrastructure.removeCached(it, headers) }
        report(
            scenario,
            JSONObject()
                .put("${prefix}_ttff_ms", median(enteredFirstFrames))
                .put("${prefix}_visible_ttff_ms", median(visibleFirstFrames))
                .put("${prefix}_all_playing_ms", allPlaying)
                .put("${prefix.replace("scroll", "scrolled")}_past_mb", megabytes(scrolledPast))
                .put("${prefix}_back_playing_ms", backPlaying)
                .put("${prefix}_connections", server.connectionCount())
                .put("diagnostics", server.timelines(openedAt).put("scroll", scrolledAt - openedAt).put("entry", enteredAt - openedAt))
                .put("${prefix}_session_mb", megabytes((clips + ahead).sumOf { end.path(it.toPath()).optLong("bytes") }))
                .put("${prefix}_entered_prefetch_starts", enteredStarts.count { it.path == MediaStartPath.PREFETCH })
                .put("${prefix}_entered_active_ttff_ms", median(enteredActiveFirstFrames))
                .put("${prefix}_entered_recorded_ttff_ms", enteredStarts.mapNotNull { it.firstFrameMs }.takeIf { it.isNotEmpty() }?.let(::median) ?: -1L)
                .put("${prefix}_entered_first_byte_ms", enteredStarts.mapNotNull { it.firstByteMs }.takeIf { it.isNotEmpty() }?.let(::median) ?: -1L)
                .put("${prefix}_entered_prefetched_mb", megabytes(SCROLLED_ON.sumOf { atScroll.path(clips[it].toPath()).optLong("bytes") }))
                .put("${prefix}_prefetch_unplayed_mb", megabytes(ahead.sumOf { end.path(it.toPath()).optLong("bytes") }))
                .put("${prefix}_visible_rebuffers", visibleRebuffers)
                .put("entered_paths", JSONArray(enteredStarts.map { it.path?.name }))
                .put("start_paths", JSONArray(starts.map { it.event.path?.name }))
                .put("server", end.json),
        )
    }

    @Test
    fun galleryPaging() = runBlocking {
        val pages = (1..GALLERY_PAGES).map { index -> ImageRef(url("gallery/page_%03d.jpg".format(index)), null, "image/jpeg") }
        val post = Post(
            id = PostId(SourceKey.NHENTAI, "media-bench-$nonce"), preview = pages.first(), full = pages.first(), media = pages,
            pageUrl = null, width = 1280, height = 1808, canonicalTags = emptyList(), rawTags = emptyList(),
            authorName = null, createdAtEpochMs = 1L, mediaCount = pages.size,
        )
        context.imageLoader.execute(
            buildViewerImageRequest(context, "${server.baseUrl}/gallery/page_080.jpg?warmup=$nonce", SourceKey.NHENTAI),
        )
        resetServer()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val viewer = ViewerViewModel(
            SavedStateHandle(),
            postResolver = { _, _ -> flowOf(null) },
            mediaPrefetcher = viewerMediaPrefetcher(context) { VideoQuality.AUTO },
            playbackModeProvider = { ViewerPlaybackMode.LOOP },
            scopeOverride = scope,
        )
        scope.launch { viewer.effects.collect { } }
        val memory = MemorySampler(scope)
        val opened = SystemClock.elapsedRealtime()
        onMain {
            viewer.replaceSession(
                ViewerSession(listOf(post), ViewerLaunchContext("media-bench", 0, ViewerStreamSource.SEARCH, 0)),
            )
            viewer.queueAdjacentPrefetch()
        }
        val first = context.displayViewerPage(post, 0)
        onMain { viewer.markShown(0) }
        val openToFirstPage = SystemClock.elapsedRealtime() - opened
        val sources = mutableMapOf<String, Int>()
        sources.merge(first.source, 1, Int::plus)

        val reading = (1..READ_PAGES).map { index ->
            onMain { viewer.selectAndPrefetch(index) }
            val ahead = context.pagesReadyAhead(post, index)
            val shown = context.displayViewerPage(post, index)
            onMain { viewer.markShown(index) }
            sources.merge(shown.source, 1, Int::plus)
            delay(READ_DWELL_MS)
            shown.elapsedMs to ahead
        }
        var skimShown = 0
        val skimLatencies = mutableListOf<Long>()
        (READ_PAGES + 1..READ_PAGES + SKIM_PAGES).forEach { index ->
            val flipped = SystemClock.elapsedRealtime()
            onMain { viewer.selectAndPrefetch(index) }
            val pending = scope.async { context.displayViewerPage(post, index) }
            val shown = withTimeoutOrNull(SKIM_DWELL_MS) { pending.await() }
            if (shown != null) {
                onMain { viewer.markShown(index) }
                skimShown += 1
                skimLatencies += shown.elapsedMs
                delay((SKIM_DWELL_MS - (SystemClock.elapsedRealtime() - flipped)).coerceAtLeast(0L))
            } else {
                pending.cancel()
            }
        }
        val end = serverStats()
        val peak = memory.stop()
        scope.cancel()
        val galleryBytes = end.json.keys().asSequence().filter { it.startsWith("/gallery/") }
            .sumOf { end.json.getJSONObject(it).optLong("bytes") }
        val galleryDuplicates = end.json.keys().asSequence().filter { it.startsWith("/gallery/") }
            .sumOf { end.json.getJSONObject(it).optLong("duplicateBytes") }
        pages.forEach { ref -> context.imageLoader.diskCache?.remove(requireNotNull(ref.url)) }
        context.imageLoader.memoryCache?.clear()
        val readLatencies = reading.map { it.first }
        report(
            "galleryPaging",
            JSONObject()
                .put("gallery_open_to_first_page_ms", openToFirstPage)
                .put("page_load_p50_ms", percentile(readLatencies, 50))
                .put("page_load_p90_ms", percentile(readLatencies, 90))
                .put("pages_ready_ahead", reading.map { it.second }.average())
                .put("skim_shown_pct", 100.0 * skimShown / SKIM_PAGES)
                .put("skim_shown_p50_ms", if (skimLatencies.isEmpty()) JSONObject.NULL else percentile(skimLatencies, 50))
                .put("peak_memory_delta_mb", megabytes(peak.peakBytes - peak.baselineBytes))
                .put("peak_memory_mb", megabytes(peak.peakBytes))
                .put("peak_rss_mb", megabytes(peak.peakRssBytes))
                .put("gallery_bytes_mb", megabytes(galleryBytes))
                .put("gallery_duplicate_mb", megabytes(galleryDuplicates))
                .put("display_sources", JSONObject(sources.toMap())),
        )
    }

    private suspend fun returnToFeed(clips: List<String>, surfaces: List<BenchSurface>): Pair<Long, Long> {
        val infrastructure = context.videoPlaybackInfrastructure()
        val returnedAt = SystemClock.elapsedRealtime()
        val cards = onMain {
            clips.mapIndexed { index, clip ->
                val lease = infrastructure.feedPreviewPlayerPool.acquire(clip, headers)
                PlayerProbe(lease.player, surfaces[index].surface).also { probe ->
                    probe.attach()
                    lease.player.playWhenReady = true
                } to lease
            }
        }
        cards.forEach { (probe, _) -> probe.awaitPlaying() }
        val allPlaying = SystemClock.elapsedRealtime() - returnedAt
        val reopened = onMain {
            val lease = infrastructure.viewerVideoPlayerPool.acquire(VideoPlaybackRequest(clips[1], headers))
            infrastructure.viewerVideoPlayerPool.recycle(lease)
            cards.forEach { (probe, _) -> check(probe.player.playbackState == Player.STATE_IDLE) { "Feed player kept loading" } }
            SystemClock.elapsedRealtime()
        }
        val resumed = onMain {
            cards.mapIndexed { index, (probe, lease) ->
                probe.detach()
                PlayerProbe(probe.player, surfaces[index].surface).also { resumedProbe ->
                    resumedProbe.attach()
                    infrastructure.feedPreviewPlayerPool.resume(lease)
                    lease.player.playWhenReady = true
                }
            }
        }
        resumed.forEach { it.awaitPlaying() }
        val resumedAfter = SystemClock.elapsedRealtime() - reopened
        onMain {
            resumed.forEach(PlayerProbe::detach)
            cards.forEach { (_, lease) -> infrastructure.feedPreviewPlayerPool.recycle(lease, retainBinding = true) }
        }
        return allPlaying to resumedAfter
    }

    private fun viewerProbe(
        location: String,
        surface: BenchSurface,
        play: Boolean,
        requestHeaders: Map<String, String> = headers,
    ): Pair<PlayerProbe, VideoPlayerLease> {
        val lease = context.videoPlaybackInfrastructure().viewerVideoPlayerPool.acquire(VideoPlaybackRequest(location, requestHeaders))
        return PlayerProbe(lease.player, surface.surface).also { probe ->
            probe.attach()
            lease.player.playWhenReady = play
        } to lease
    }

    private fun feedCard(location: String, surface: BenchSurface, paced: Boolean = false): Pair<PlayerProbe, VideoPlayerLease> {
        val lease = context.videoPlaybackInfrastructure().feedPreviewPlayerPool.acquire(location, headers, paced = paced)
        return PlayerProbe(lease.player, surface.surface).also { probe ->
            probe.attach()
            lease.player.playWhenReady = true
        } to lease
    }

    private fun returnFeedCard(probe: PlayerProbe, lease: VideoPlayerLease) {
        probe.detach()
        context.videoPlaybackInfrastructure().feedPreviewPlayerPool.recycle(lease, retainBinding = true)
    }

    private fun String.toPath(): String = substringAfter(server.baseUrl).substringBefore('?')

    private suspend fun warmUpVideo() {
        val infrastructure = context.videoPlaybackInfrastructure()
        val location = "${server.baseUrl}/clip_4.mp4?warmup=$nonce"
        BenchSurface().use { surface ->
            val (probe, lease) = onMain { viewerProbe(location, surface, play = true) }
            probe.awaitFirstFrame()
            onMain {
                probe.detach()
                infrastructure.viewerVideoPlayerPool.recycle(lease)
            }
        }
        infrastructure.removeCached(location, headers)
    }

    private fun url(path: String) = "${server.baseUrl}/$path?run=$nonce"

    private fun resetServer() = server.reset()

    private fun serverStats() = ServerStats(server.snapshot())

    private fun report(scenario: String, metrics: JSONObject) = reportMediaBench(instrumentation, scenario, metrics)

    private suspend fun <T> onMain(block: () -> T): T = withContext(Dispatchers.Main) { block() }
}

private const val FEED_CARDS = 4
private const val FEED_WATCH_MS = 5_000L
private const val CLIP_WATCH_MS = 31_000L
private const val HTTP_SEEK_MS = 30_000L
private const val SEEK_SETTLE_MS = 1_500L
private val SEEK_FRACTIONS = listOf(0.50, 0.85, 0.25, 0.65)
private val SCRUB_FRACTIONS = listOf(0.40, 0.72, 0.93)
private const val SECOND_DRAG_FRACTION = 0.10

private const val COLD_RELEASE_FRACTION = 0.46
private val SWIPE_VIDEOS = listOf("long_2.mp4", "long_1.mp4", "long_3.mp4")
private const val SWIPE_WATCH_MS = 20_000L
private const val SWIPE_SETTLE_MS = 300L
private const val SWIPE_AFTER_MS = 3_000L
private const val FEED_SCROLL_CLIPS = 6
private val SCROLLED_OFF = listOf(0, 1)
private val SCROLLED_ON = listOf(4, 5)
private val ENTERED_CARD = MediaDebugRef("media-bench", "entered")
private val FEED_LOOKAHEAD_ONLY = listOf(7, 8)
private const val FEED_SCROLL_WATCH_MS = 2_000L
private const val FEED_SCROLL_OFF_MS = 300L
private const val FEED_SCROLL_AWAY_MS = 8_000L
private const val AUTOPLAY_POLL_MS = 50L
private const val GALLERY_PAGES = 80
private const val READ_PAGES = 40
private const val READ_DWELL_MS = 1_200L
private const val SKIM_PAGES = 35
private const val SKIM_DWELL_MS = 200L
