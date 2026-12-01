package com.theoriacodex.app.viewer

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaMotionStart
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingLog
import com.theoriacodex.app.diagnostics.MediaTimings
import com.theoriacodex.app.diagnostics.noteMediaDemand
import com.theoriacodex.app.source.requestHeaders
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaStartupBenchmarkTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()
    private val nonce = UUID.randomUUID().toString().take(8)
    private val source = SourceKey.NHENTAI
    private val headers = source.requestHeaders()
    private val media = File(context.cacheDir, "media-bench")
    private val servers = mutableListOf<BenchMediaServer>()
    private lateinit var server: BenchMediaServer

    @Before
    fun startServer() {
        assumeTrue("Pass -e mediaBench true to run the media benchmark", arguments.getString("mediaBench") == "true")
        check(context.packageName == "com.theoriacodex.debug")
        check(File(media, GIF_SMALL_FIRST).isFile) { "Push the benchmark media with scripts/media_bench_device.py" }
        server = newServer()
    }

    @After
    fun stopServers() = servers.forEach(BenchMediaServer::close)

    @Test
    fun gifSmallFirstFrame() = gifStartup("gifSmallFirstFrame", GIF_SMALL_FIRST, "gif_small_first")

    @Test
    fun gifLargeFirstFrame() = gifStartup("gifLargeFirstFrame", GIF_LARGE_FIRST, "gif_large_first")

    @Test
    fun gifOrdinary() = gifStartup("gifOrdinary", GIF_ORDINARY, "gif_ordinary")

    @Test
    fun mp4Faststart() = videoStartup("mp4Faststart", MP4_FASTSTART, "mp4_faststart", moovFirst = true)

    @Test
    fun mp4TrailingMoov() = videoStartup("mp4TrailingMoov", MP4_TRAILING_MOOV, "mp4_trailing_moov", moovFirst = false)

    @Test
    fun hlsDelayedHoster() = runBlocking {
        warmUpCodecs()
        val hosterDelayMs = arguments.getString("mediaBenchHosterDelayMs")?.toLong() ?: DEFAULT_HOSTER_DELAY_MS
        val metrics = JSONObject().put("hls_hoster_delay_ms", hosterDelayMs)
        val diagnostics = JSONObject()
        listOf("hls" to server, "hls_delayed_hoster" to newServer(extraTtfbMs = hosterDelayMs)).forEach { (prefix, host) ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val memory = MemorySampler(scope)
            val start = playVideo(host, HLS_PLAYLIST, watchMs = HLS_WATCH_MS)
            val peak = memory.stop()
            scope.cancel()
            metrics.put("${prefix}_first_byte_ms", start.firstByteMs)
                .put("${prefix}_ttff_ms", start.firstFrameMs).put("${prefix}_first_motion_ms", start.firstMotionMs)
                .put("${prefix}_stall_ms", start.stallMs).put("${prefix}_requests", start.requests)
                .put("${prefix}_wasted_mb", megabytes(start.duplicateBytes))
                .put("${prefix}_peak_rss_mb", megabytes(peak.peakRssBytes))
            diagnostics.put(prefix, start.diagnostics)
        }
        reportMediaBench(instrumentation, "hlsDelayedHoster", metrics.put("diagnostics", diagnostics))
    }

    private fun gifStartup(scenario: String, name: String, prefix: String) = runBlocking {
        val policy = arguments.getString("gifMotionStart")?.let(MediaMotionStart::valueOf) ?: MediaMotionStart.ADAPTIVE_GATE
        ViewerGifMotionStart.chooseForDebug(policy)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val renderThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        try {
            val memory = MemorySampler(scope)
            val timings = MediaTimingLog()
            val demandAt = SystemClock.elapsedRealtime()
            val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, log = timings, demandedAtMs = demandAt)
            val shown = MutableStateFlow<StreamedViewerGif?>(null)
            val load = scope.async { loadStreamedViewerGif(context, url(server, name), source, flowOf(true), start) { shown.value = it } }
            val gif = withTimeout(GIF_TIMEOUT_MS) { shown.filterNotNull().first() }
            val played = withContext(renderThread) { withTimeout(GIF_TIMEOUT_MS) { playFirstLoop(gif, start) } }
            val decodeMs = withContext(renderThread) { decodeEveryFrame(gif, played.bitmap, played.frames) }
            withTimeout(GIF_TIMEOUT_MS) { while (!start.hasLoaded) delay(FRAME_TICK_MS) }
            start.finish()
            val event = timings.snapshot().single().event
            val peak = memory.stop()
            load.cancelAndJoin()
            val served = server.snapshot().optJSONObject("/$name") ?: JSONObject()
            val fileBytes = File(media, name).length()
            File(context.cacheDir, "media-spool").deleteRecursively()
            reportMediaBench(
                instrumentation,
                scenario,
                JSONObject()
                    .put("${prefix}_first_byte_ms", server.firstResponseAt()?.let { it - demandAt })
                    .put("${prefix}_client_first_byte_ms", checkNotNull(event.firstByteMs) { "no client first byte for $name" })
                    .put("${prefix}_ready_ms", checkNotNull(event.loadedMs) { "$name never finished downloading" })
                    .put("${prefix}_first_frame_ms", checkNotNull(event.firstFrameMs))
                    .put("${prefix}_first_motion_ms", checkNotNull(event.firstMotionMs))
                    .put("${prefix}_prefix_frame", event.prefixFrame == true)
                    .put("${prefix}_first_loop_stall_ms", event.stallMs)
                    .put("${prefix}_stall_count", event.stallCount)
                    .put("${prefix}_decode_mb_per_s", decodeMs?.let { (fileBytes / BYTES_PER_MB) / (it / MS_PER_SECOND) })
                    .put("${prefix}_wasted_mb", megabytes((served.optLong("bytes") - fileBytes).coerceAtLeast(0L)))
                    .put("${prefix}_requests", served.optInt("requests"))
                    .put("${prefix}_peak_rss_mb", megabytes(peak.peakRssBytes))
                    .put("${prefix}_peak_heap_delta_mb", megabytes(peak.peakBytes - peak.baselineBytes))
                    .put("diagnostics", JSONObject().put("fileMb", megabytes(fileBytes)).put("frames", played.frames)
                        .put("motionStart", event.motionStart?.name).put("motionRule", gif.motionOpening?.rule?.name).put("motionOpenBytes", gif.motionOpening?.arrivedBytes).put("motionOpenPlayMs", gif.motionOpening?.arrivedPlayMs).put("motionOpenRate", gif.motionOpening?.bytesPerSecond).put("decoder", event.decoder?.name).put("streamRejection", event.streamRejection?.name)
                        .put("connections", server.connectionCount()).put("server", served)),
            )
        } finally {
            renderThread.close()
            scope.cancel()
        }
    }

    private suspend fun playFirstLoop(gif: StreamedViewerGif, start: MediaStart): PlayedLoop {
        val timeline = gif.timeline.filterNotNull().first()
        val bitmap = Bitmap.createBitmap(timeline.width, timeline.height, Bitmap.Config.ARGB_8888)
        val playback = AnimationPlaybackState(timeline.durationMs)
        var rendered = -1
        var stalled = false
        while (true) {
            val now = checkNotNull(gif.timeline.value)
            playback.durationMs = now.durationMs
            val ended = playback.advanceTo(System.nanoTime(), 1f, loop = false, availableUntilMs = now.playableUntilMs, durationFinal = now.complete)
            if (now.stalled(playback.positionMs, playing = true) != stalled) {
                stalled = !stalled
                if (stalled) start.stallStarted() else start.stallEnded()
            }
            val frame = gif.frameAt(playback.positionMs)
            if (frame != rendered && gif.draw(bitmap, frame) != null) {
                if (rendered < 0) start.firstFrame(fromPrefix = gif.partial) else start.firstMotion()
                rendered = frame
            }
            if (ended) return PlayedLoop(bitmap, frame + 1)
            delay(FRAME_TICK_MS)
        }
    }

    private fun decodeEveryFrame(gif: StreamedViewerGif, bitmap: Bitmap, frames: Int): Long? {
        val timeline = gif.timeline.value
        if (timeline?.complete != true) return null
        check(!timeline.stopped) { "the streaming decoder stopped during the first loop" }
        val started = SystemClock.elapsedRealtime()
        var frame = 0
        while (frame < frames && gif.draw(bitmap, frame) != null) frame += 1
        return (SystemClock.elapsedRealtime() - started).takeIf { frame == frames }
    }

    private fun videoStartup(scenario: String, name: String, prefix: String, moovFirst: Boolean) = runBlocking {
        val boxes = topLevelBoxes(File(media, name))
        check((boxes.indexOf("moov") < boxes.indexOf("mdat")) == moovFirst) { "$name has boxes $boxes" }
        warmUpCodecs()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val memory = MemorySampler(scope)
        val start = playVideo(server, name, watchMs = null)
        val peak = memory.stop()
        scope.cancel()
        reportMediaBench(
            instrumentation,
            scenario,
            JSONObject()
                .put("${prefix}_first_byte_ms", start.firstByteMs)
                .put("${prefix}_ttff_ms", start.firstFrameMs)
                .put("${prefix}_first_motion_ms", start.firstMotionMs)
                .put("${prefix}_first_loop_stall_ms", start.stallMs)
                .put("${prefix}_requests", start.requests)
                .put("${prefix}_wasted_mb", megabytes(start.duplicateBytes))
                .put("${prefix}_peak_rss_mb", megabytes(peak.peakRssBytes))
                .put("diagnostics", start.diagnostics.put("boxes", JSONArray(boxes))),
        )
    }

    private suspend fun playVideo(host: BenchMediaServer, name: String, watchMs: Long?): VideoStart {
        val infrastructure = context.videoPlaybackInfrastructure()
        val location = url(host, name)
        host.reset()
        val surface = BenchSurface()
        val frames = FrameTimes()
        val demandAt = SystemClock.elapsedRealtime()
        val (probe, lease) = onMain {
            val lease = infrastructure.viewerVideoPlayerPool.acquire(VideoPlaybackRequest(location, headers))
            lease.player.noteMediaDemand(demandedAtMs = demandAt)
            frames.attach(lease.player)
            PlayerProbe(lease.player, surface.surface).also { probe ->
                probe.attach()
                lease.player.playWhenReady = true
            } to lease
        }
        val firstFrameAt = probe.awaitFirstFrameAt()
        if (watchMs == null) probe.awaitFirstLoopAt() else delay(watchMs)
        val stallMs = onMain { if (watchMs == null) probe.firstLoopRebufferMs else probe.rebufferMsAt(SystemClock.elapsedRealtime()) }
        val firstShown = frames.since(demandAt).firstOrNull()?.second
        val motionAt = frames.since(firstFrameAt).firstOrNull { (_, positionMs) -> positionMs != firstShown }?.first
        val firstByteAt = host.firstResponseAt()
        onMain {
            frames.detach(lease.player)
            probe.detach()
            infrastructure.viewerVideoPlayerPool.recycle(lease)
        }
        surface.close()
        infrastructure.removeCached(location, headers)
        val telemetry = MediaTimings.log.snapshot().lastOrNull { it.event.surface == MediaSurface.VIEWER }?.event
        return VideoStart(
            firstByteMs = firstByteAt?.let { it - demandAt },
            firstFrameMs = firstFrameAt - demandAt,
            firstMotionMs = motionAt?.let { it - demandAt },
            stallMs = stallMs,
            requests = host.snapshot().keys().asSequence().sumOf { host.snapshot().getJSONObject(it).optInt("requests") },
            duplicateBytes = host.snapshot().keys().asSequence().sumOf { host.snapshot().getJSONObject(it).optLong("duplicateBytes") },
            diagnostics = JSONObject().put("connections", host.connectionCount()).put("server", host.snapshot())
                .put("telemetry", telemetry?.toString() ?: JSONObject.NULL),
        )
    }

    private suspend fun warmUpCodecs() {
        val warmUp = newServer()
        val infrastructure = context.videoPlaybackInfrastructure()
        val location = url(warmUp, WARM_UP_CLIP)
        BenchSurface().use { surface ->
            val (probe, lease) = onMain {
                val lease = infrastructure.viewerVideoPlayerPool.acquire(VideoPlaybackRequest(location, headers))
                PlayerProbe(lease.player, surface.surface).also { probe ->
                    probe.attach()
                    lease.player.playWhenReady = true
                } to lease
            }
            probe.awaitFirstFrame()
            onMain {
                probe.detach()
                infrastructure.viewerVideoPlayerPool.recycle(lease)
            }
        }
        infrastructure.removeCached(location, headers)
    }

    private fun newServer(extraTtfbMs: Long = 0L) = BenchMediaServer.fromArguments(media, arguments, extraTtfbMs).also(servers::add)

    private fun url(host: BenchMediaServer, path: String) = "${host.baseUrl}/$path?run=$nonce"

    private suspend fun <T> onMain(block: () -> T): T = withContext(Dispatchers.Main) { block() }

    private class PlayedLoop(val bitmap: Bitmap, val frames: Int)

    private class VideoStart(
        val firstByteMs: Long?,
        val firstFrameMs: Long,
        val firstMotionMs: Long?,
        val stallMs: Long,
        val requests: Int,
        val duplicateBytes: Long,
        val diagnostics: JSONObject,
    )
}

