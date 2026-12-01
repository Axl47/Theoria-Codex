package com.theoriacodex.app.viewer

import coil.decode.DataSource
import com.theoriacodex.app.diagnostics.MediaKind
import com.theoriacodex.app.diagnostics.MediaMotionStart
import com.theoriacodex.app.diagnostics.MediaStart
import com.theoriacodex.app.diagnostics.MediaStreamRejection
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingLog
import com.theoriacodex.app.diagnostics.MediaTraceWriter
import java.lang.ref.WeakReference
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ViewerGifRecordTest {
    @Test
    fun `random publishes, rejections, Movie take-overs, restarts, failed attempts and fallback paints keep every display-record invariant (ADR 0227, 0238)`() {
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
    fun `an owner token tells the streamed player and its Movie apart and keeps neither reachable (ADR 0238)`() {
        val player = FakeSpool(ByteArray(0)).gif(MediaMotionStart.INSTANT)
        assertNotEquals(player.owner, ViewerGifDecoded(Any(), player.source).owner)
        val owned = listOf(
            weaklyOwned { FakeSpool(ByteArray(0)).gif(MediaMotionStart.INSTANT).let { it to it.owner } },
            weaklyOwned { ViewerGifDecoded.local(Any()).let { it to it.owner } },
        )

        owned.forEach { (player, owner) ->
            repeat(GC_ATTEMPTS) { if (player.get() != null) { System.gc(); Thread.sleep(10L) } }
            assertNull("$owner kept its player alive", player.get())
        }
    }

    private fun weaklyOwned(create: () -> Pair<Any, ViewerGifOwner>): Pair<WeakReference<Any>, ViewerGifOwner> =
        create().let { (player, owner) -> WeakReference(player) to owner }

    private class Candidate(val source: ViewerGifSource) {
        var streamed = true
        var rejected = false
        var movie = false
        var hadMovie = false
        var movieFrame = 0
    }

    private class RecordRun(seed: Long) {
        val steps = mutableListOf<String>()
        private val random = Random(seed)
        private var now = 0L
        private val log = MediaTimingLog()
        private val start = MediaStart(MediaKind.GIF, MediaSurface.VIEWER, clock = { now }, log = log, trace = NoTrace, demandedAtMs = 0L)
        private val record = ViewerGifRecord(start)
        private val candidates = mutableListOf<Candidate>()
        private val counted = HashMap<Pair<ViewerGifSource, Boolean>, Int>()
        private var rejection: MediaStreamRejection? = null
        private var firstFrameAt: Long? = null
        private var firstMotionAt: Long? = null
        private var attempts = 0L

        fun play() {
            candidate()
            repeat(OPERATIONS) {
                now += 1
                step()
                assertEquals("stream rejection", rejection, start.streamRejection)
            }
            start.finish()
            val event = log.snapshot().single().event
            assertEquals("first frame", firstFrameAt, event.firstFrameMs)
            assertEquals("first motion", firstMotionAt, event.firstMotionMs)
        }

        private fun step() {
            val picked = candidates.random(random)
            when (random.nextInt(WEIGHTS)) {
                in 0..3 -> streamedPublish(picked)
                4 -> moviePublish(picked)
                5 -> reject(picked)
                6 -> movieTakesOver(picked)
                7 -> restart(picked)
                8 -> attemptFails(picked.source.attempt)
                9 -> candidate()
                10 -> if (random.nextInt(FALLBACK_ODDS) == 0) fallback() else streamedPublish(picked)
            }
        }

        private fun streamedPublish(candidate: Candidate) {
            val index = random.nextInt(FRAMES)
            steps += "streamed ${candidate.source} frame $index${if (candidate.streamed) "" else " after its canvas left"}"
            val accepted = record.streamedWriter(candidate.source).publish(index, partial = false)
            assertEquals("a streamed frame counts exactly while its canvas is mounted", candidate.streamed, accepted)
            if (accepted) count(candidate.source, streamed = true, index)
        }

        private fun moviePublish(candidate: Candidate) {
            if (!candidate.hadMovie) return
            candidate.movieFrame += random.nextInt(2)
            steps += "movie ${candidate.source} frame ${candidate.movieFrame}${if (candidate.movie) "" else " without a mounted canvas"}"
            val accepted = record.movieWriter(candidate.source).publish(candidate.movieFrame, partial = false)
            assertEquals("a Movie frame counts exactly while its canvas is mounted", candidate.movie, accepted)
            if (accepted) count(candidate.source, streamed = false, candidate.movieFrame)
        }

        private fun count(source: ViewerGifSource, streamed: Boolean, frame: Int) {
            val previous = counted.put(source to streamed, frame)
            when {
                firstFrameAt == null -> firstFrameAt = now
                firstMotionAt == null && previous != null && previous != frame -> firstMotionAt = now
            }
        }

        private fun reject(candidate: Candidate) {
            if (!candidate.streamed) return
            steps += "streaming rejects ${candidate.source}"
            rejection = if (counted.containsKey(candidate.source to true)) MediaStreamRejection.AFTER_FIRST_FRAME else MediaStreamRejection.BEFORE_FIRST_FRAME
            record.rejected(candidate.source)
            candidate.streamed = false
            candidate.rejected = true
        }

        private fun movieTakesOver(candidate: Candidate) {
            if (!candidate.rejected || candidate.movie || candidates.any { it.movie } || closed(candidate.source)) return
            steps += "Movie takes over ${candidate.source}"
            candidate.movie = true
            candidate.hadMovie = true
        }

        private fun restart(candidate: Candidate) {
            if (closed(candidate.source) || candidate.movie || !candidate.streamed && !candidate.rejected) return
            steps += "restart ${candidate.source}"
            if (candidate.rejected) {
                record.streaming()
                rejection = null
            } else {
                record.retire(candidate.source)
            }
            candidate.streamed = false
            candidate.rejected = false
            candidates += Candidate(ViewerGifSource(candidate.source.attempt, candidate.source.transferId + 1))
        }

        private fun attemptFails(attempt: Long) {
            steps += "attempt $attempt fails"
            record.retireAttempt(attempt)
            candidates.filter { it.source.attempt == attempt }.forEach(::unmount)
            failedAttempts += attempt
        }

        private val failedAttempts = HashSet<Long>()
        private var fallbackShown = false

        private fun closed(source: ViewerGifSource) = fallbackShown || source.attempt in failedAttempts

        private fun candidate() {
            if (attempts >= MAX_ATTEMPTS || fallbackShown) return
            attempts += 1
            record.streaming()
            rejection = null
            candidates += Candidate(ViewerGifSource(attempts, 1L))
            steps += "candidate $attempts"
        }

        private fun fallback() {
            if (fallbackShown) return
            steps += "Coil fallback paints"
            record.fallbackShown(DataSource.NETWORK)
            fallbackShown = true
            candidates.forEach(::unmount)
            if (firstFrameAt == null) firstFrameAt = now
        }

        private fun unmount(candidate: Candidate) {
            candidate.streamed = false
            candidate.rejected = false
            candidate.movie = false
        }
    }

    private object NoTrace : MediaTraceWriter {
        override fun begin(name: String, cookie: Int) = Unit
        override fun end(name: String, cookie: Int) = Unit
        override fun endAbandoned(name: String, cookie: Int) = Unit
        override fun endUnmeasured(name: String, cookie: Int) = Unit
    }

    private companion object {
        const val FRAMES = 6
        const val SEEDS = 400L
        const val OPERATIONS = 80
        const val WEIGHTS = 11
        const val MAX_ATTEMPTS = 4L
        const val FALLBACK_ODDS = 8
        const val STEPS_SHOWN = 12
        const val GC_ATTEMPTS = 100
    }
}
