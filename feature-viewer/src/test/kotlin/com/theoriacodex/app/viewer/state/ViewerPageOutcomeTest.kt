package com.theoriacodex.app.viewer.state

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerPageOutcomeTest {
    private val identity = ViewerSessionIdentity(value = "outcome", queryHash = "query")
    private val first = post("first", ref("video/mp4", "first.mp4"))
    private val second = post("second", ref("video/mp4", "second.mp4"))
    private val key = ViewerMediaKey(second.id, 0)
    private val error = ViewerMediaError.Recoverable(key, "Could not play video")

    @Test
    fun `a page that failed to load before it was selected shows its error once selected (ADR 0178)`() {
        val swiping = opened().failed()
        assertNull(swiping.mediaError)
        assertTrue(swiping.controls.playback.playing)

        val arrived = swiping.act(ViewerAction.SelectPage(1))

        assertEquals(error, arrived.mediaError)
        assertFalse(arrived.controls.playback.playing)
    }

    @Test
    fun `swiping away from a failed page and back shows the failure again (ADR 0178)`() {
        val failed = opened().act(ViewerAction.SelectPage(1)).failed()
        assertEquals(error, failed.mediaError)

        val away = failed.act(ViewerAction.SelectPage(0))
        assertNull(away.mediaError)
        assertEquals(error, away.act(ViewerAction.SelectPage(1)).mediaError)
    }

    @Test
    fun `a page that failed and then loaded shows no error when selected (ADR 0178)`() {
        val arrived = opened().failed().act(ViewerAction.MediaReady(identity, key, 0L)).act(ViewerAction.SelectPage(1))

        assertNull(arrived.mediaError)
        assertTrue(arrived.currentMedia!!.ready)
        assertTrue(arrived.controls.playback.playing)
    }

    @Test
    fun `a failure from an older load is not kept (ADR 0178)`() {
        val opened = opened()
        assertEquals(opened, opened.act(ViewerAction.MediaFailed(identity, error, loadGeneration = 5L)))
        assertNull(opened.act(ViewerAction.MediaFailed(identity, error, loadGeneration = 5L)).act(ViewerAction.SelectPage(1)).mediaError)
    }

    @Test
    fun `Retry forgets the kept failure (ADR 0178)`() {
        val retried = opened().failed().act(ViewerAction.SelectPage(1)).act(ViewerAction.RetryMedia)

        assertNull(retried.mediaError)
        assertNull(retried.act(ViewerAction.SelectPage(0)).act(ViewerAction.SelectPage(1)).mediaError)
    }

    @Test
    fun `choosing another episode stream forgets the old stream's failure (ADR 0178)`() {
        val chosen = opened().act(ViewerAction.SelectPage(1)).failed().act(ViewerAction.ChooseStream("B"))

        assertNull(chosen.mediaError)
        assertNull(chosen.act(ViewerAction.SelectPage(0)).act(ViewerAction.SelectPage(1)).mediaError)
    }

    @Test
    fun `streams that join late keep a page's failure unless the Viewer switches to one of them (ADR 0178)`() {
        val episode = post("second", streams("B"))
        val joined = ViewerAction.ResolutionCompleted(identity, post("second", streams("A", "B")))
        val opened = createViewerUiState(identity, listOf(first, episode), requiresResolution = { it.id == episode.id })
            .act(ViewerAction.ResolutionCompleted(identity, episode)).act(ViewerAction.SelectPage(1))

        val switched = opened.failed().act(joined)
        assertEquals("A", switched.controls.episode.streamLabelFor(key))
        assertNull(switched.act(ViewerAction.SelectPage(0)).act(ViewerAction.SelectPage(1)).mediaError)

        val picked = opened.act(ViewerAction.ChooseStream("B")).failed().act(joined)
        assertEquals("B", picked.controls.episode.streamLabelFor(key))
        assertEquals(error, picked.act(ViewerAction.SelectPage(0)).act(ViewerAction.SelectPage(1)).mediaError)
    }

    @Test
    fun `a page whose lookup failed for good shows that again when selected later (ADR 0178)`() {
        val standIn = post("second")
        val early = opened(standIn).lookupFailed(recoverable = false)
        assertNull(early.mediaError)
        val painted = early.act(ViewerAction.MediaReady(identity, key, 0L))
        val whileShown = opened(standIn).act(ViewerAction.SelectPage(1)).lookupFailed(recoverable = false)

        for (state in listOf(early, painted, whileShown.act(ViewerAction.SelectPage(0)))) {
            assertEquals(whileShown.mediaError, state.act(ViewerAction.SelectPage(1)).mediaError)
        }
        assertEquals(ViewerMediaError.Fatal(key, "Post was deleted"), whileShown.mediaError)
    }

    @Test
    fun `a lookup that failed for good neither covers nor pauses media that loads without it (ADR 0178)`() {
        val failed = opened().lookupFailed(recoverable = false)
        val ready = ViewerAction.MediaReady(identity, key, 0L)

        for (arrived in listOf(failed.act(ready).act(ViewerAction.SelectPage(1)), failed.act(ViewerAction.SelectPage(1)).act(ready))) {
            assertNull(arrived.mediaError)
            assertTrue(arrived.controls.playback.playing)
            assertNull(arrived.act(ViewerAction.SelectPage(0)).act(ViewerAction.SelectPage(1)).mediaError)
        }
    }

    @Test
    fun `only the post's own image clears its lookup error, never the preview it fell back to (ADR 0178)`() {
        val image = post("second", ref("image/jpeg", "second.jpg"))
        val fallback = ViewerAction.MediaReady(identity, key, 0L, previewFallback = true)
        val own = ViewerAction.MediaReady(identity, key, 0L)

        for (recoverable in listOf(true, false)) {
            val failed = opened(image).act(ViewerAction.SelectPage(1)).lookupFailed(recoverable)
            val onPreview = failed.act(fallback)
            assertEquals(failed.mediaError, onPreview.mediaError)
            if (!recoverable) assertEquals(failed.mediaError, onPreview.act(ViewerAction.SelectPage(0)).act(ViewerAction.SelectPage(1)).mediaError)
            assertNull(onPreview.act(own).mediaError)
        }
        val paintedFirst = opened(image).act(ViewerAction.SelectPage(1)).act(fallback).lookupFailed(recoverable = true)
        assertTrue(paintedFirst.mediaError is ViewerMediaError.Recoverable)
        val loadFailed = opened(image).act(ViewerAction.SelectPage(1)).failed()
        assertNull(loadFailed.act(fallback).mediaError)
    }

    @Test
    fun `a preview painted after the image itself failed shows the lookup's outcome, not the image's error (ADR 0178)`() {
        val image = post("second", ref("image/jpeg", "second.jpg"))
        val fallback = ViewerAction.MediaReady(identity, key, 0L, previewFallback = true)
        fun reselected(recoverable: Boolean) = opened(image).act(ViewerAction.SelectPage(1)).lookupFailed(recoverable).failed()
            .act(ViewerAction.SelectPage(0)).act(ViewerAction.SelectPage(1))

        assertEquals(error, reselected(recoverable = false).mediaError)
        assertEquals(
            ViewerMediaError.Fatal(mediaKey = key, message = "Post was deleted"),
            reselected(recoverable = false).act(fallback).mediaError,
        )
        assertNull(reselected(recoverable = true).act(fallback).mediaError)
    }

    @Test
    fun `a lookup that can be retried is not shown as failed on selection (ADR 0178)`() {
        assertNull(opened(post("second")).lookupFailed(recoverable = true).act(ViewerAction.SelectPage(1)).mediaError)
    }

    @Test
    fun `a reselected failed video resumes playback when its reload reports ready, unless the user paused it (ADR 0178)`() {
        val reselected = opened().act(ViewerAction.SelectPage(1)).failed()
            .act(ViewerAction.SelectPage(0)).act(ViewerAction.SelectPage(1))
        assertEquals(error, reselected.mediaError)
        assertFalse(reselected.controls.playback.playing)

        val recovered = reselected.act(ViewerAction.MediaReady(identity, key, 0L))
        assertNull(recovered.mediaError)
        assertTrue(recovered.controls.playback.playing)

        val pausedBeforeFailure = opened().act(ViewerAction.SelectPage(1)).act(ViewerAction.Pause).failed()
        val pausedRecovered = pausedBeforeFailure.act(ViewerAction.MediaReady(identity, key, 0L))
        assertNull(pausedRecovered.mediaError)
        assertFalse(pausedRecovered.controls.playback.playing)

        val channelPausedBeforeFailure = opened().act(ViewerAction.SelectPage(1))
            .act(ViewerAction.SetSlideshow(true)).act(ViewerAction.Pause).failed()
        val channelPausedRecovered = channelPausedBeforeFailure.act(ViewerAction.MediaReady(identity, key, 0L))
        assertNull(channelPausedRecovered.mediaError)
        assertFalse(channelPausedRecovered.controls.playback.playing)
    }

    private fun opened(other: Post = second): ViewerUiState =
        createViewerUiState(identity, listOf(first, other), requiresResolution = { it.id == other.id })

    private fun ViewerUiState.act(action: ViewerAction): ViewerUiState = reduceViewerState(this, action).state

    private fun ViewerUiState.failed(): ViewerUiState = act(ViewerAction.MediaFailed(identity, error, loadGeneration = 0L))

    private fun ViewerUiState.lookupFailed(recoverable: Boolean): ViewerUiState =
        act(ViewerAction.ResolutionFailed(identity, second.id, "Post was deleted", recoverable))

    private fun ref(mime: String, path: String) = ImageRef(url = "https://media.example/$path", localPath = null, mime = mime)

    private fun streams(vararg labels: String) =
        ImageRef(url = null, localPath = null, mime = null, streams = labels.map { MediaStream("https://$it.example/v.m3u8", it) })

    private fun post(id: String, vararg media: ImageRef) = Post(
        id = PostId(SourceKey.PIXIV, id), preview = ref("image/jpeg", "$id-preview.jpg"), full = media.firstOrNull(), media = media.toList(),
        pageUrl = null, width = 100, height = 200, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = 1L,
    )
}