internal fun topLevelBoxes(file: File): List<String> = RandomAccessFile(file, "r").use { handle ->
    buildList {
        var position = 0L
        while (position + BOX_HEADER_BYTES <= handle.length()) {
            handle.seek(position)
            val size32 = handle.readInt().toLong() and UINT32_MASK
            add(ByteArray(4).also(handle::readFully).decodeToString())
            val size = when (size32) {
                1L -> handle.readLong()
                0L -> handle.length() - position
                else -> size32
            }
            if (size < BOX_HEADER_BYTES) break
            position += size
        }
    }
}

private const val GIF_SMALL_FIRST = "startup/gif_small_first.gif"
private const val GIF_LARGE_FIRST = "startup/gif_large_first.gif"
private const val GIF_ORDINARY = "startup/gif_ordinary.gif"
private const val MP4_FASTSTART = "startup/faststart.mp4"
private const val MP4_TRAILING_MOOV = "startup/trailing_moov.mp4"
private const val HLS_PLAYLIST = "startup/hls/index.m3u8"
private const val WARM_UP_CLIP = "clip_4.mp4"
private const val GIF_TIMEOUT_MS = 180_000L
private const val FRAME_TICK_MS = 16L
private const val BYTES_PER_MB = 1_048_576.0
private const val MS_PER_SECOND = 1_000.0
private const val DEFAULT_HOSTER_DELAY_MS = 1_500L
private const val HLS_WATCH_MS = 6_000L
private const val BOX_HEADER_BYTES = 8L
private const val UINT32_MASK = 0xFFFF_FFFFL
