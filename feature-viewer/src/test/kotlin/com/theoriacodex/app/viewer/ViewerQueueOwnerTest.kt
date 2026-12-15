package com.theoriacodex.app.viewer

import com.theoriacodex.app.viewer.ViewerOwnerTestData.post
import com.theoriacodex.app.viewer.ViewerOwnerTestData.session
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerBlocker
import com.theoriacodex.app.viewer.state.queueOwner
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerQueueOwnerTest {
    private val queue = ViewerQueue()
    private val stream = listOf(post("a"), post("b"), post("c"))

    @Test fun `a queued post is played once, by the Viewer on top, even with two Viewers open (ADR 0260)`() = runTest {
        val top = followed(testViewerOwner(scopeOverride = backgroundScope, queue = queue), "top")
        val covered = followed(testViewerOwner(scopeOverride = backgroundScope, queue = queue), "covered")
        covered.onAction(ViewerAction.SetBlocker(ViewerBlocker.HIDDEN, active = true))
        queue.add(post("x"))
        assertEquals(listOf("a", "b", "c"), covered.order())
        assertEquals(listOf("a", "x", "b", "c"), top.order())

        top.onAction(ViewerAction.SelectPage(top.pageOf("x")))
        assertTrue(queue.entries.value.isEmpty())
        covered.onAction(ViewerAction.SetBlocker(ViewerBlocker.HIDDEN, active = false))
        assertEquals(listOf("a", "b", "c"), covered.order())
        assertEquals(listOf("a", "x", "b", "c"), top.order())
    }

    @Test fun `playing a queued post while the queue reports back at once leaves one consistent order (ADR 0260)`() = runTest {
        val owner = followed(testViewerOwner(scopeOverride = backgroundScope, queue = queue), "reentry")
        queue.add(post("x"))
        queue.add(post("y"))
        owner.onAction(ViewerAction.SelectPage(owner.pageOf("x")))
        assertEquals(listOf("y"), queue.entries.value.map { it.post.id.sourcePostId })
        assertEquals(listOf("a", "x", "y", "b", "c"), owner.order())
        assertEquals("x", owner.state.value.currentPage?.post?.id?.sourcePostId)
    }

    @Test fun `a post queued for the post on screen is taken off the queue without moving`() = runTest {
        val owner = followed(testViewerOwner(scopeOverride = backgroundScope, queue = queue), "inplace")
        queue.playNext(stream[0])
        assertTrue(queue.entries.value.isEmpty())
        assertEquals(listOf("a", "b", "c"), owner.order())
    }

    @Test fun `a queued post that needs a lookup is looked up as soon as it becomes the next post (ADR 0260)`() = runTest {
        val started = mutableListOf<PostId>()
        val queued = post("queued", SourceKey.HITOMI, emptyList())
        val owner = followed(testViewerOwner(postResolver = singlePostResolver { _, id -> started += id; post(id.sourcePostId, id.source) }, scopeOverride = this, queue = queue), "lookahead")
        owner.onAction(ViewerAction.MediaReady(requireNotNull(owner.state.value.session), requireNotNull(owner.state.value.currentMedia).key, 0L))
        runCurrent()
        queue.playNext(queued)
        runCurrent()
        assertTrue("the queued neighbour's lookup started", queued.id in started)
    }

    private fun TestScope.followed(owner: ViewerViewModel, id: String): ViewerViewModel {
        owner.replaceSession(session(id, stream))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { owner.followQueue() }
        return owner
    }

    @Test fun `a Viewer without a session leaves the shared queue alone (ADR 0260)`() = runTest {
        val empty = testViewerOwner(scopeOverride = backgroundScope, queue = queue)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { empty.followQueue() }
        queue.add(post("x"))
        assertEquals(listOf("x"), queue.entries.value.map { it.post.id.sourcePostId })
    }

    @Test fun `a Viewer hidden before its session arrives stays hidden and does not own the queue (ADR 0260)`() {
        val owner = testViewerOwner(scopeOverride = TestScope(), queue = queue)
        owner.onAction(ViewerAction.SetBlocker(ViewerBlocker.HIDDEN, active = true))
        owner.replaceSession(session("late", stream))
        assertFalse(owner.state.value.queueOwner)
    }

    @Test fun `the queue empties when the profile changes, not when the same profile is reported again`() {
        queue.belongTo("first")
        queue.add(post("x"))
        queue.belongTo("first")
        assertEquals(listOf("x"), queue.entries.value.map { it.post.id.sourcePostId })
        queue.belongTo("second")
        assertTrue(queue.entries.value.isEmpty())
    }

    @Test fun `undo restores one slot without requeuing other entries or crossing profiles`() {
        queue.belongTo("first")
        stream.forEach(queue::add)
        val entries = queue.entries.value
        val undo = checkNotNull(queue.remove(entries.first().post.id))
        queue.playNext(post("new"))
        undo()
        assertEquals(listOf("new") + stream.map { it.id.sourcePostId }, queue.entries.value.map { it.post.id.sourcePostId })
        assertEquals(entries.drop(1), queue.entries.value.drop(2))
        val stale = checkNotNull(queue.remove(stream.first().id))
        queue.belongTo("second")
        stale()
        assertTrue(queue.entries.value.isEmpty())
    }

    private fun ViewerViewModel.order() = viewerPostNavigation(state.value).pages.map { it.post.id.sourcePostId }

    private fun ViewerViewModel.pageOf(id: String) = state.value.pages.indexOfFirst { it.post.id.sourcePostId == id }
}
