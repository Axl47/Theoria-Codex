@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.lifecycle.Lifecycle
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.diagnostics.MediaDebugRef
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingRecord
import com.theoriacodex.app.diagnostics.MediaTimings
import com.theoriacodex.app.diagnostics.mediaDebugRef
import com.theoriacodex.app.diagnostics.noteMediaDemand
import com.theoriacodex.app.search.SearchResultCard
import com.theoriacodex.app.source.requestHeaders
import com.theoriacodex.app.ui.components.AdaptivePostGrid
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FeedStandingStartBenchmarkTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val nonce = UUID.randomUUID().toString().take(8)
    private lateinit var server: BenchMediaServer
    private var transferCase: JSONObject? = null
    private var interruptedOpens: InterruptedVideoOpens? = null

    @Before
    fun startServer() {
        assumeTrue("Pass -e mediaBench true to run the media benchmark", arguments.getString("mediaBench") == "true")
        check(context.packageName == "com.theoriacodex.debug")
        val media = File(context.cacheDir, "media-bench")
        check(File(media, "clip_1.mp4").isFile) { "Push the benchmark media with scripts/media_bench_device.py" }
        server = BenchMediaServer.fromArguments(media, arguments)
    }

    @After
    fun stopServer() {
        if (::server.isInitialized) server.close()
    }

    @Test
    fun feedStandingStart() = runBlocking {
        warmUpDecoder()
        server.reset()
        val runQuery = "run=$nonce"
        val posts = (1..STANDING_CARDS).map { videoPost(it, "standing_$it", runQuery) }
        val placedAt = ConcurrentHashMap<String, Long>()
        val activeAt = ConcurrentHashMap<String, Long>()
        val watcher = StandingStartWatcher(expectedQuery = runQuery)
        val recordsBeforeStop = HashSet<Any>()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setShowWhenLocked(true)
                activity.setTurnScreenOn(true)
            }
            withTimeout(PLAYER_TIMEOUT_MS) { while (scenario.state != Lifecycle.State.RESUMED) delay(POLL_MS) }
            scenario.onActivity { activity ->
                activity.setContent {
                    MaterialTheme {
                        AdaptivePostGrid(posts, rememberLazyStaggeredGridState(), Modifier.fillMaxSize()) {
                            items(posts, key = { it.id.sourcePostId }) { post ->
                                val clip = clipPath(post)
                                Box(Modifier.onPlaced { placedAt.putIfAbsent(clip, SystemClock.elapsedRealtime()) }) {
                                    SearchResultCard(
                                        post = post,
                                        pixivUgoiraClient = null,
                                        onClick = null,
                                        onViewportChanged = { visible -> if (visible) activeAt.putIfAbsent(clip, SystemClock.elapsedRealtime()) },
                                    )
                                }
                            }
                        }
                    }
                }
                watcher.start(activity.window.decorView)
            }
            var stopped = emptyList<String>()
            var rebuffering = 0
            var recovered = false
            try {
                withTimeout(PLAYER_TIMEOUT_MS) { while (watcher.firstFrames.size < STANDING_CARDS) delay(POLL_MS) }
                delay(STANDING_WATCH_MS)
                scenario.onActivity {
                    watcher.endFrameWindow()
                    stopped = watcher.stoppedCards()
                    rebuffering = watcher.rebufferingCount()
                    watcher.awaitResumeOfPaused()
                }
                check(stopped.isEmpty()) { "Every card must keep playing or rebuffer toward playing; stopped: $stopped" }
                recovered = withTimeoutOrNull(PLAYER_TIMEOUT_MS) { while (watcher.awaitingResume().isNotEmpty()) delay(POLL_MS) } != null
            } finally {
                recordsBeforeStop.addAll(MediaTimings.log.snapshot())
                scenario.onActivity {
                    watcher.stop()
                    context.videoPlaybackInfrastructure().feedPreviewPlayerPool.stopForViewer()
                }
                posts.forEach { post -> context.videoPlaybackInfrastructure().removeCached(checkNotNull(post.full?.url), headers) }
            }
            check(placedAt.size == STANDING_CARDS) { "Every card must be on the first screen: ${placedAt.keys}" }
            check(recovered) { "Every rebuffering card must resume playing: ${watcher.awaitingResume()}" }
            val feedRecords = MediaTimings.log.snapshot()
                .filter { it !in recordsBeforeStop && it.event.surface == MediaSurface.FEED }
            check(feedRecords.size == STANDING_CARDS) { "Every card must record its timing: $feedRecords" }
            report("feedStandingStart", "feed_standing", posts.map(::clipPath), placedAt, activeAt, watcher, feedRecords, rebuffering)
        }
    }

    @Test
    fun feedSwitchStart() = runBlocking {
        arguments.getString("feedTransferCase")?.let { case ->
            if (case != "lateResponse") {
                transferCase = FeedTransferCase(context, case, server.baseUrl).run()
                server.reset()
                return@let
            }
            interruptedOpens = InterruptedVideoOpens().apply {
                repeat(STANDING_CARDS) { attempt ->
                    interrupt("${server.baseUrl}/clip_1.mp4", publishFirst = attempt % 2 == 1)
                }
            }
        }
        warmUpDecoder()
        val firstQuery = "run=$nonce-1"
        val secondQuery = "run=$nonce-2"
        val firstPosts = (1..STANDING_CARDS).map { videoPost(it, "first_$it", firstQuery) }
        val secondPosts = (1..STANDING_CARDS).map { videoPost(it, "second_$it", secondQuery) }
        var feedIndex by mutableStateOf(1)
        val firstWatcher = StandingStartWatcher(expectedQuery = firstQuery)
        val secondWatcher = StandingStartWatcher(expectedQuery = secondQuery)
        val placedAt = ConcurrentHashMap<String, Long>()
        val activeAt = ConcurrentHashMap<String, Long>()
        val recordsBeforeStop = HashSet<Any>()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setShowWhenLocked(true)
                activity.setTurnScreenOn(true)
            }
            withTimeout(PLAYER_TIMEOUT_MS) { while (scenario.state != Lifecycle.State.RESUMED) delay(POLL_MS) }
            scenario.onActivity { activity ->
                activity.setContent {
                    MaterialTheme {
                        val activePosts = if (feedIndex == 1) firstPosts else secondPosts
                        key(feedIndex) {
                            AdaptivePostGrid(activePosts, rememberLazyStaggeredGridState(), Modifier.fillMaxSize()) {
                                items(activePosts, key = { it.id.sourcePostId }) { post ->
                                    val clip = clipPath(post)
                                    val track = feedIndex == 2
                                    Box(Modifier.onPlaced { if (track) placedAt.putIfAbsent(clip, SystemClock.elapsedRealtime()) }) {
                                        SearchResultCard(
                                            post = post,
                                            pixivUgoiraClient = null,
                                            onClick = null,
                                            onViewportChanged = { visible ->
                                                if (track && visible) activeAt.putIfAbsent(clip, SystemClock.elapsedRealtime())
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                firstWatcher.start(activity.window.decorView)
            }
            var stopped = emptyList<String>()
            var rebuffering = 0
            var recovered = false
            try {
                withTimeout(PLAYER_TIMEOUT_MS) { while (firstWatcher.firstFrames.size < STANDING_CARDS) delay(POLL_MS) }
                val dwellMs = InstrumentationRegistry.getArguments().getString("feedSwitchDwellMs")?.toLongOrNull() ?: FEED_SWITCH_DWELL_MS
                delay(dwellMs)
                server.reset()
                scenario.onActivity { activity ->
                    firstWatcher.stop()
                    secondWatcher.start(activity.window.decorView)
                    feedIndex = 2
                }
                withTimeout(PLAYER_TIMEOUT_MS) { while (secondWatcher.firstFrames.size < STANDING_CARDS) delay(POLL_MS) }
                delay(STANDING_WATCH_MS)
                scenario.onActivity {
                    secondWatcher.endFrameWindow()
                    stopped = secondWatcher.stoppedCards()
                    rebuffering = secondWatcher.rebufferingCount()
                    secondWatcher.awaitResumeOfPaused()
                }
                check(stopped.isEmpty()) { "Every card must keep playing or rebuffer toward playing; stopped: $stopped" }
                recovered = withTimeoutOrNull(PLAYER_TIMEOUT_MS) { while (secondWatcher.awaitingResume().isNotEmpty()) delay(POLL_MS) } != null
            } finally {
                recordsBeforeStop.addAll(MediaTimings.log.snapshot())
                scenario.onActivity {
                    firstWatcher.stop()
                    secondWatcher.stop()
                    context.videoPlaybackInfrastructure().feedPreviewPlayerPool.stopForViewer()
                }
                (firstPosts + secondPosts).forEach { post ->
                    context.videoPlaybackInfrastructure().removeCached(checkNotNull(post.full?.url), headers)
                }
            }
            check(placedAt.size == STANDING_CARDS) { "Every card must be on the first screen: ${placedAt.keys}" }
            check(recovered) { "Every rebuffering card must resume playing: ${secondWatcher.awaitingResume()}" }
            val feedRecords = MediaTimings.log.snapshot()
                .filter { it !in recordsBeforeStop && it.event.surface == MediaSurface.FEED }
            check(feedRecords.size == STANDING_CARDS) { "Every card must record its timing: $feedRecords" }
            report("feedSwitchStart", "feed_switch", secondPosts.map(::clipPath), placedAt, activeAt, secondWatcher, feedRecords, rebuffering)
        }
    }

    private fun report(
        scenario: String,
        prefix: String,
        clips: List<String>,
        placedAt: Map<String, Long>,
        activeAt: Map<String, Long>,
        watcher: StandingStartWatcher,
        feedRecords: List<MediaTimingRecord>,
        rebuffering: Int,
    ) {
        val ttfbMs = BenchConditions.of(arguments).ttfbMs
        val firstPlaced = placedAt.values.min()
        val requestedAt = clips.associateWith { clip ->
            val timeline = server.timeline(clip, 0L)
            if (timeline.length() > 0) timeline.getJSONObject(0).getLong("at") - ttfbMs else placedAt.getValue(clip)
        }
        fun fromPlaced(times: Map<String, Long>) = clips.map { clip -> times.getValue(clip) - placedAt.getValue(clip) }
        val intervals = watcher.frameIntervalsMs()
        val typical = median(intervals)
        val feedEvents = feedRecords.map { it.event }
        val byClip = feedRecords.associateBy { it.debug?.post }
        val recordedFirstFrames = feedEvents.mapNotNull { it.firstFrameMs }
        val recordedFirstBytes = feedEvents.mapNotNull { it.firstByteMs }
        reportMediaBench(
            instrumentation,
            scenario,
            JSONObject()
                .put("${prefix}_ttff_ms", median(fromPlaced(watcher.firstFrames)))
                .put("${prefix}_last_frame_ms", watcher.firstFrames.values.max() - firstPlaced)
                .put("${prefix}_lease_ms", median(fromPlaced(watcher.leasedAt)))
                .put("${prefix}_request_ms", median(fromPlaced(requestedAt)))
                .put("${prefix}_first_byte_ms", recordedFirstBytes.takeIf { it.isNotEmpty() }?.let(::median))
                .put("${prefix}_longest_frame_ms", intervals.max())
                .put("${prefix}_slow_frames", intervals.count { it > 2 * typical })
                .put("${prefix}_rebuffering", rebuffering)
                .put("${prefix}_recorded_ttff_ms", recordedFirstFrames.takeIf { it.isNotEmpty() }?.let(::median))
                .put("${prefix}_connections", server.connectionCount())
                .put("${prefix}_warm_starts", feedEvents.count { it.path == MediaStartPath.WARM_CONNECTION })
                .put("${prefix}_joined_starts", feedEvents.count { it.path == MediaStartPath.JOINED })
                .put("${prefix}_prefetch_starts", feedEvents.count { it.path == MediaStartPath.PREFETCH })
                .put("${prefix}_cache_starts", feedEvents.count { it.path == MediaStartPath.CACHE })
                .put("${prefix}_network_starts", feedEvents.count { it.path == MediaStartPath.NETWORK })
                .put("diagnostics", JSONObject().apply {
                    transferCase?.let { probe -> probe.keys().forEach { put(it, probe.get(it)) } }
                    interruptedOpens?.let { opens ->
                        put("feedTransferCase", "lateResponse")
                        put("acquired", opens.acquired)
                        put("released", opens.released)
                        put("closed", opens.closed)
                    }
                    put("paths", JSONArray(feedEvents.map { it.path?.name }))
                    put("firstBytes", JSONArray(recordedFirstBytes))
                    clips.forEach { clip ->
                        put(clip, JSONObject()
                            .put("placed", placedAt.getValue(clip) - firstPlaced)
                            .put("active", (activeAt[clip] ?: placedAt.getValue(clip)) - firstPlaced)
                            .put("leased", watcher.leasedAt.getValue(clip) - firstPlaced)
                            .put("requested", requestedAt.getValue(clip) - firstPlaced)
                            .put("firstByteFromDemand", byClip[clip]?.event?.firstByteMs)
                            .put("firstFrame", watcher.firstFrames.getValue(clip) - firstPlaced))
                    }
                })
                .put("server", server.snapshot()),
        )
    }

    private suspend fun warmUpDecoder() {
        val infrastructure = context.videoPlaybackInfrastructure()
        val location = "${server.baseUrl}/long_1.mp4?warmup=$nonce"
        try {
            BenchSurface().use { surface ->
                val lease = onMain { infrastructure.viewerVideoPlayerPool.acquire(VideoPlaybackRequest(location, headers)) }
                val probe = onMain { PlayerProbe(lease.player, surface.surface).also { it.attach(); lease.player.playWhenReady = true } }
                try {
                    probe.awaitFirstFrame()
                } finally {
                    onMain {
                        probe.detach()
                        infrastructure.viewerVideoPlayerPool.recycle(lease)
                    }
                }
            }
        } finally {
            infrastructure.removeCached(location, headers)
        }
    }

    private fun videoPost(index: Int, sourcePostId: String, query: String): Post {
        val media = ImageRef(url = "${server.baseUrl}/clip_$index.mp4?$query", localPath = null, mime = "video/mp4")
        return Post(
            id = PostId(SOURCE, sourcePostId),
            preview = ImageRef(url = null, localPath = null, mime = "image/jpeg"),
            full = media,
            media = listOf(media),
            pageUrl = null,
            width = 1920,
            height = 1080,
            canonicalTags = listOf("benchmark"),
            rawTags = listOf("benchmark"),
            authorName = "Offline fixture",
            createdAtEpochMs = 0L,
            title = null,
            mediaCount = 1,
        )
    }

    private fun clipPath(post: Post) = "/clip_${post.id.sourcePostId.substringAfter('_')}.mp4"

    private val headers = SOURCE.requestHeaders()

    private suspend fun <T> onMain(block: () -> T): T = withContext(Dispatchers.Main) { block() }
}

internal class StandingStartWatcher(private val expectedQuery: String? = null) : Choreographer.FrameCallback {
    val leasedAt = ConcurrentHashMap<String, Long>()
    val firstFrames = ConcurrentHashMap<String, Long>()
    private val resumes = ConcurrentHashMap<ExoPlayer, String>()
    private val players = IdentityHashMap<ExoPlayer, Unit>()
    private val listeners = IdentityHashMap<ExoPlayer, AnalyticsListener>()
    private val frameTimesNs = mutableListOf<Long>()
    private var root: View? = null
    private var framesWindowOpen = true

    fun start(view: View) {
        root = view
        Choreographer.getInstance().postFrameCallback(this)
    }

    fun stop() {
        root = null
        Choreographer.getInstance().removeFrameCallback(this)
        listeners.forEach { (player, listener) -> player.removeAnalyticsListener(listener) }
        listeners.clear()
    }

    fun endFrameWindow() {
        framesWindowOpen = false
    }

    fun stoppedCards(): List<String> = players.keys
        .filter { it.playerError != null || !it.playWhenReady || it.playbackState !in LIVE_STATES }
        .map { it.clip.toString() }

    fun rebufferingCount(): Int = players.keys.count { it.playbackState == Player.STATE_BUFFERING }

    fun awaitResumeOfPaused() {
        players.keys.filterNot { it.isPlaying }.forEach { resumes[it] = it.clip.toString() }
    }

    fun awaitingResume(): Collection<String> = resumes.values.toList()

    fun frameIntervalsMs(): List<Long> = synchronized(frameTimesNs) {
        frameTimesNs.zipWithNext { earlier, later -> (later - earlier) / NANOS_PER_MS }
    }

    override fun doFrame(frameTimeNanos: Long) {
        val view = root ?: return
        if (framesWindowOpen) synchronized(frameTimesNs) { frameTimesNs += frameTimeNanos }
        playerViews(view)
            .mapNotNull { it.player as? ExoPlayer }
            .filter { expectedQuery == null || it.query == expectedQuery }
            .filter { players.put(it, Unit) == null }
            .forEach(::track)
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun track(player: ExoPlayer) {
        val clip = player.clip ?: return
        leasedAt.putIfAbsent(clip, SystemClock.elapsedRealtime())
        player.noteMediaDemand(debug = mediaDebugRef { MediaDebugRef("bench", clip) })
        val listener = object : AnalyticsListener {
            override fun onRenderedFirstFrame(eventTime: EventTime, output: Any, renderTimeMs: Long) {
                if (expectedQuery != null && player.query != expectedQuery) return
                firstFrames.putIfAbsent(clip, eventTime.realtimeMs)
            }

            override fun onIsPlayingChanged(eventTime: EventTime, isPlaying: Boolean) {
                if (isPlaying) resumes.remove(player)
            }
        }
        listeners[player] = listener
        player.addAnalyticsListener(listener)
    }

    private val ExoPlayer.clip: String?
        get() = currentMediaItem?.localConfiguration?.uri?.path

    private val ExoPlayer.query: String?
        get() = currentMediaItem?.localConfiguration?.uri?.query

    private fun playerViews(view: View): List<PlayerView> = when (view) {
        is PlayerView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { playerViews(view.getChildAt(it)) }
        else -> emptyList()
    }
}

private val SOURCE = SourceKey.RULE34VIDEO
private const val STANDING_CARDS = 6
private const val STANDING_WATCH_MS = 1_000L
private const val FEED_SWITCH_DWELL_MS = 2_000L
private val LIVE_STATES = setOf(Player.STATE_READY, Player.STATE_BUFFERING)
private const val POLL_MS = 20L
private const val NANOS_PER_MS = 1_000_000L
