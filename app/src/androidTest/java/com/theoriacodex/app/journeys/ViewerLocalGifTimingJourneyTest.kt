package com.theoriacodex.app.journeys

import android.graphics.Color
import com.theoriacodex.app.diagnostics.MediaDecoder
import com.theoriacodex.app.diagnostics.MediaTimings
import com.theoriacodex.domain.model.Post
import org.junit.Test

class ViewerLocalGifTimingJourneyTest : AppJourneyFixture() {
    private val earlierRecords = MediaTimings.log.snapshot().toSet()

    override fun customizePost(index: Int, post: Post): Post {
        if (index != GIF_POST) return post
        val gif = fixtureMedia("local.gif", "image/gif", literalGif(GIF_SIZE, GIF_SIZE, GIF_FRAMES))
        return post.copy(preview = solidImage("gif-poster", Color.MAGENTA), full = gif, media = listOf(gif))
    }

    @Test
    fun aLocalGifRecordsItsFirstFrameAndFirstMotionThroughTheStreamingDecoder_adr_0336() {
        openSearchPost(GIF_POST, RECENT_SEARCH)
        val shown = mutableSetOf<Int>()
        waitFor(
            "the Viewer's local GIF moves through $MOVING_FRAMES frames", timeoutMillis = SLOW_EMULATOR_WAIT_MS,
            diagnostics = { "saw ${shown.map(Integer::toHexString)}" }, clockStepMillis = LITERAL_GIF_FRAME_MS,
        ) {
            viewerMediaColour().takeIf { it in GIF_COLOURS }?.let(shown::add)
            shown.size >= MOVING_FRAMES
        }
        pressSystemBack()
        waitFor(
            "the closed GIF's record has a first frame and a first motion from the streaming decoder", timeoutMillis = SLOW_EMULATOR_WAIT_MS,
            diagnostics = { MediaTimings.log.report() },
        ) {
            MediaTimings.log.snapshot().any { record ->
                record !in earlierRecords && record.event.decoder == MediaDecoder.STREAMING &&
                    record.event.firstFrameMs != null && record.event.firstMotionMs != null
            }
        }
    }

    private companion object {
        const val RECENT_SEARCH = "journey:local-gif-timing"
        const val GIF_POST = 0
        const val GIF_SIZE = 160
        const val GIF_FRAMES = 20
        const val SLOW_EMULATOR_WAIT_MS = 30_000L
        const val MOVING_FRAMES = 3
        val GIF_COLOURS = (1 until GIF_FRAMES).map(::literalGifColour).toSet()
    }
}
