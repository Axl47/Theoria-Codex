package com.theoriacodex.app.viewer

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerMediaRecoveryTest {
    private fun episode(link: String) = ImageRef(url = null, localPath = null, mime = "video/mp4", streams = listOf(MediaStream(link, "1080p")))
    private val expired = episode("https://video.test/expired.m3u8")

    @Test
    fun `fresh links replace the episode's media`() = runTest {
        val (owner, listed) = watching()
        val fresh = episode("https://video.test/fresh.m3u8")
        val outcome = owner.recoverMedia(listed, expired) { _, stillApplies ->
            assertTrue(stillApplies())
            listed.copy(media = listOf(fresh), full = fresh, preview = fresh)
        }
        assertEquals(ViewerMediaRecovery.REPLACED, outcome)
        assertEquals(listOf(fresh), owner.state.value.pages.single().media.map { it.ref })
        owner.clearSession()
    }

    @Test
    fun `fresh links still replace the episode when servers joined it during the lookup (ADR 0228)`() = runTest {
        val (owner, _) = watching()
        owner.applyResolvedPost(owner.state.value.pages.single().post)
        val listed = owner.state.value.pages.single().post
        val fresh = episode("https://video.test/fresh.m3u8")
        val outcome = owner.recoverMedia(listed, expired) { _, stillApplies ->
            val grown = expired.copy(streams = expired.streams + MediaStream("https://video.test/late.m3u8", "720p"))
            owner.applyResolvedPost(listed.copy(media = listOf(grown), full = grown))
            assertTrue(stillApplies())
            listed.copy(media = listOf(fresh), full = fresh, preview = fresh)
        }
        assertEquals(ViewerMediaRecovery.REPLACED, outcome)
        owner.clearSession()
    }

    @Test
    fun `nothing new, whether no answer, a failure, the same links or too slow, leaves the media as it was`() = runTest {
        val (owner, listed) = watching()
        val answers: List<suspend () -> Post?> = listOf(
            { null },
            { error("The extension failed") },
            { listed.copy(title = "Same links") },
            { awaitCancellation() },
        )
        answers.forEach { answer ->
            assertEquals(ViewerMediaRecovery.NOTHING_NEW, owner.recoverMedia(listed, expired) { _, _ -> answer() })
        }
        assertEquals(listOf(expired), owner.state.value.pages.single().media.map { it.ref })
        owner.clearSession()
    }

    @Test
    fun `leaving the page cancels the lookup`() = runTest {
        val (owner, listed) = watching()
        val cancelled = CompletableDeferred<Unit>()
        val ask = async {
            owner.recoverMedia(listed, expired) { _, _ ->
                try { awaitCancellation() } finally { cancelled.complete(Unit) }
            }
        }
        runCurrent()
        ask.cancel()
        runCurrent()
        assertTrue(cancelled.isCompleted)
        owner.clearSession()
    }

    @Test
    fun `a chapter whose pages are still pending asks no recovery, its lookup owns it (ADR 0170)`() = runTest {
        val cover = ImageRef(url = "https://image.test/cover.jpg", localPath = null, mime = "image/jpeg")
        val chapter = post("chapter", SourceKey.HITOMI, emptyList()).copy(full = null, galleryLengthUnknown = true, preview = cover)
        val owner = testViewerOwner(SavedStateHandle(), scopeOverride = this, postResolver = singlePostResolver { _, _ -> awaitCancellation() })
        owner.replaceSession(session("reading", listOf(chapter)).copy(series = ViewerSeries.Reading(GalleryReadingMode.VERTICAL)))
        runCurrent()
        var asked = 0
        val listed = owner.state.value.pages.single().post
        suspend fun ask() = owner.recoverMedia(listed, cover) { _, _ -> asked += 1; null }
        ask()
        owner.onAction(ViewerAction.ResolutionFailed(owner.state.value.session!!, listed.id, "Offline", recoverable = true))
        ask()
        assertEquals(0, asked)
        owner.clearSession()
    }

    private fun TestScope.watching(): Pair<ViewerViewModel, Post> {
        val owner = testViewerOwner(SavedStateHandle(), scopeOverride = this)
        owner.replaceSession(session("watching", listOf(post("episode", SourceKey.HITOMI, listOf(expired)))).copy(series = ViewerSeries.Watching()))
        return owner to owner.state.value.pages.single().post
    }
}
