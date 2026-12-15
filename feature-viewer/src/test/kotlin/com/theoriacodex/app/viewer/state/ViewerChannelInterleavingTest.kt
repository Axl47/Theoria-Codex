package com.theoriacodex.app.viewer.state

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerChannelInterleavingTest {
    private val identity = ViewerSessionIdentity(value = "channel", queryHash = "query")
    private var now = 0L

    @Test fun `an outgoing page's late completion during A to B never moves B`() {
        var state = channel(post("a", VIDEO), post("b", VIDEO), post("c", VIDEO)).ready()
        now += 6_000L
        val lateFromA = state.completion()
        state = state.act(lateFromA.copy(looped = true))
        assertEquals("A earns its move at a loop past five seconds", 1, state.currentPageIndex)
        state = state.ready()
        now += 6_000L
        assertEquals(1, state.act(lateFromA).currentPageIndex)
    }

    @Test fun `a completion inside the revisit's own dwell never moves A after A to B to A`() {
        var state = channel(post("a", GIF), post("b", GIF), post("c", GIF)).ready()
        val fromFirstVisit = state.completion()
        now += 6_000L
        state = state.act(ViewerAction.SelectPage(1)).ready().act(ViewerAction.SelectPage(0)).ready()
        now += 4_999L
        val restarts = state.controls.playback.restartRequest
        state = state.act(fromFirstVisit)
        assertEquals(0, state.currentPageIndex)
        assertEquals("an end inside the dwell replays a one-shot", restarts + 1, state.controls.playback.restartRequest)
        now += 1L
        assertEquals(1, state.act(state.completion()).currentPageIndex)
    }

    @Test fun `a stale completion after a user pause never restarts playback`() {
        var state = channel(post("a", GIF), post("b", GIF)).ready()
        now += 6_000L
        val pending = state.completion()
        state = state.act(ViewerAction.Pause)
        assertFalse("pausing is the user winning: the Channel stops", state.controls.slideshow)
        val after = state.act(pending)
        assertEquals(0, after.currentPageIndex)
        assertFalse(after.controls.playback.playing)
        assertEquals(state.controls.playback.restartRequest, after.controls.playback.restartRequest)
    }

    @Test fun `a completion while a finger is down replays instead of moving, and letting go restarts the dwell`() {
        var state = channel(post("a", GIF), post("b", GIF)).ready()
        now += 6_000L
        state = state.act(ViewerAction.SetBlocker(ViewerBlocker.TOUCHING, active = true))
        assertEquals(0, state.act(state.completion()).currentPageIndex)
        state = state.act(ViewerAction.SetBlocker(ViewerBlocker.TOUCHING, active = false))
        now += 1_000L
        assertEquals("letting go restarts the five seconds", 0, state.act(state.completion()).currentPageIndex)
        now += 5_000L
        assertEquals(1, state.act(state.completion()).currentPageIndex)
    }

    @Test fun `random interleavings in a Channel and in Play Next never move the page on a stale or blocked event (ADR 0259, 0281)`() {
        repeat(SEEDS) { seed ->
            interleave(Random(seed), seed, ViewerAction.SetSlideshow(true))
            interleave(Random(seed), seed, ViewerAction.SetPlaybackMode(ViewerPlaybackMode.NEXT))
        }
    }

    private fun interleave(random: Random, seed: Int, start: ViewerAction) {
        now = 0L
        val posts = listOf(post("a", IMAGE), post("b", VIDEO), post("c", GIF), post("d", IMAGE, IMAGE), post("e", WEBP))
        var state = createViewerUiState(identity, posts).act(start)
        val inFlight = mutableListOf<ViewerAction>()
        var appended = 0
        repeat(STEPS) { step ->
            val action = nextAction(random, state, inFlight, appended) ?: return@repeat
            if (action is ViewerAction.AppendPosts) appended += 1
            val after = state.act(action)
            check(seed, step, state, action, after)
            state = after
        }
    }

    private fun nextAction(random: Random, state: ViewerUiState, inFlight: MutableList<ViewerAction>, appended: Int): ViewerAction? {
        val media = state.currentMedia ?: return null
        val other = state.pages.random(random).media.firstOrNull()
        return when (random.nextInt(20)) {
            0, 1 -> { inFlight += state.completion(looped = random.nextBoolean()); null }
            2 -> other?.let { inFlight += ViewerAction.PlaybackCompleted(identity, it.key, it.loadGeneration); null }
            3, 4, 5 -> if (inFlight.isEmpty()) null else inFlight.removeAt(random.nextInt(inFlight.size))
            6 -> { inFlight += ViewerAction.AdvanceDue(state.channelDeadline()?.visit ?: state.visit); null }
            7, 8 -> { now += random.nextLong(0L, 40_000L); state.channelDeadline()?.let { ViewerAction.AdvanceDue(it.visit) } }
            9 -> ViewerAction.MediaReady(identity, media.key, media.loadGeneration, ready = random.nextInt(4) > 0)
            10 -> ViewerAction.DurationKnown(identity, media.key, media.loadGeneration, random.nextLong(500L, 20_000L))
            11 -> ViewerAction.SelectPage(random.nextInt(state.pages.size))
            12 -> listOf(ViewerAction.Pause, ViewerAction.Play, ViewerAction.TogglePlayback, ViewerAction.PrepareDismiss).random(random)
            13 -> ViewerAction.SetSlideshow(random.nextInt(3) > 0)
            14 -> ViewerAction.SetPlaybackMode(ViewerPlaybackMode.entries.random(random))
            15 -> ViewerAction.SetBlocker(ViewerBlocker.entries.random(random), random.nextBoolean())
            16 -> if (random.nextBoolean()) ViewerAction.ShowPanel(ViewerPanel.INFO) else ViewerAction.HidePanel(ViewerPanel.INFO)
            17 -> (if (random.nextBoolean()) media else other ?: media).let { failed ->
                ViewerAction.MediaFailed(identity, if (random.nextBoolean()) ViewerMediaError.Fatal(failed.key, "x") else ViewerMediaError.Recoverable(failed.key, "x"), failed.loadGeneration)
            }
            18 -> if (random.nextBoolean()) ViewerAction.RetryMedia else ViewerAction.SourceChanged(identity, ViewerSourceFacts(random.nextBoolean(), random.nextBoolean(), random.nextBoolean()))
            else -> ViewerAction.AppendPosts(identity, listOf(post("more$appended", listOf(IMAGE, VIDEO, GIF).random(random))))
        }
    }

    private fun check(seed: Int, step: Int, before: ViewerUiState, action: ViewerAction, after: ViewerUiState) {
        val where = "seed $seed step $step after $action"
        val moved = before.currentMedia?.key != after.currentMedia?.key
        assertTrue("$where: visit went back", after.visit >= before.visit)
        if (moved) assertTrue("$where: a move kept the visit", after.visit > before.visit)
        assertTrue("$where: failures over the cap", after.channel.failures <= VIEWER_CHANNEL_MAX_FAILURES)
        val sameMedia = !moved && before.currentMedia?.loadGeneration == after.currentMedia?.loadGeneration
        if (sameMedia && after.controls.playback.restartRequest > before.controls.playback.restartRequest) {
            assertTrue("$where: restarted while paused", after.controls.playback.playing || after.controls.playback.completed)
        }
        if (!moved || action.isUserMove()) return
        assertTrue("$where: moved with no Channel or Play Next", before.advancing || after.advancing || action == ViewerAction.SetSlideshow(true))
        assertTrue("$where: moved behind a closed gate", after.gateOpen)
        if (!before.controls.slideshow) assertFalse("$where: Play Next moved while held", before.controls.playNextHeld && action != ViewerAction.SetSlideshow(true))
        when (action) {
            is ViewerAction.PlaybackCompleted -> assertCompletionEarned(where, before, action)
            is ViewerAction.AdvanceDue -> assertEquals("$where: stale deadline moved the page", before.visit, action.visit)
            else -> Unit
        }
    }

    private fun assertCompletionEarned(where: String, before: ViewerUiState, action: ViewerAction.PlaybackCompleted) {
        val media = requireNotNull(before.currentMedia)
        assertEquals("$where: another media's completion moved the page", media.key to media.loadGeneration, action.key to action.loadGeneration)
        assertTrue("$where: a completion moved media that never got ready", media.ready)
        val anchor = before.channel.readyAtMs ?: before.channel.startedAtMs
        assertTrue("$where: a completion moved the page inside the dwell", now >= anchor + VIEWER_SLIDESHOW_IMAGE_MS)
    }

    private fun ViewerAction.isUserMove() = this is ViewerAction.SelectPage || this is ViewerAction.SelectMedia || this is ViewerAction.Navigate

    private fun channel(vararg posts: Post): ViewerUiState {
        now = 0L
        return createViewerUiState(identity, posts.toList()).act(ViewerAction.SetSlideshow(true))
    }

    private fun ViewerUiState.act(action: ViewerAction): ViewerUiState = reduceViewerState(this, action, now).state

    private fun ViewerUiState.ready(): ViewerUiState {
        val media = requireNotNull(currentMedia)
        return act(ViewerAction.MediaReady(identity, media.key, media.loadGeneration))
    }

    private fun ViewerUiState.completion(looped: Boolean = false): ViewerAction.PlaybackCompleted {
        val media = requireNotNull(currentMedia)
        return ViewerAction.PlaybackCompleted(identity, media.key, media.loadGeneration, looped)
    }

    private fun post(id: String, vararg kinds: String): Post {
        val refs = kinds.mapIndexed { index, mime ->
            ImageRef(url = "https://media.example/$id-$index.${mime.substringAfter('/')}", localPath = null, mime = mime, progressiveUrls = emptyList())
        }
        return Post(
            id = PostId(SourceKey.PIXIV, id), preview = refs.first(), full = refs.first(), media = refs, pageUrl = null,
            width = 100, height = 200, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = 1L,
        )
    }

    private companion object {
        const val SEEDS = 400
        const val STEPS = 120
        const val IMAGE = "image/jpeg"
        const val VIDEO = "video/mp4"
        const val GIF = "image/gif"
        const val WEBP = "image/webp"
    }
}
