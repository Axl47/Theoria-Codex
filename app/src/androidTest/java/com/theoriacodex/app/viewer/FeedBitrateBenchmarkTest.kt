@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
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
        val conditionNames = (arguments.getString("bitrateConditions") ?: "shared64,fit").split(",").map { it.trim() }
        val watchMs = arguments.getString("bitrateWatchMs")?.toLong() ?: WATCH_MS
        val fitHeadroom = arguments.getString("bitrateFitHeadroom")?.toDouble() ?: FIT_HEADROOM
        val conditions = BenchConditions.of(arguments)
        val metrics = JSONObject()
        val diagnostics = JSONObject()
        bitrates.forEach { mbps -> check(File(root, "b$mbps.mp4").isFile) { "Push the bitrate fixtures (b$mbps.mp4)" } }
        for (condition in conditionNames) {
            for (mbps in bitrates) {
                val (linkMbps, streamMbps) = when (condition) {
                    "shared64" -> conditions.rateMbps to 0.0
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

    private suspend fun playCell(server: BenchMediaServer, cell: String, mbps: Int, cards: Int, watchMs: Long): JSONObject {
        val runTag = "run=$nonce-$cell"
        val posts = (1..cards).map { index -> videoPost(server, mbps, index, runTag) }
        val watcher = BitrateWatcher(runTag)
        var allPlayingAt = -1L
        var stoppedAtEnd = emptyList<String>()
        var startedAt = 0L
        var windowEnd = 0L
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setShowWhenLocked(true)
                activity.setTurnScreenOn(true)
            }
            withTimeoutOrNull(START_TIMEOUT_MS) { while (scenario.state != Lifecycle.State.RESUMED) delay(POLL_MS) }
            try {
                scenario.onActivity { activity ->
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
                withTimeoutOrNull(START_TIMEOUT_MS) { while (watcher.firstFrameCount() < cards) delay(POLL_MS) }
                if (watcher.firstFrameCount() >= cards) allPlayingAt = android.os.SystemClock.elapsedRealtime()
                delay(watchMs)
                scenario.onActivity {
                    windowEnd = android.os.SystemClock.elapsedRealtime()
                    stoppedAtEnd = watcher.stoppedPlayers()
                    watcher.dumpStates(cell)
                }
            } finally {
                scenario.onActivity {
                    watcher.stop()
                    context.videoPlaybackInfrastructure().feedPreviewPlayerPool.stopForViewer()
                }
                posts.forEach { post -> context.videoPlaybackInfrastructure().removeCached(checkNotNull(post.full?.url), headers) }
            }
        }
        val stats = watcher.stats(windowEnd)
        return JSONObject()
            .put("cards", cards)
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
        val media = ImageRef(url = "${server.baseUrl}/b$mbps.mp4?card=$index&$runTag", localPath = null, mime = "video/mp4")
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

    private class Track {
        var firstFrameAt = -1L
        var rebuffers = 0
        var stallStartedAt = -1L
        var stallMs = 0L
    }

    private val tracks = IdentityHashMap<ExoPlayer, Track>()
    private val listeners = IdentityHashMap<ExoPlayer, AnalyticsListener>()
    private var root: View? = null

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

    fun firstFrameCount(): Int = synchronized(tracks) { tracks.values.count { it.firstFrameAt >= 0 } }

    fun stoppedPlayers(): List<String> = synchronized(tracks) {
        tracks.keys.filter { it.playerError != null || !it.playWhenReady || it.playbackState !in setOf(Player.STATE_READY, Player.STATE_BUFFERING) }
            .map { it.currentMediaItem?.localConfiguration?.uri?.query.toString() }
    }

    fun dumpStates(cell: String) = synchronized(tracks) {
        tracks.keys.forEach { p ->
            android.util.Log.w(
                "BitrateBench",
                "end $cell ${p.currentMediaItem?.localConfiguration?.uri?.query?.substringBefore('&')} state=${p.playbackState} " +
                    "pwr=${p.playWhenReady} suppress=${p.playbackSuppressionReason} loading=${p.isLoading} pos=${p.currentPosition} " +
                    "buf=${p.bufferedPosition} total=${p.totalBufferedDuration} err=${p.playerError?.errorCodeName}",
                p.playerError,
            )
        }
    }

    fun stats(windowEnd: Long): List<Stats> = synchronized(tracks) {
        tracks.values.map { track ->
            val open = if (track.stallStartedAt >= 0) (windowEnd - track.stallStartedAt).coerceAtLeast(0L) else 0L
            Stats(track.rebuffers, track.stallMs + open)
        }
    }

    override fun doFrame(frameTimeNanos: Long) {
        val view = root ?: return
        playerViews(view)
            .mapNotNull { it.player as? ExoPlayer }
            .filter { it.currentMediaItem?.localConfiguration?.uri?.query?.endsWith(runTag) == true }
            .filter { player -> synchronized(tracks) { tracks.putIfAbsent(player, Track()) == null } }
            .forEach(::track)
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun track(player: ExoPlayer) {
        val track = synchronized(tracks) { tracks.getValue(player) }
        val listener = object : AnalyticsListener {
            override fun onRenderedFirstFrame(eventTime: EventTime, output: Any, renderTimeMs: Long) {
                synchronized(tracks) { if (track.firstFrameAt < 0) track.firstFrameAt = eventTime.realtimeMs }
            }

            override fun onPlayerError(eventTime: EventTime, error: androidx.media3.common.PlaybackException) {
                android.util.Log.w("BitrateBench", "playerError ${tag()} at=${eventTime.realtimeMs} code=${error.errorCodeName} pos=${player.currentPosition} buf=${player.bufferedPosition}", error)
            }

            override fun onLoadError(
                eventTime: EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
                error: java.io.IOException,
                wasCanceled: Boolean,
            ) {
                android.util.Log.w("BitrateBench", "loadError ${tag()} at=${eventTime.realtimeMs} spec=${loadEventInfo.dataSpec} bytes=${loadEventInfo.bytesLoaded} canceled=$wasCanceled", error)
            }

            override fun onIsLoadingChanged(eventTime: EventTime, isLoading: Boolean) {
                android.util.Log.d("BitrateBench", "loading ${tag()} at=${eventTime.realtimeMs} $isLoading buf=${player.bufferedPosition} pos=${player.currentPosition}")
            }

            override fun onPlayWhenReadyChanged(eventTime: EventTime, playWhenReady: Boolean, reason: Int) {
                android.util.Log.w("BitrateBench", "pwr ${tag()} at=${eventTime.realtimeMs} $playWhenReady reason=$reason")
            }

            private fun tag() = player.currentMediaItem?.localConfiguration?.uri?.query?.substringBefore('&')

            override fun onPlaybackStateChanged(eventTime: EventTime, state: Int) {
                android.util.Log.w("BitrateBench", "state ${tag()} at=${eventTime.realtimeMs} $state pos=${player.currentPosition} buf=${player.bufferedPosition}")
                synchronized(tracks) {
                    if (track.firstFrameAt < 0) return
                    if (state == Player.STATE_BUFFERING && track.stallStartedAt < 0) {
                        track.rebuffers++
                        track.stallStartedAt = eventTime.realtimeMs
                    } else if (state != Player.STATE_BUFFERING && track.stallStartedAt >= 0) {
                        track.stallMs += eventTime.realtimeMs - track.stallStartedAt
                        track.stallStartedAt = -1L
                    }
                }
            }
        }
        listeners[player] = listener
        player.addAnalyticsListener(listener)
    }

    private fun playerViews(view: View): List<PlayerView> = when (view) {
        is PlayerView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { playerViews(view.getChildAt(it)) }
        else -> emptyList()
    }
}

private const val WATCH_MS = 20_000L
private const val FIT_HEADROOM = 1.25
private const val UNCAPPED_LINK_MBPS = 10_000.0
private const val BITS_TO_BYTES = 1_000_000 / 8.0
private const val START_TIMEOUT_MS = 30_000L
private const val POLL_MS = 20L
