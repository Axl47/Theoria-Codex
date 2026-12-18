package com.theoriacodex.app.viewer.state

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ViewerStaleSessionTest {
    private val open = ViewerSessionIdentity(value = "open", queryHash = "query")
    private val closed = ViewerSessionIdentity(value = "closed", queryHash = "query")
    private val video = post("video", ref("video/mp4", "clip.mp4"))
    private val gallery = post("gallery", ref("image/jpeg", "1.jpg"), ref("image/jpeg", "2.jpg"), ref("image/jpeg", "3.jpg"))
    private val gif = post("gif", ref("image/gif", "loop.gif"))
    private val key = ViewerMediaKey(video.id, 0)

    private val mediaActions = listOf<(ViewerSessionIdentity, Long) -> ViewerAction>(
        { session, generation -> ViewerAction.PlaybackCompleted(session, key, generation) },
        { session, generation -> ViewerAction.DurationKnown(session, key, generation, durationMs = 4_000L) },
        { session, generation -> ViewerAction.DecodedStill(session, key, generation) },
        { session, generation -> ViewerAction.DecodedShape(session, key, generation, ViewerPageShape(2f, moves = false)) },
        { session, generation -> ViewerAction.MediaFailed(session, ViewerMediaError.Recoverable(key, "late failure"), generation) },
        { session, generation -> ViewerAction.MediaReady(session, key, generation, ready = false) },
    )

    private val sessionActions = listOf<(ViewerSessionIdentity) -> ViewerAction>(
        { session -> ViewerAction.AppendPosts(session, listOf(post("appended", ref("image/jpeg", "appended.jpg")))) },
        { session -> ViewerAction.IncludeRelatedPosts(session, video.id, listOf(post("related", ref("image/jpeg", "related.jpg")))) },
        { session -> ViewerAction.SourceChanged(session, ViewerSourceFacts(canLoadMore = true)) },
        { session -> ViewerAction.ResolutionCancelled(session, gallery.id) },
        { session -> ViewerAction.ResolutionStarted(session, gallery.id) },
        { session -> ViewerAction.ResolutionCompleted(session, gallery) },
        { session -> ViewerAction.ReadThrough(session, gallery.id, ViewerReadThrough(0, 1)) },
        { session -> ViewerAction.ResolutionFailed(session, gallery.id, "gone", recoverable = false) },
    ) + mediaActions.map { action -> { session -> action(session, LOADED_GENERATION) } }

    @Test
    fun `every action that names its session changes that session and is inert in any other`() {
        val state = settled()
        sessionActions.forEach { action -> assertOnlyLiveActionChanges(state, live = action(open), stale = action(closed)) }
    }

    @Test
    fun `every action that names a session is in the stale session sweep`() {
        val naming = ViewerAction::class.java.declaredClasses
            .filter { type -> type.declaredFields.any { it.type == ViewerSessionIdentity::class.java } }
            .toSet()
        val swept = sessionActions.map { action -> action(open).javaClass }
        assertEquals(naming, swept.toSet() + ViewerAction.ReplaceSession::class.java)
    }

    @Test
    fun `a media action from an earlier load of the same media is inert`() {
        val state = settled()
        mediaActions.forEach { action ->
            assertOnlyLiveActionChanges(state, live = action(open, LOADED_GENERATION), stale = action(open, LOADED_GENERATION - 1))
        }
    }

    private fun assertOnlyLiveActionChanges(state: ViewerUiState, live: ViewerAction, stale: ViewerAction) {
        val name = live.javaClass.simpleName
        assertNotEquals("$name must change the state it names, or its stale copy proves nothing", state, reduceViewerState(state, live).state)
        val reduction = reduceViewerState(state, stale)
        assertSame("stale $name changed the state", state, reduction.state)
        assertEquals("stale $name emitted effects", emptyList<ViewerEffect>(), reduction.effects)
    }

    private fun settled(): ViewerUiState = listOf(
        ViewerAction.ReplaceSession(open, listOf(video, gallery, gif), resolutionRequiredPostIds = setOf(gallery.id)),
        ViewerAction.SetPlaybackMode(ViewerPlaybackMode.ONCE),
        ViewerAction.MediaFailed(open, ViewerMediaError.Recoverable(key, "first load failed"), loadGeneration = 0L),
        ViewerAction.RetryMedia,
        ViewerAction.MediaReady(open, key, LOADED_GENERATION),
        ViewerAction.RequestPageResolution(gallery.id),
        ViewerAction.ResolutionStarted(open, gallery.id),
    ).fold(ViewerUiState.Empty) { state, action -> reduceViewerState(state, action).state }

    private fun ref(mime: String, file: String) =
        ImageRef(url = "https://media.example/$file", localPath = null, mime = mime, progressiveUrls = emptyList())

    private fun post(id: String, vararg media: ImageRef) = Post(
        id = PostId(SourceKey.PIXIV, id), preview = media.first(), full = media.first(), media = media.toList(), pageUrl = null,
        width = 100, height = 200, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = 1L,
    )

    private companion object {
        const val LOADED_GENERATION = 1L
    }
}
