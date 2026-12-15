package com.theoriacodex.app.journeys

import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.theoriacodex.app.DEVICE_WAITS_TAG
import com.theoriacodex.app.FRAME_MS
import com.theoriacodex.app.FrameStepper
import com.theoriacodex.app.fixtures.LoopProof
import com.theoriacodex.app.fixtures.PlayheadReading
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.app.viewer.BenchMediaServer
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ViewerGifStreamingJourneyTest : AppJourneyFixture() {
    private val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "journey-gif-stream").apply {
        mkdirs()
        resolve(GIF_NAME).writeBytes(literalGif(GIF_WIDTH, GIF_HEIGHT, GIF_FRAMES))
    }
    private val gifBytes = root.resolve(GIF_NAME).length()
    private val device by lazy { UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()) }
    private val trace = mutableListOf<String>()
    private val startedAt = SystemClock.uptimeMillis()
    private val frames = FrameStepper(compose)
    private val server = BenchMediaServer(root, bytesPerSecond = BYTES_PER_SECOND, ttfbMs = TTFB_MS, holdUntilReleased = true)

    @After
    fun stopServer() {
        server.close()
        root.deleteRecursively()
    }

    override fun customizePost(index: Int, post: Post): Post {
        if (index != GIF_POST) return post
        val gif = ImageRef("${server.baseUrl}/$GIF_NAME", null, "image/gif")
        return post.copy(
            preview = solidImage("gif-poster", Color.MAGENTA), full = gif, media = listOf(gif),
            width = GIF_WIDTH, height = GIF_HEIGHT, durationMs = GIF_FRAMES * FRAME_DELAY_CS * MS_PER_CENTISECOND,
        )
    }

    @Test
    fun aGifMovesWhileItDownloadsWithNoSpinnerOverItItsTimelineScrubsBeforeTheEndAndItLoopsFromTheSpool_adr_0238() {
        openRecentSearch(RECENT_SEARCH)
        val cardTag = searchCardTestTag(posts.getValue(SourceKey.PIXIV)[GIF_POST].id)
        waitFor("the GIF's search card is laid out", timeoutMillis = DOWNLOAD_TIMEOUT_MS) { compose.onAllNodesWithTag(cardTag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(cardTag, useUnmergedTree = true).performSemanticsAction(SemanticsActions.OnClick)
        waitFor("the Viewer opens on the GIF post") {
            compose.onAllNodes(isSelected()).fetchSemanticsNodes()
                .any { it.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() == "Open post journey-$GIF_POST" }
        }
        poll("the loading thumbnail shows while nothing has arrived") { mediaColour() == Color.MAGENTA }
        server.release()
        val seen = mutableSetOf<Int>()
        val colours = mutableSetOf<Int>()
        poll("the GIF's pixels and position move while its file is still arriving") {
            positionSeconds()?.let(seen::add)
            colours += mediaColour()
            seen.size >= MOVING_SAMPLES && colours.size > MOVING_SAMPLES && servedBytes() < gifBytes
        }
        assertFalse("no spinner sits over the playing GIF", spinnerShown())

        poll("playback reaches well into the arrived frames") {
            (positionSeconds() ?: 0) >= LATE_SECONDS && servedBytes() < gifBytes
        }
        if (shownTimeline() != null) tapMedia()
        tapMedia()
        val (playhead, shownDuration) = checkNotNull(timeLabel())
        val target = (shownDuration * (SCRUB_FRACTION + 1f / SCRUB_NUDGE)).toInt()
        assertTrue("the drag target ${target}s sits behind the playhead ${playhead}s: ${trace.takeLast(TRACE_LENGTH)}", target + 1 < playhead)
        val track = Rect().also { checkNotNull(shownTimeline()).getBoundsInScreen(it) }
        val x = track.left + (track.width() * SCRUB_FRACTION).toInt()
        device.swipe(x, track.centerY(), x + track.width() / SCRUB_NUDGE, track.centerY(), SWIPE_STEPS)
        frames.skipToNow()
        frames.run(FRAME_MS * 2)
        poll("a drag on the timeline lands before the file has finished") { (positionSeconds() ?: playhead) <= target + 1 }
        assertTrue("the drag landed while the file was still arriving: ${trace.takeLast(TRACE_LENGTH)}", servedBytes() < gifBytes)
        assertFalse("no spinner after the drag", spinnerShown())

        poll("the whole file arrives") { servedBytes() >= gifBytes }
        val requestsWhenComplete = requests()
        val fixtureSeconds = (GIF_FRAMES * FRAME_DELAY_CS * MS_PER_CENTISECOND / MS_PER_SECOND).toInt()
        poll("the timeline shows the complete file's ${fixtureSeconds}s duration") { timeLabel()?.second == fixtureSeconds }
        val proof = LoopProof(fixtureSeconds)
        var previous: PlayheadReading? = null
        poll("playback runs to the end of the complete ${fixtureSeconds}s file and then wraps to its start") {
            val (position, duration) = timeLabel() ?: return@poll false
            assertEquals("the complete file's duration: ${trace.takeLast(TRACE_LENGTH)}", fixtureSeconds, duration)
            val reading = PlayheadReading(position, frames.clockAt)
            val loopSeconds = previous?.let { proof.loopLengthSeconds(it, reading) }
            previous = reading
            if (loopSeconds == null) return@poll false
            Log.i(DEVICE_WAITS_TAG, "The GIF wrapped after ${loopSeconds}s of its ${fixtureSeconds}s")
            proof.coversTheFile(loopSeconds).also { whole ->
                assertTrue("the GIF wrapped after ${loopSeconds}s of its ${fixtureSeconds}s: ${trace.takeLast(TRACE_LENGTH)}", whole || loopSeconds > fixtureSeconds)
            }
        }
        val afterWrap = mutableSetOf<Int>()
        poll("the GIF's pixels move again after the wrap") {
            afterWrap += mediaColour()
            afterWrap.size > MOVING_SAMPLES
        }
        assertEquals("the loop plays from the spool without downloading again", requestsWhenComplete, requests())
        assertFalse("no spinner once complete", spinnerShown())
    }

    private fun poll(what: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + DOWNLOAD_TIMEOUT_MS
        while (!condition()) {
            if (SystemClock.uptimeMillis() > deadline) {
                fail("Timed out waiting until $what; served ${servedBytes()} of $gifBytes bytes; progress nodes: ${progressSummary()}; labels: ${allNodes().mapNotNull { it.text ?: it.contentDescription }}; positions: ${trace.takeLast(TRACE_LENGTH)}")
            }
            frames.run(POLL_MS)
        }
    }

    private fun servedBytes(): Long = server.snapshot().optJSONObject("/$GIF_NAME")?.optLong("uniqueBytes") ?: 0L

    private fun requests(): Int = server.snapshot().optJSONObject("/$GIF_NAME")?.optInt("requests") ?: 0

    private fun allNodes(): List<AccessibilityNodeInfo> {
        val found = mutableListOf<AccessibilityNodeInfo>()
        val queue = ArrayDeque(listOfNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow))
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst().apply { refresh() }
            found += node
            repeat(node.childCount) { index -> node.getChild(index)?.let(queue::add) }
        }
        return found
    }

    private fun progressNodes(): List<AccessibilityNodeInfo> =
        allNodes().filter { it.isVisibleToUser && it.className?.toString() in PROGRESS_CLASSES }

    private fun shownTimeline(): AccessibilityNodeInfo? = progressNodes().firstOrNull { !it.indeterminate() }

    private fun timeline(): AccessibilityNodeInfo? = shownTimeline() ?: run {
        tapMedia()
        shownTimeline()
    }

    private fun tapMedia() {
        device.click(device.displayWidth / 2, device.displayHeight / 2)
        frames.run(CHROME_SETTLE_MS)
    }

    private fun positionSeconds(): Int? = timeLabel()?.first

    private fun timeLabel(): Pair<Int, Int>? {
        if (timeline() == null) return null
        val label = allNodes().firstNotNullOfOrNull { node -> TIME_LABEL.matchEntire(node.text?.toString().orEmpty()) }
        trace += "${SystemClock.uptimeMillis() - startedAt}ms (clock ${frames.clockAt}ms) ${servedBytes() / BYTES_PER_KB}k ${label?.value}"
        return label?.destructured?.let { (minutes, seconds, totalMinutes, totalSeconds) ->
            minutes.toInt() * SECONDS_PER_MINUTE + seconds.toInt() to totalMinutes.toInt() * SECONDS_PER_MINUTE + totalSeconds.toInt()
        }
    }

    private fun mediaColour(): Int {
        val screen = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        return screen.getPixel((screen.width * SAMPLE_X_FRACTION).toInt(), screen.height / 2).also { screen.recycle() }
    }

    private fun progressSummary(): List<String> = allNodes().filter { it.className?.toString() in PROGRESS_CLASSES || it.rangeInfo != null }.map { "${it.className} visible=${it.isVisibleToUser} type=${it.rangeInfo?.type} at ${it.rangeInfo?.current} ${Rect().also(it::getBoundsInScreen)}" }

    private fun spinnerShown(): Boolean = progressNodes().any { it.indeterminate() }

    private fun AccessibilityNodeInfo.indeterminate(): Boolean =
        rangeInfo.let { it == null || it.type == AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INDETERMINATE }

    private fun literalGif(width: Int, height: Int, frames: Int): ByteArray = ByteArrayOutputStream().apply {
        write("GIF89a".toByteArray())
        writeShort(width)
        writeShort(height)
        write(byteArrayOf(0xF7.toByte(), 0, 0))
        repeat(PALETTE_SIZE) { i -> write(byteArrayOf((i * 37).toByte(), (i * 91).toByte(), (i * 151).toByte())) }
        write(byteArrayOf(0x21, 0xFF.toByte(), 0x0B) + "NETSCAPE2.0".toByteArray() + byteArrayOf(3, 1, 0, 0, 0))
        repeat(frames) { frame ->
            write(byteArrayOf(0x21, 0xF9.toByte(), 4, 4))
            writeShort(FRAME_DELAY_CS)
            write(byteArrayOf(0, 0, 0x2C))
            writeShort(0)
            writeShort(0)
            writeShort(width)
            writeShort(height)
            write(byteArrayOf(0, LZW_MIN_CODE_SIZE.toByte()))
            val data = literalLzw(frame % PALETTE_SIZE, width * height)
            for (start in data.indices step MAX_SUB_BLOCK) {
                val length = minOf(MAX_SUB_BLOCK, data.size - start)
                write(length)
                write(data, start, length)
            }
            write(0)
        }
        write(0x3B)
    }.toByteArray()

    private fun ByteArrayOutputStream.writeShort(value: Int) {
        write(value and 0xFF)
        write(value shr 8 and 0xFF)
    }

    private fun literalLzw(index: Int, pixels: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var bits = 0L
        var count = 0
        fun code(value: Int) {
            bits = bits or (value.toLong() shl count)
            count += CODE_BITS
            while (count >= Byte.SIZE_BITS) {
                out.write((bits and 0xFF).toInt())
                bits = bits ushr Byte.SIZE_BITS
                count -= Byte.SIZE_BITS
            }
        }
        var remaining = pixels
        while (remaining > 0) {
            code(CLEAR_CODE)
            repeat(minOf(LITERAL_RUN, remaining)) { code(index) }
            remaining -= LITERAL_RUN
        }
        code(END_CODE)
        if (count > 0) out.write((bits and 0xFF).toInt())
        return out.toByteArray()
    }

    private companion object {
        const val GIF_POST = 4
        const val RECENT_SEARCH = "Streaming GIF"
        const val GIF_NAME = "stream.gif"
        const val GIF_WIDTH = 320
        const val GIF_HEIGHT = 240
        const val GIF_FRAMES = 120
        const val FRAME_DELAY_CS = 10
        const val MS_PER_CENTISECOND = 10L
        const val MS_PER_SECOND = 1_000L
        const val BYTES_PER_SECOND = 150_000L
        const val TTFB_MS = 100L
        const val DOWNLOAD_TIMEOUT_MS = 120_000L
        const val MOVING_SAMPLES = 3
        const val LATE_SECONDS = 3
        const val SECONDS_PER_MINUTE = 60
        val TIME_LABEL = Regex("""(\d+):(\d{2}) / (\d+):(\d{2})""")
        const val SAMPLE_X_FRACTION = 0.3f
        const val BYTES_PER_KB = 1_000L
        const val TRACE_LENGTH = 80
        const val SCRUB_FRACTION = 0.1f
        const val SCRUB_NUDGE = 20
        const val SWIPE_STEPS = 10
        const val POLL_MS = 480L
        const val CHROME_SETTLE_MS = 500L
        val PROGRESS_CLASSES = setOf("android.widget.ProgressBar", "android.widget.SeekBar")
        const val PALETTE_SIZE = 256
        const val LZW_MIN_CODE_SIZE = 8
        const val CLEAR_CODE = 256
        const val END_CODE = 257
        const val CODE_BITS = 9
        const val LITERAL_RUN = 250
        const val MAX_SUB_BLOCK = 255
    }
}
