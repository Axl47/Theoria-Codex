package com.theoriacodex.app.viewer

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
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
    fun `an episode plays from its first server while later servers join its list without changing what plays (ADR 0228)`() = runTest {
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

    private fun scripted(vararg snapshots: Pair<Long, List<String>>) = object : ViewerPostResolver {
        override suspend fun resolve(session: ViewerSessionIdentity, postId: PostId): Post? = error("Resolved through updates")

        override fun resolveUpdates(session: ViewerSessionIdentity, postId: PostId): Flow<Post?> = flow {
            var at = 0L
            for ((time, labels) in snapshots) {
                delay(time - at)
                at = time
                emit(episode.copy(media = listOf(ImageRef(url = null, localPath = null, mime = null, streams = labels.map { MediaStream("https://$it.example/v.m3u8", it) }))))
            }
        }
    }
}
