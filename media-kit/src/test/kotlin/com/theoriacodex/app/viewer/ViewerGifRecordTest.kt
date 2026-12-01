package com.theoriacodex.app.viewer

import coil.decode.DataSource
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaMotionStart
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStreamRejection
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingLog
import com.theoriacodex.app.diagnostics.MediaTraceWriter
import com.theoriacodex.app.media.gif.FrameOptions
import com.theoriacodex.app.media.gif.decodeAll
import com.theoriacodex.app.media.gif.randomGif
import com.theoriacodex.app.media.spool.SpoolOutcome
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerGifRecordTest {
    private val bytes = randomGif(43, 20, 14, FRAMES, 16, FrameOptions(disposals = listOf(0, 1, 2))).encode()
    private val played = decodeAll(bytes)

    @Test
    fun `random publishes, retirements, stops, preview decodes, fallback paints and restarts keep every display-record invariant (ADR 0227, 0238)`() {
        (0L until SEEDS).forEach { seed ->
            val run = RecordRun(seed)
            try {
                run.play()
            } catch (failure: AssertionError) {
                throw AssertionError("seed $seed after ${run.steps.takeLast(STEPS_SHOWN)}", failure)
            }
        }
    }

    @Test
    fun `a rejection before frame 1 stays one when Movie from the same candidate and transfer paints (ADR 0227, 0238)`() {
        val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = { 0L }, log = MediaTimingLog(), trace = NoTrace, demandedAtMs = 0L)
        val record = ViewerGifRecord<Painted>(start)
        val source = ViewerGifSource(1L, 1L)

        record.rejected(source)
        record.retireStreamed(source)
        record.streamedWriter(source).publish(Painted(source, 0), 0, partial = false)
        record.movieWriter(source).publish(Painted(source, 1), 0, partial = false)

        assertEquals(MediaStreamRejection.BEFORE_FIRST_FRAME, start.streamRejection)
        assertEquals(Painted(source, 1), record.frameFor(source))
    }

    private data class Painted(val source: ViewerGifSource, val serial: Int)

    private class Player(val source: ViewerGifSource, val gif: StreamedViewerGif) {
        var stopped = false
    }

    private inner class RecordRun(seed: Long) {
        val steps = mutableListOf<String>()
        private val random = Random(seed)
        private var now = 0L
        private val log = MediaTimingLog()
        private val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = { now }, log = log, trace = NoTrace, demandedAtMs = 0L)
        private val record = ViewerGifRecord<Painted>(start)
        private val players = mutableListOf<Player>()
        private val retiredSources = HashSet<ViewerGifSource>()
        private val retiredAttempts = HashSet<Long>()
        private val retiredStreams = HashSet<ViewerGifSource>()
        private val holds = HashMap<ViewerGifSource, Int>()
        private val lastIndex = HashMap<Pair<ViewerGifSource, Boolean>, Int>()
        private val movieFrames = HashMap<ViewerGifSource, Int>()
        private var fallback = false
        private var framed = false
        private var shown: Painted? = null
        private var shownIndex: Int? = null
        private var firstFrameAt: Long? = null
        private var firstMotionAt: Long? = null
        private var serial = 0
        private var attempts = 0L

        fun play() {
            candidate()
            repeat(OPERATIONS) {
                now += 1
                step()
                checkInvariants()
            }
            start.finish()
            val event = log.snapshot().single().event
            assertEquals("first frame", firstFrameAt, event.firstFrameMs)
            assertEquals("first motion", firstMotionAt, event.firstMotionMs)
        }

        private fun step() {
            val player = players.random(random)
            when (random.nextInt(WEIGHTS)) {
                in 0..2 -> mainPublish(player, inFlight = random.nextInt(4) == 0)
                in 3..4 -> previewDecode(player)
                5 -> stop(player)
                6 -> moviePublish(player)
                7 -> retireStreamed(player)
                8 -> restart(player)
                9 -> retireAttempt(player.source.attempt)
                10 -> candidate()
                11 -> if (random.nextInt(FALLBACK_ODDS) == 0) fallback() else previewDecode(player)
            }
        }

        private fun candidate() {
            if (attempts >= MAX_ATTEMPTS) return
            attempts += 1
            players += newPlayer(attempts, 1L)
            steps += "candidate $attempts"
        }

        private fun newPlayer(attempt: Long, transferId: Long): Player {
            val spool = FakeSpool(bytes, transferId)
            spool.arrive(bytes.size.toLong(), SpoolOutcome.Complete)
            val gif = spool.gif(MediaMotionStart.INSTANT, attempt = attempt)
            gif.offer(spool.view, current = true)
            return Player(gif.source, gif)
        }

        private fun mainPublish(player: Player, inFlight: Boolean) {
            val requested = random.nextInt(FRAMES)
            val index = holds[player.source]?.takeUnless { inFlight } ?: requested
            steps += "main ${player.source} frame $index${if (inFlight) " in flight" else ""}"
            write(player.source, streamed = true, index)
        }

        private fun moviePublish(player: Player) {
            val index = movieFrames.merge(player.source, random.nextInt(2), Int::plus) ?: 0
            steps += "movie ${player.source} frame $index"
            write(player.source, streamed = false, index)
        }

        private fun write(source: ViewerGifSource, streamed: Boolean, index: Int) {
            val painted = Painted(source, serial++)
            if (streamed) record.streamedWriter(source).publish(painted, index, partial = false)
            else record.movieWriter(source).publish(painted, index, partial = false)
            val live = !fallback && source !in retiredSources && source.attempt !in retiredAttempts &&
                !(streamed && source in retiredStreams) && !(streamed && holds[source].let { it != null && it != index })
            if (!live) return
            val previous = lastIndex.put(source to streamed, index)
            shown = painted
            shownIndex = index.takeIf { streamed }
            if (!framed) {
                framed = true
                if (firstFrameAt == null) firstFrameAt = now
            } else if (previous != null && previous != index && firstMotionAt == null) {
                firstMotionAt = now
            }
        }

        private fun previewDecode(player: Player) {
            val frame = random.nextInt(FRAMES)
            steps += "preview ${player.source} frame $frame"
            player.gif.decodeFrame(frame)
        }

        private fun stop(player: Player) {
            if (player.stopped || !live(player.source)) return
            val expected = shownIndex.takeIf { shown?.source == player.source } ?: 0
            steps += "stop ${player.source}"
            record.stop(player.gif)
            player.stopped = true
            holds[player.source] = expected
            assertArrayEquals("held frame", played[expected].pixels, player.gif.decodeFrame(random.nextInt(FRAMES)))
        }

        private fun retireStreamed(player: Player) {
            steps += "drop streamed ${player.source}"
            record.retireStreamed(player.source)
            retiredStreams += player.source
        }

        private fun restart(player: Player) {
            if (!live(player.source)) return
            steps += "restart ${player.source}"
            record.retire(player.source)
            retiredSources += player.source
            players += newPlayer(player.source.attempt, player.source.transferId + 1)
        }

        private fun retireAttempt(attempt: Long) {
            steps += "attempt $attempt fails"
            record.retireAttempt(attempt)
            retiredAttempts += attempt
        }

        private fun fallback() {
            if (fallback) return
            steps += "fallback paints"
            record.fallbackShown(DataSource.NETWORK)
            fallback = true
            if (firstFrameAt == null) firstFrameAt = now
        }

        private fun live(source: ViewerGifSource) = !fallback && source !in retiredSources && source.attempt !in retiredAttempts

        private fun checkInvariants() {
            val kept = shown?.takeIf { live(it.source) }
            assertSame("displayed frame", kept, record.latest.value?.frame)
            players.forEach { player ->
                record.frameFor(player.source)?.let { assertEquals("canvas of ${player.source}", player.source, it.source) }
            }
            if (kept != null) assertTrue(kept.source !in retiredSources && kept.source.attempt !in retiredAttempts)
        }
    }

    private object NoTrace : MediaTraceWriter {
        override fun begin(name: String, cookie: Int) = Unit
        override fun end(name: String, cookie: Int) = Unit
        override fun endAbandoned(name: String, cookie: Int) = Unit
        override fun endUnmeasured(name: String, cookie: Int) = Unit
    }

    private companion object {
        const val FRAMES = 10
        const val SEEDS = 400L
        const val OPERATIONS = 80
        const val WEIGHTS = 12
        const val MAX_ATTEMPTS = 4L
        const val FALLBACK_ODDS = 8
        const val STEPS_SHOWN = 12
    }
}
