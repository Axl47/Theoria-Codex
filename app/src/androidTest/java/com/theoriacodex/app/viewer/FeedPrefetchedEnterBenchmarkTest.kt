@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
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
import com.theoriacodex.app.diagnostics.MediaTimings
import com.theoriacodex.app.diagnostics.mediaDebugRef
import com.theoriacodex.app.diagnostics.noteMediaDemand
import com.theoriacodex.app.media.isMediaNetworkMetered
import com.theoriacodex.app.search.SearchResultCard
import com.theoriacodex.app.source.requestHeaders
import com.theoriacodex.app.ui.adaptiveFeedColumns
import com.theoriacodex.app.ui.components.AdaptivePostGrid
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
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
class FeedPrefetchedEnterBenchmarkTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val nonce = UUID.randomUUID().toString().take(8)
    private lateinit var server: BenchMediaServer

    @Before
    fun startServer() {
        assumeTrue("Pass -e mediaBench true to run the media benchmark", arguments.getString("mediaBench") == "true")
        check(context.packageName == "com.theoriacodex.debug")
        check(!context.isMediaNetworkMetered()) { "Feed look-ahead prefetch requires an unmetered network" }
        val media = File(context.cacheDir, "media-bench")
        check(File(media, "clip_1.mp4").isFile) { "Push the benchmark media with scripts/media_bench_device.py" }
        server = BenchMediaServer.fromArguments(media, arguments)
    }

    @After
    fun stopServer() {
        if (::server.isInitialized) server.close()
    }

    @Test
    fun feedPrefetchedEnter() = runBlocking {
        warmUpDecoder()
        server.reset()
        val infrastructure = context.videoPlaybackInfrastructure()
        val gridState = LazyStaggeredGridState()
        val laidOut = CompletableDeferred<Pair<Int, List<Post>>>()
        val placedAt = ConcurrentHashMap<String, Long>()
        val activeAt = ConcurrentHashMap<String, Long>()
        val watcher = PrefetchedEnterWatcher()
        val startedAtEpochMs = System.currentTimeMillis()
        var postsToClean = emptyList<Post>()
        var enteringClips = emptyList<String>()
        var visibleAfterClips = emptyList<String>()
        var playingAfter = 0
        var scrollStartedAt = 0L
        var prefetchedBytes = 0L
        lateinit var decor: View
        try {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setShowWhenLocked(true)
                    activity.setTurnScreenOn(true)
                }
                withTimeout(PLAYER_TIMEOUT_MS) {
                    while (runCatching { scenario.state }.getOrNull() != Lifecycle.State.RESUMED) delay(POLL_MS)
                }
                scenario.onActivity { activity ->
                    decor = activity.window.decorView
                    watcher.start(activity.window.decorView)
                    activity.setContent {
                        MaterialTheme {
                            BoxWithConstraints(Modifier.fillMaxSize()) {
                                val columns = adaptiveFeedColumns(maxWidth.value)
                                val posts = remember(columns) { (1..columns * (VISIBLE_ROWS + 2)).map(::videoPost) }
                                LaunchedEffect(columns, posts) { laidOut.complete(columns to posts) }
                                val colWidth = (maxWidth - 6.dp * (columns - 1)) / columns
                                val ratio = (colWidth / (maxHeight * ROW_HEIGHT_FRACTION)).coerceIn(MIN_CARD_RATIO, MAX_CARD_RATIO)
                                AdaptivePostGrid(posts, gridState, Modifier.fillMaxSize()) {
                                    items(posts, key = { it.id.sourcePostId }) { post ->
                                        val key = clipKey(post)
                                        Box(Modifier.onPlaced { placedAt.putIfAbsent(key, SystemClock.elapsedRealtime()) }) {
                                            SearchResultCard(
                                                post = post,
                                                pixivUgoiraClient = null,
                                                mediaAspectRatio = ratio,
                                                showTitle = false,
                                                onClick = null,
                                                onViewportChanged = { visible ->
                                                    if (visible) activeAt.putIfAbsent(key, SystemClock.elapsedRealtime())
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                val (columns, posts) = withTimeout(PLAYER_TIMEOUT_MS) { laidOut.await() }
                postsToClean = posts
                val initialVisible = columns * VISIBLE_ROWS
                val initialPosts = posts.take(initialVisible)
                val enteringPosts = posts.subList(initialVisible, initialVisible + columns)
                val stayingPosts = posts.subList(columns, initialVisible)
                val initialClips = initialPosts.map(::clipKey)
                enteringClips = enteringPosts.map(::clipKey)
                visibleAfterClips = (stayingPosts + enteringPosts).map(::clipKey)
                watcher.initialClips = initialClips.toSet()
                watcher.enteringClips = enteringClips.toSet()
                try {
                    withTimeout(PLAYER_TIMEOUT_MS) {
                        while (!initialClips.all { watcher.firstFrames.containsKey(it) }) delay(POLL_MS)
                    }
                    check(enteringClips.none { activeAt.containsKey(it) }) { "Entering cards must start below the fold: $activeAt" }
                    val dwellMs = arguments.getString("feedEnterDwellMs")?.toLong()
                    if (dwellMs != null) {
                        delay(dwellMs)
                    } else {
                        val warmed = withTimeoutOrNull(PREFETCH_WAIT_MS) {
                            while (!enteringPosts.all { infrastructure.cachedBytes(checkNotNull(it.full?.url), headers) >= PREFETCH_READY_BYTES }) {
                                delay(POLL_MS)
                            }
                        }
                        checkNotNull(warmed) {
                            val cached = posts.map { infrastructure.cachedBytes(checkNotNull(it.full?.url), headers) }
                            "Look-ahead left the entering cards cold: cached=$cached firstFrames=${watcher.firstFrames.keys} " +
                                "columns=$columns initialVisible=$initialVisible server=${server.snapshot()}"
                        }
                    }
                    prefetchedBytes = enteringPosts.sumOf { infrastructure.cachedBytes(checkNotNull(it.full?.url), headers) }
                    watcher.resetFrameIntervals()
                    scrollStartedAt = if (arguments.getString("feedEnterBy") == "drag") {
                        dragOneRow(decor)
                    } else {
                        withContext(Dispatchers.Main) {
                            val at = SystemClock.elapsedRealtime()
                            gridState.scrollToItem(columns)
                            at
                        }
                    }
                    withTimeout(PLAYER_TIMEOUT_MS) {
                        while (!enteringClips.all { watcher.firstFrames.containsKey(it) }) delay(POLL_MS)
                    }
                    delay(ENTER_WATCH_MS)
                } finally {
                    scenario.onActivity {
                        playingAfter = watcher.playingCountFor(visibleAfterClips.toSet())
                        watcher.stop()
                        infrastructure.feedPreviewPlayerPool.stopForViewer()
                    }
                }
            }
            val serverSnapshot = server.snapshot()
            onMain {
                infrastructure.feedPreviewPlayerPool.stopForViewer()
            }
            server.close()
            delay(TEARDOWN_SETTLE_MS)
            check(enteringClips.all { placedAt.containsKey(it) && activeAt.containsKey(it) }) {
                "Every entering card must be placed and active: placed=${placedAt.keys} active=${activeAt.keys}"
            }
            check(playingAfter == visibleAfterClips.size) {
                "Every visible card must keep playing together: $playingAfter of ${visibleAfterClips.size}"
            }
            val enteredStarts = MediaTimings.log.snapshot()
                .filter { it.atEpochMs >= startedAtEpochMs && it.event.surface == MediaSurface.FEED && it.debug == ENTERED_UI_CARD }
                .map { it.event }
            val intervals = watcher.frameIntervalsMs()
            val typical = intervals.takeIf { it.isNotEmpty() }?.let(::median) ?: 16L
            val fromPlaced = enteringClips.map { clip -> watcher.firstFrames.getValue(clip) - placedAt.getValue(clip) }
            val fromActive = enteringClips.map { clip -> watcher.firstFrames.getValue(clip) - activeAt.getValue(clip) }
            val fromScroll = enteringClips.map { clip -> watcher.firstFrames.getValue(clip) - scrollStartedAt }
            val leaseFromActive = enteringClips.map { clip -> watcher.leasedAt.getValue(clip) - activeAt.getValue(clip) }
            reportMediaBench(
                instrumentation,
                "feedPrefetchedEnter",
                JSONObject()
                    .put("feed_prefetched_enter_ttff_ms", median(fromPlaced))
                    .put("feed_prefetched_enter_active_ttff_ms", median(fromActive))
                    .put("feed_prefetched_enter_scroll_ttff_ms", median(fromScroll))
                    .put("feed_prefetched_enter_lease_ms", median(leaseFromActive))
                    .put("feed_prefetched_enter_recorded_ttff_ms", enteredStarts.mapNotNull { it.firstFrameMs }.takeIf { it.isNotEmpty() }?.let(::median) ?: -1L)
                    .put("feed_prefetched_enter_first_byte_ms", enteredStarts.mapNotNull { it.firstByteMs }.takeIf { it.isNotEmpty() }?.let(::median) ?: -1L)
                    .put("feed_prefetched_enter_prefetch_starts", enteredStarts.count { it.path == MediaStartPath.PREFETCH })
                    .put("feed_prefetched_enter_reused_players", watcher.reusedEnteringClips.size)
                    .put("feed_prefetched_enter_prefetched_mb", megabytes(prefetchedBytes))
                    .put("feed_prefetched_enter_longest_frame_ms", intervals.maxOrNull() ?: 0L)
                    .put("feed_prefetched_enter_slow_frames", intervals.count { it > 2 * typical })
                    .put("entered_paths", JSONArray(enteredStarts.map { it.path?.name }))
                    .put(
                        "diagnostics",
                        JSONObject().apply {
                            enteringClips.forEach { clip ->
                                put(
                                    clip,
                                    JSONObject()
                                        .put("placed", placedAt.getValue(clip) - scrollStartedAt)
                                        .put("active", activeAt.getValue(clip) - scrollStartedAt)
                                        .put("leased", watcher.leasedAt.getValue(clip) - scrollStartedAt)
                                        .put("firstFrame", watcher.firstFrames.getValue(clip) - scrollStartedAt)
                                        .put("reused", watcher.reusedEnteringClips.containsKey(clip)),
                                )
                            }
                        },
                    )
                    .put("server", serverSnapshot),
            )
        } finally {
            onMain {
                infrastructure.feedPreviewPlayerPool.stopForViewer()
            }
            if (::server.isInitialized) server.close()
            delay(TEARDOWN_SETTLE_MS)
            postsToClean.forEach { post -> infrastructure.removeCached(checkNotNull(post.full?.url), headers) }
        }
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

    private fun videoPost(index: Int): Post {
        val fixture = ((index - 1) % FIXTURE_CLIPS) + 1
        val media = ImageRef(url = "${server.baseUrl}/clip_$fixture.mp4?card=$index&run=$nonce", localPath = null, mime = "video/mp4")
        return Post(
            id = PostId(SOURCE, "prefetched_enter_$index"),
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

    private fun clipKey(post: Post): String = checkNotNull(post.full?.url)

    private val headers = SOURCE.requestHeaders()

    private suspend fun <T> onMain(block: () -> T): T = withContext(Dispatchers.Main) { block() }

    private suspend fun dragOneRow(decor: View): Long = withContext(Dispatchers.IO) {
        val x = decor.width / 2
        val from = decor.height * 3 / 4
        val distance = decor.height * ROW_HEIGHT_FRACTION + 6 * decor.resources.displayMetrics.density +
            ViewConfiguration.get(decor.context).scaledTouchSlop
        val at = SystemClock.elapsedRealtime()
        shell("input motionevent DOWN $x $from")
        for (step in 1..DRAG_STEPS) shell("input motionevent MOVE $x ${from - (distance * step / DRAG_STEPS).toInt()}")
        delay(DRAG_HOLD_MS)
        shell("input motionevent UP $x ${from - distance.toInt()}")
        at
    }

    private fun shell(command: String) = ParcelFileDescriptor
        .AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
        .use { it.readBytes() }
}

private class PrefetchedEnterWatcher : Choreographer.FrameCallback, ViewTreeObserver.OnPreDrawListener {
    val leasedAt = ConcurrentHashMap<String, Long>()
    val firstFrames = ConcurrentHashMap<String, Long>()
    val reusedEnteringClips = ConcurrentHashMap<String, Boolean>()
    @Volatile var initialClips: Set<String> = emptySet()
    @Volatile var enteringClips: Set<String> = emptySet()
    private val initialPlayers: MutableSet<ExoPlayer> = Collections.newSetFromMap(IdentityHashMap())
    private val listeners = IdentityHashMap<ExoPlayer, AnalyticsListener>()
    private val lastClipByPlayer = IdentityHashMap<ExoPlayer, String>()
    private val lastOutputByPlayer = IdentityHashMap<ExoPlayer, Any>()
    private val staleOutputByPlayer = IdentityHashMap<ExoPlayer, Any>()
    private val frameTimesNs = mutableListOf<Long>()
    private var root: View? = null

    fun start(view: View) {
        root = view
        view.viewTreeObserver.addOnPreDrawListener(this)
        Choreographer.getInstance().postFrameCallback(this)
    }

    fun resetFrameIntervals() = synchronized(frameTimesNs) { frameTimesNs.clear() }

    fun stop() {
        root?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
        root = null
        Choreographer.getInstance().removeFrameCallback(this)
        listeners.forEach { (player, listener) -> player.removeAnalyticsListener(listener) }
        listeners.clear()
        initialPlayers.clear()
        lastClipByPlayer.clear()
        lastOutputByPlayer.clear()
        staleOutputByPlayer.clear()
    }

    fun playingCountFor(clips: Set<String>): Int {
        val view = root ?: return 0
        return playerViews(view)
            .mapNotNull { it.player as? ExoPlayer }
            .filter { player ->
                val uri = player.currentMediaItem?.localConfiguration?.uri?.toString()
                uri in clips && player.isPlaying && player.playerError == null
            }
            .mapNotNull { it.currentMediaItem?.localConfiguration?.uri?.toString() }
            .distinct()
            .size
    }

    fun frameIntervalsMs(): List<Long> = synchronized(frameTimesNs) {
        frameTimesNs.zipWithNext { earlier, later -> (later - earlier) / NANOS_PER_MS }
    }

    override fun onPreDraw(): Boolean {
        scanPlayers()
        return true
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (root == null) return
        synchronized(frameTimesNs) { frameTimesNs += frameTimeNanos }
        scanPlayers()
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun scanPlayers() {
        val view = root ?: return
        playerViews(view).forEach { playerView ->
            val player = playerView.player as? ExoPlayer ?: return@forEach
            observePlayer(player)
            val clip = player.currentMediaItem?.localConfiguration?.uri?.toString() ?: return@forEach
            noteAttachedBinding(player, clip)
        }
    }

    private fun observePlayer(player: ExoPlayer) {
        if (listeners.containsKey(player)) return
        val window = Timeline.Window()
        val listener = object : AnalyticsListener {
            override fun onMediaItemTransition(eventTime: EventTime, mediaItem: MediaItem?, reason: Int) {
                if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) return
                val clip = mediaItem?.localConfiguration?.uri?.toString() ?: return
                noteClipTransition(player, clip)
            }

            override fun onRenderedFirstFrame(eventTime: EventTime, output: Any, renderTimeMs: Long) {
                val clip = eventTime.timeline
                    .takeIf { !it.isEmpty && eventTime.windowIndex in 0 until it.windowCount }
                    ?.getWindow(eventTime.windowIndex, window)
                    ?.mediaItem?.localConfiguration?.uri?.toString()
                    ?: return
                if (clip != player.currentMediaItem?.localConfiguration?.uri?.toString()) return
                if (output === staleOutputByPlayer[player]) return
                lastOutputByPlayer[player] = output
                if (clip in initialClips) initialPlayers += player
                firstFrames.putIfAbsent(clip, renderTimeMs)
            }
        }
        listeners[player] = listener
        player.addAnalyticsListener(listener)
    }

    private fun noteClipTransition(player: ExoPlayer, clip: String) {
        val previous = lastClipByPlayer.put(player, clip)
        if (previous != null && previous != clip) {
            lastOutputByPlayer[player]?.let { staleOutputByPlayer[player] = it }
        }
        if (clip in initialClips) initialPlayers += player
        if (clip in enteringClips) {
            if (player in initialPlayers) reusedEnteringClips.putIfAbsent(clip, true)
            player.noteMediaDemand(debug = mediaDebugRef { ENTERED_UI_CARD })
        }
    }

    private fun noteAttachedBinding(player: ExoPlayer, clip: String) {
        if (lastClipByPlayer[player] != clip) noteClipTransition(player, clip)
        leasedAt.putIfAbsent(clip, SystemClock.elapsedRealtime())
    }

    private fun playerViews(view: View): List<PlayerView> = when (view) {
        is PlayerView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { playerViews(view.getChildAt(it)) }
        else -> emptyList()
    }
}

private val SOURCE = SourceKey.RULE34VIDEO
private val ENTERED_UI_CARD = MediaDebugRef("media-bench", "entered-ui")
private const val FIXTURE_CLIPS = 8
private const val VISIBLE_ROWS = 2
private const val ROW_HEIGHT_FRACTION = 0.58f
private const val MIN_CARD_RATIO = 0.35f
private const val MAX_CARD_RATIO = 1.2f
private const val PREFETCH_READY_BYTES = 1L * 1024L * 1024L
private const val PREFETCH_WAIT_MS = 45_000L
private const val ENTER_WATCH_MS = 1_000L
private const val TEARDOWN_SETTLE_MS = 150L
private const val POLL_MS = 20L
private const val DRAG_STEPS = 8
private const val DRAG_HOLD_MS = 200L
private const val NANOS_PER_MS = 1_000_000L
