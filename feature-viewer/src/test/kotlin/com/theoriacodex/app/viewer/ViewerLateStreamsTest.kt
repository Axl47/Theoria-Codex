package com.theoriacodex.app.viewer

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerMediaError
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerResolutionStatus
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerLateStreamsTest {
    private val episode = post("episode-1", SourceKey.HITOMI, emptyList())
    private val key = ViewerMediaKey(episode.id, 0)

    @Test
    fun `an episode plays from its first server while later servers join its list without changing what plays, and stays resolved when the rest of the lookup is cancelled (ADR 0228)`() = runTest {
        val owner = testViewerOwner(SavedStateHandle(), postResolver = scripted(0L to listOf("B"), 2_000L to listOf("A", "B")), scopeOverride = this)
        owner.replaceSession(session("watching", listOf(episode)).copy(series = ViewerSeries.Watching()))
        advanceTimeBy(100)
        runCurrent()

        val first = owner.state.value.currentPage!!
        assertEquals(ViewerResolutionStatus.RESOLVED, first.resolution.status)
        assertEquals(listOf("B"), first.media.single().ref.streams.map { it.label })

        advanceUntilIdle()
        val later = owner.state.value.currentPage!!
        assertEquals(listOf("A", "B"), later.media.single().ref.streams.map { it.label })
        assertEquals(first.media.single().loadGeneration, later.media.single().loadGeneration)
        assertEquals(first.resolution.resolvedAtMs, later.resolution.resolvedAtMs)
        assertEquals("B", owner.state.value.controls.episode.streamLabelFor(key))
        owner.onAction(ViewerAction.ResolutionCancelled(owner.state.value.session!!, episode.id))
        assertEquals(ViewerResolutionStatus.RESOLVED, owner.state.value.currentPage!!.resolution.status)
        owner.clearSession()
    }

    @Test
    fun `servers still join an episode the user swiped away from, so its picker is complete on return (ADR 0228)`() = runTest {
        val owner = testViewerOwner(SavedStateHandle(), postResolver = scripted(0L to listOf("B"), 2_000L to listOf("A", "B")), scopeOverride = this)
        owner.replaceSession(session("watching", listOf(episode, post("episode-2", SourceKey.HITOMI, emptyList()))).copy(series = ViewerSeries.Watching()))
        advanceTimeBy(100)
        runCurrent()
        owner.onAction(ViewerAction.SelectPage(1))

        advanceUntilIdle()
        assertEquals(listOf("A", "B"), owner.state.value.pages[0].media.single().ref.streams.map { it.label })
        owner.clearSession()
    }

    @Test
    fun `a server picked by hand is waited for, while nothing else is (ADR 0228)`() = runTest {
        val owner = testViewerOwner(SavedStateHandle(), postResolver = scripted(100L to listOf("A"), 3_000L to listOf("A", "B")), scopeOverride = this)
        owner.replaceSession(session("watching", listOf(episode)).copy(series = ViewerSeries.Watching()))
        owner.onAction(ViewerAction.ChooseStream("B"))
        advanceTimeBy(2_900)
        runCurrent()
        assertEquals(ViewerResolutionStatus.RESOLVING, owner.state.value.currentPage?.resolution?.status)

        advanceUntilIdle()
        assertEquals(listOf("A", "B"), owner.state.value.currentPage!!.media.single().ref.streams.map { it.label })
        assertEquals("B", owner.state.value.controls.episode.streamLabelFor(key))
        owner.clearSession()
    }

    @Test
    fun `a stream keeps its name when a server with the same name sorts ahead of it, so it stays the one playing (ADR 0228)`() = runTest {
        val playing = MediaStream("https://b.example/v.m3u8", "720p")
        val owner = testViewerOwner(SavedStateHandle(), postResolver = streamed(0L to listOf(playing), 2_000L to listOf(MediaStream("https://a.example/v.m3u8", "720p"), playing.copy(label = "720p (2)"))), scopeOverride = this)
        owner.replaceSession(session("watching", listOf(episode)).copy(series = ViewerSeries.Watching()))
        advanceUntilIdle()

        val streams = owner.state.value.currentPage!!.media.single().ref.streams
        assertEquals(listOf("720p (2)", "720p"), streams.map { it.label })
        assertEquals(playing, streams.single { it.label == owner.state.value.controls.episode.streamLabelFor(key) })
        owner.clearSession()
    }

    @Test
    fun `an episode whose only stream failed moves to a server that joins, unless the stream was picked by hand (ADR 0228)`() = runTest {
        for (byHand in listOf(false, true)) {
            val owner = testViewerOwner(SavedStateHandle(), postResolver = scripted(0L to listOf("B"), 2_000L to listOf("A", "B")), scopeOverride = this)
            owner.replaceSession(session("watching", listOf(episode)).copy(series = ViewerSeries.Watching()))
            advanceTimeBy(100)
            runCurrent()
            if (byHand) owner.onAction(ViewerAction.ChooseStream("B"))
            val identity = owner.state.value.session!!
            owner.onAction(ViewerAction.MediaFailed(identity, ViewerMediaError.Recoverable(key, "Source error")))

            advanceUntilIdle()
            val state = owner.state.value
            assertEquals(if (byHand) "B" else "A", state.controls.episode.streamLabelFor(key))
            assertEquals(byHand, state.mediaError != null)
            owner.clearSession()
        }
    }

    private fun streamed(vararg snapshots: Pair<Long, List<MediaStream>>) = object : ViewerPostResolver {

        override fun resolve(session: ViewerSessionIdentity, postId: PostId): Flow<Post?> = flow {
            var at = 0L
            for ((time, streams) in snapshots) {
                delay(time - at)
                at = time
                emit(episode.copy(media = listOf(ImageRef(url = null, localPath = null, mime = null, streams = streams))))
            }
        }
    }

    private fun scripted(vararg snapshots: Pair<Long, List<String>>) =
        streamed(*snapshots.map { (time, labels) -> time to labels.map { MediaStream("https://$it.example/v.m3u8", it) } }.toTypedArray())
}
