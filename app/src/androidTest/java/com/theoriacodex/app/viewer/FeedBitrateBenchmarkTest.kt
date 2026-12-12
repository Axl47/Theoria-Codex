@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.view.Choreographer
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.core.view.allViews
import androidx.lifecycle.Lifecycle
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FeedBitrateBenchmarkTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val nonce = UUID.randomUUID().toString().take(8)
    private val headers = SourceKey.RULE34VIDEO.requestHeaders()

    @Test
    fun feedBitrateSweep() = runBlocking {
        assumeTrue("Pass -e mediaBench true to run the media benchmark", arguments.getString("mediaBench") == "true")
        check(context.packageName == "com.theoriacodex.debug")
        val root = File(context.cacheDir, "media-bench-bitrate")
        val bitrates = (arguments.getString("bitrateList") ?: "4,8,12,16,24").split(",").map { it.trim().toInt() }
        val cardCounts = (arguments.getString("bitrateCards") ?: "1,6").split(",").map { it.trim().toInt() }
        val conditionNames = (arguments.getString("bitrateConditions") ?: "shared,fit").split(",").map { it.trim() }
        val watchMs = arguments.getString("bitrateWatchMs")?.toLong() ?: WATCH_MS
        val fitHeadroom = arguments.getString("bitrateFitHeadroom")?.toDouble() ?: FIT_HEADROOM
        val conditions = BenchConditions.of(arguments)
        val metrics = JSONObject()
        val diagnostics = JSONObject()
        bitrates.forEach { mbps -> check(File(root, "b$mbps.mp4").isFile) { "Push the bitrate fixtures (b$mbps.mp4)" } }
        for (condition in conditionNames) {
            for (mbps in bitrates) {
                val (linkMbps, streamMbps) = when (condition) {
                    "shared" -> conditions.rateMbps to 0.0
                    "fit" -> UNCAPPED_LINK_MBPS to mbps * fitHeadroom
                    else -> error("unknown condition $condition")
                }
                for (cards in cardCounts) {
                    val cell = "${condition}_${cards}c_${mbps}m"
                    val result = BenchMediaServer(
                        root = root,
                        bytesPerSecond = (linkMbps * BITS_TO_BYTES).toLong(),
                        ttfbMs = conditions.ttfbMs,
                        connectMs = conditions.connectMs,
                        connectionBytesPerSecond = (streamMbps * BITS_TO_BYTES).toLong(),
                    ).use { server -> playCell(server, cell, mbps, cards, watchMs) }
                    metrics.put("feed_bitrate_${cell}_rebuffers", result.getInt("rebuffers"))
                    metrics.put("feed_bitrate_${cell}_stall_ms", result.getLong("stallMs"))
                    metrics.put("feed_bitrate_${cell}_all_playing_ms", result.optLong("allPlayingMs", -1L))
                    metrics.put("feed_bitrate_${cell}_autoplay_ok", if (result.getBoolean("autoplayOk")) 1 else 0)
                    diagnostics.put(cell, result.put("linkMbps", linkMbps).put("streamMbps", streamMbps))
                }
            }
        }
        reportMediaBench(instrumentation, "feedBitrateSweep", metrics.put("diagnostics", diagnostics))
    }

    @Test
    fun feedHttpResponses() = runBlocking {
        assumeTrue(arguments.getString("mediaBench") == "true")
        check(context.packageName == "com.theoriacodex.debug")
        val root = File(context.cacheDir, "media-bench")
        val network = BenchConditions.of(arguments)
        val metrics = JSONObject()
        val diagnostics = JSONObject()
        for (host in VideoHost.entries) {
            val cell = host.name.lowercase()
            BenchMediaServer(
                root, (network.rateMbps * BITS_TO_BYTES).toLong(), network.ttfbMs, network.connectMs,
                (network.connectionMbps * BITS_TO_BYTES).toLong(), videoHost = host,
            ).use { server ->
                val result = playCell(server, cell, mbps = 4, cards = HTTP_CARDS, watchMs = HTTP_WATCH_MS)
                check(server.affectedCards == HTTP_CARDS && result.getLong("allPlayingMs") >= 0L) { "$host $result" }
                val failures = result.getInt("terminalErrors")
                metrics.put("feed_http_${cell}_playing", HTTP_CARDS - failures)
                metrics.put("feed_http_${cell}_terminal_errors", failures)
                if (host.compareCache) metrics.put("feed_http_${cell}_matched", result.getInt("matched"))
                metrics.put("feed_http_${cell}_all_playing_ms", result.getLong("allPlayingMs"))
                diagnostics.put(cell, result)
            }
        }
        reportMediaBench(instrumentation, "feedHttpResponses", metrics.put("diagnostics", diagnostics))
    }

    private suspend fun verifyCachedClip(post: Post, expected: String) {
        val copy = File.createTempFile("bench-copy", ".mp4", context.cacheDir)
        try {
            val location = checkNotNull(post.full?.url)
            check(context.videoPlaybackInfrastructure().copyFullyCached(location, headers, copy)) { "Incomplete cache for $location" }
            check(copy.readBytes().contentEquals(File(context.cacheDir, "media-bench/$expected").readBytes())) { "Mixed bytes for $location" }
        } finally {
            copy.delete()
        }
    }

    private suspend fun playCell(server: BenchMediaServer, cell: String, mbps: Int, cards: Int, watchMs: Long): JSONObject {
        val runTag = "run=$nonce-$cell"
        val posts = (1..cards).map { index -> videoPost(server, mbps, index, runTag) }
        val watcher = BitrateWatcher(runTag)
        var allPlayingAt = -1L
        var stoppedAtEnd = emptyList<String>()
        var startedAt = 0L
        var windowEnd = 0L
        var matched = 0
        var terminalErrors = 0
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setShowWhenLocked(true)
                activity.setTurnScreenOn(true)
            }
            withTimeout(PLAYER_TIMEOUT_MS) { while (scenario.state != Lifecycle.State.RESUMED) delay(POLL_MS) }
            try {
                scenario.onActivity { activity ->
                    if (server.videoHost != null) {
                        context.videoPlaybackInfrastructure().prefetchFirstScreen(posts.mapNotNull { it.feedPreviewPlayback(false) })
                    }
                    startedAt = android.os.SystemClock.elapsedRealtime()
                    activity.setContent {
                        MaterialTheme {
                            AdaptivePostGrid(posts, rememberLazyStaggeredGridState(), Modifier.fillMaxSize()) {
                                items(posts, key = { it.id.sourcePostId }) { post ->
                                    SearchResultCard(post = post, pixivUgoiraClient = null, onClick = null)
                                }
                            }
                        }
                    }
                    watcher.start(activity.window.decorView)
                }
                withTimeoutOrNull(PLAYER_TIMEOUT_MS) { while (watcher.firstFrameCount < cards) delay(POLL_MS) }
                if (watcher.firstFrameCount >= cards) allPlayingAt = android.os.SystemClock.elapsedRealtime()
                delay(watchMs)
                scenario.onActivity {
                    windowEnd = android.os.SystemClock.elapsedRealtime()
                    stoppedAtEnd = watcher.stoppedPlayers()
                    server.videoHost?.let { terminalErrors = watcher.checkHttpPlayback(it, cards) }
                }
            } finally {
                scenario.onActivity {
                    watcher.stop()
                    context.videoPlaybackInfrastructure().feedPreviewPlayerPool.stopForViewer()
                }
                try {
                    if (server.videoHost?.compareCache == true) {
                        posts.forEachIndexed { index, post ->
                            verifyCachedClip(post, "clip_${index + 1}.mp4")
                            matched++
                        }
                    }
                } finally {
                    posts.forEach { post -> context.videoPlaybackInfrastructure().removeCached(checkNotNull(post.full?.url), headers) }
                }
            }
        }
        val stats = watcher.stats(windowEnd)
        return JSONObject()
            .put("terminalErrors", terminalErrors)
            .put("cards", cards)
            .put("matched", matched)
            .put("mbps", mbps)
            .put("players", stats.size)
            .put("rebuffers", stats.sumOf { it.rebuffers })
            .put("stallMs", stats.sumOf { it.stallMs })
            .put("maxCardStallMs", stats.maxOfOrNull { it.stallMs } ?: 0L)
            .put("perCard", JSONArray(stats.map { JSONObject().put("rebuffers", it.rebuffers).put("stallMs", it.stallMs) }))
            .put("allPlayingMs", if (allPlayingAt > 0) allPlayingAt - startedAt else -1L)
            .put("autoplayOk", allPlayingAt > 0 && stoppedAtEnd.isEmpty() && stats.size == cards)
            .put("stoppedAtEnd", JSONArray(stoppedAtEnd))
            .put("connections", server.connectionCount())
            .put("server", server.snapshot())
    }

    private fun videoPost(server: BenchMediaServer, mbps: Int, index: Int, runTag: String): Post {
        val file = if (server.videoHost == null) "b$mbps.mp4" else "clip_$index.mp4"
        val media = ImageRef(url = "${server.baseUrl}/$file?card=$index&$runTag", localPath = null, mime = "video/mp4")
        return Post(
            id = PostId(SourceKey.RULE34VIDEO, "bitrate_${mbps}_$index"),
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
}

private class BitrateWatcher(private val runTag: String) : Choreographer.FrameCallback {
    class Stats(val rebuffers: Int, val stallMs: Long)

    private val frames = AtomicInteger()
    val firstFrameCount get() = frames.get()

    private inner class Track : AnalyticsListener {
        val errors = mutableListOf<Int>()
        var restarted = false
        private var started = false
        private var rebuffers = 0
        private var stallStartedAt = -1L
        private var stallMs = 0L

        override fun onRenderedFirstFrame(eventTime: EventTime, output: Any, renderTimeMs: Long) {
            if (started) return
            started = true
            frames.incrementAndGet()
        }

        override fun onPlayerError(eventTime: EventTime, error: PlaybackException) {
            errors += error.errorCode
        }

        override fun onPlaybackStateChanged(eventTime: EventTime, state: Int) {
            if (errors.isNotEmpty() && state != Player.STATE_IDLE) restarted = true
            if (!started) return
            if (state == Player.STATE_BUFFERING && stallStartedAt < 0) {
                rebuffers++
                stallStartedAt = eventTime.realtimeMs
            } else if (state != Player.STATE_BUFFERING && stallStartedAt >= 0) {
                stallMs += eventTime.realtimeMs - stallStartedAt
                stallStartedAt = -1L
            }
        }

        fun stats(windowEnd: Long): Stats {
            val open = if (stallStartedAt >= 0) (windowEnd - stallStartedAt).coerceAtLeast(0L) else 0L
            return Stats(rebuffers, stallMs + open)
        }
    }

    private val tracks = IdentityHashMap<ExoPlayer, Track>()
    private var root: View? = null

    fun start(view: View) {
        root = view
        Choreographer.getInstance().postFrameCallback(this)
    }

    fun stop() {
        root = null
        Choreographer.getInstance().removeFrameCallback(this)
        tracks.forEach { (player, listener) -> player.removeAnalyticsListener(listener) }
    }

    fun checkHttpPlayback(host: VideoHost, expected: Int): Int {
        check(tracks.size == expected) { "$host expected $expected players, saw ${tracks.size}" }
        val attached = checkNotNull(root).allViews.filterIsInstance<PlayerView>().mapNotNull { it.player }.toSet()
        for ((player, track) in tracks) {
            if (track.errors.isEmpty()) {
                check(player in attached && player.isPlaying) { "Stuck card on $host" }
            } else {
                check(host == VideoHost.CHANGED && track.errors.singleOrNull() == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED) {
                    "$host playback errors: ${track.errors}"
                }
                check(!track.restarted && player !in attached && player.playbackState == Player.STATE_IDLE) {
                    "Failed card stayed active on $host"
                }
            }
        }
        return tracks.values.count { it.errors.isNotEmpty() }
    }

    fun stoppedPlayers(): List<String> = tracks.keys
        .filter { it.playerError != null || !it.playWhenReady || it.playbackState !in LIVE_STATES }
        .map { it.currentMediaItem?.localConfiguration?.uri?.query.toString() }

    fun stats(windowEnd: Long): List<Stats> = tracks.values.map { it.stats(windowEnd) }

    override fun doFrame(frameTimeNanos: Long) {
        val view = root ?: return
        view.allViews.filterIsInstance<PlayerView>()
            .mapNotNull { it.player as? ExoPlayer }
            .filter { it.currentMediaItem?.localConfiguration?.uri?.query?.endsWith(runTag) == true }
            .forEach { player -> tracks.getOrPut(player) { Track().also(player::addAnalyticsListener) } }
        Choreographer.getInstance().postFrameCallback(this)
    }
}

private val LIVE_STATES = setOf(Player.STATE_READY, Player.STATE_BUFFERING)
private const val HTTP_CARDS = 6
private const val HTTP_WATCH_MS = 17_000L
private const val WATCH_MS = 20_000L
private const val FIT_HEADROOM = 1.25
private const val UNCAPPED_LINK_MBPS = 10_000.0
private const val BITS_TO_BYTES = 1_000_000 / 8.0
private const val POLL_MS = 20L
