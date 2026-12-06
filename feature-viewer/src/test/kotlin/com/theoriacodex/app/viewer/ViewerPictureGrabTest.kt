package com.theoriacodex.app.viewer

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.domain.coroutines.SoleJob
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerPictureGrabTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(20)

    private val key = ViewerMediaKey(EPISODE.id, 0)

    private fun frame(positionMs: Long = 5_000L) =
        ViewerResumeFrame(positionMs, 600_000L, Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).asImageBitmap())

    @Test fun `a frame grab takes the playing episode's own capture and keeps nothing as a resume frame (ADR 0181)`() = runTest {
        val positions = ViewerVideoPositions(ViewerSeries.Watching())
        positions.retainAround(listOf(EPISODE.id), 0)
        positions.save(key, 5_000L)
        val captured = frame()
        positions.offerLeavingFrame(key) { deliver -> deliver(captured) }

        assertSame(captured.image, positions.grabFrame(key))
        assertNull(positions.resumeFrame(key))
        assertEquals(5_000L, positions.position(key))
    }

    @Test fun `no frame comes back without an offer for that episode, or when the capture never answers (ADR 0181)`() = runTest {
        val positions = ViewerVideoPositions(ViewerSeries.Watching())
        assertNull(positions.grabFrame(key))
        positions.offerLeavingFrame(ViewerMediaKey(PostId(SourceKey.IWARA, "other"), 0)) { deliver -> deliver(frame()) }
        assertNull(positions.grabFrame(key))
        positions.offerLeavingFrame(key) { }
        val waiting = async { positions.grabFrame(key) }
        advanceTimeBy(2_001L)
        assertNull(waiting.await())
    }

    @Test fun `a capture that answers after the player replaced its offer is dropped (ADR 0181)`() = runTest {
        val positions = ViewerVideoPositions(ViewerSeries.Watching())
        var answer: ((ViewerResumeFrame) -> Unit)? = null
        val offer = positions.offerLeavingFrame(key) { deliver -> answer = deliver }
        val waiting = async { positions.grabFrame(key) }
        runCurrent()
        offer.close()
        positions.offerLeavingFrame(key) { }
        answer?.invoke(frame())
        advanceTimeBy(2_001L)
        assertNull(waiting.await())
    }

    @Test fun `a second tap replaces a grab still capturing, and only the second picture is looked up (ADR 0246)`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val first = CompletableDeferred<Bitmap?>()
        val looked = mutableListOf<ByteArray>()
        val failures = mutableListOf<String>()
        val pageOne = chapterPage("page-1")
        val pageTwo = chapterPage("page-2")
        val pages = mutableMapOf(pageOne to first)
        val grabber = ViewerPictureGrabber(
            SoleJob(scope),
            page = { _, media -> pages.getValue(media).await() },
            frame = { null },
            lookUp = { looked += it },
            failed = { failures += it },
            encoding = dispatcher,
        )
        val reading = ViewerSeries.Reading(GalleryReadingMode.LEFT_TO_RIGHT)
        grabber.grab(reading, CHAPTER, pageOne)
        scope.runCurrent()
        pages[pageTwo] = CompletableDeferred(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))
        grabber.grab(reading, CHAPTER, pageTwo)
        first.complete(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))
        scope.runCurrent()

        assertEquals(1, looked.size)
        assertTrue(failures.isEmpty())
    }

    @Test fun `a frame that cannot be captured says so instead of looking anything up`() {
        val scope = TestScope(StandardTestDispatcher())
        val failures = mutableListOf<String>()
        val asked = mutableListOf<ViewerMediaKey>()
        val grabber = ViewerPictureGrabber(SoleJob(scope), page = { _, _ -> null }, frame = { asked += it; null }, lookUp = {}, failed = { failures += it })
        grabber.grab(ViewerSeries.Watching(), EPISODE, null)
        grabber.grab(ViewerSeries.Reading(GalleryReadingMode.LEFT_TO_RIGHT), CHAPTER, CHAPTER.media.first())
        scope.runCurrent()
        assertEquals(listOf("Couldn't capture this page"), failures)
        grabber.grab(ViewerSeries.Watching(), EPISODE, null)
        scope.runCurrent()
        assertEquals(listOf(key), asked)
        assertEquals("Couldn't capture this frame", failures.last())
    }

    @Test fun `a page grab reads only that page's own addresses, never the series cover (ADR 0246)`() {
        val first = chapterPage("page-1")
        val chapter = CHAPTER.copy(media = listOf(first, chapterPage("page-2")))
        val locations = pageGrabLocations(chapter, first)
        assertTrue(locations.isNotEmpty())
        assertTrue(locations.none { "cover" in it })
        assertTrue(pageGrabLocations(chapter, chapter.media[1]).all { "page-2" in it })
        assertTrue(pageGrabLocations(chapter, COVER).isEmpty())
    }

    private companion object {
        val COVER = ImageRef("https://cdn.test/cover.jpg", null, "image/jpeg")

        fun chapterPage(name: String) = ImageRef("https://pages.test/$name.jpg", null, "image/jpeg")

        val CHAPTER = Post(
            id = PostId(SourceKey.parseOrThrow("custom_mihon_1"), "chapter-1"), preview = COVER, full = COVER, media = listOf(chapterPage("page-1")),
            pageUrl = null, width = null, height = null, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null,
            createdAtEpochMs = null,
        )
        val EPISODE = CHAPTER.copy(id = PostId(SourceKey.parseOrThrow("custom_aniyomi_1"), "episode-1"), media = emptyList())
    }
}
