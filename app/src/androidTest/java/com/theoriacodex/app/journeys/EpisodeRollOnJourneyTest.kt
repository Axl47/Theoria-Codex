package com.theoriacodex.app.journeys

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.PixelCopy
import android.view.Window
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import com.theoriacodex.app.fixtures.series.FixtureSeries
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeRollOnJourneyTest : SeriesJourneyFixture() {
    private val watcher = HandlerThread("screen-watcher").apply { start() }

    @After fun stopWatching() {
        watcher.quitSafely()
        FixtureSeries.animeInSeasons = false
    }

    @Test
    fun anEpisodeThatIsReadyFollowsThePreviousOneWithoutABlackFlashOrACircle_adr_0228() {
        FixtureSeries.animeInSeasons = true
        val first = FixtureSeries.seasonEpisodes.last()
        io {
            checkNotNull(container.series).repository.store(FixtureSeries.anime, FixtureSeries.seasonEpisodes)
            checkNotNull(container.series).repository.recordProgress(FixtureSeries.anime.id, first.address, LEFT_AT_MS, LENGTH_MS, null)
        }
        launch()
        openFixtureEpisode()
        waitFor("the first episode plays near its end", timeoutMillis = 30_000) { (timelineFraction() ?: 0f) > ENDING }
        repeat(2) { activate(compose.onNodeWithTag("viewer-center-playback")) }
        val left = checkNotNull(timelineFraction()).let { LENGTH_MS - (it * LENGTH_MS).toLong() }
        mediaAction("Hide controls")
        waitFor("the controls leave the screen") { !compose.onNodeWithContentDescription("Next episode").isDisplayed() }
        val looks = CopyOnWriteArrayList<Look>()
        scenario.onActivity { watch(it.window, looks) }
        waitFor("the first episode ends and the second plays", timeoutMillis = left + 10_000L) {
            looks.isNotEmpty() && looks.last().atMs - looks.first().atMs > left + PLAYS_ON_MS
        }
        val seen = looks.toList()
        mediaAction("Show controls")
        waitFor("the second episode is on screen") { compose.onNode(hasText("Season 2", substring = true)).isDisplayed() }

        val playing = seen.maxOf { it.video }
        assertTrue("the video never filled the middle of the screen: $playing", playing > PLAYING)
        assertEquals("the video left the middle of the screen", emptyList<Look>(), seen.dropWhile { it.video < playing }.filter { it.video < playing * STEADY })
    }

    private fun watch(window: Window, looks: MutableList<Look>) {
        val handler = Handler(watcher.looper)
        val view = window.decorView
        val middle = Rect(view.width / 2 - REACH, view.height / 2 - REACH, view.width / 2 + REACH, view.height / 2 + REACH)
        val picture = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(SIDE * SIDE)
        fun look() {
            PixelCopy.request(window, middle, picture, { result ->
                if (result == PixelCopy.SUCCESS) {
                    picture.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE)
                    looks += Look(SystemClock.uptimeMillis(), pixels.count { Color.blue(it) in 90..220 && Color.red(it) < 80 && Color.green(it) in 40..120 } / pixels.size.toFloat())
                }
                handler.postDelayed(::look, LOOK_EVERY_MS)
            }, handler)
        }
        handler.post(::look)
    }

    private data class Look(val atMs: Long, val video: Float)

    private companion object {
        const val LEFT_AT_MS = 24_000L
        const val LENGTH_MS = 30_000L
        const val ENDING = 0.8f
        const val PLAYS_ON_MS = 2_000L
        const val LOOK_EVERY_MS = 4L
        const val PLAYING = 0.8f
        const val STEADY = 0.95f
        const val REACH = 80
        const val SIDE = 16
    }
}
