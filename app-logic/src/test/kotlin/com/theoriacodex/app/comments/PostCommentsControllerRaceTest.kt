package com.theoriacodex.app.comments

import com.theoriacodex.domain.model.CommentPage
import com.theoriacodex.domain.model.CommentTarget
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostComment
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PostCommentsControllerRaceTest {
    private val post = commentsTestPost("1")

    @Test fun `a page requested before a reset never reaches the comments shown after it`() = runTest {
        val loader = GatedCommentsLoader(ignoresCancellation = true)
        val controller = PostCommentsController(loader, backgroundScope)

        controller.show(post)
        runCurrent()
        controller.reset()
        controller.show(post)
        runCurrent()
        answer(loader, "1:/", commentPage("x", next = "old"))
        answer(loader, "1:/", commentPage("a", "b", next = "new"))

        val top = controller.state.value.getValue(post.id).top
        assertEquals(listOf("a", "b"), top.comments.map { it.id })
        assertEquals("new", top.nextPageToken)
    }

    @Test fun `focusing while the next page loads does not ask for that page again`() = runTest {
        val loader = GatedCommentsLoader()
        val controller = PostCommentsController(loader, backgroundScope)
        controller.show(post)
        runCurrent()
        answer(loader, "1:/", commentPage("a", "b", next = "p2"))

        controller.loadMore(post)
        runCurrent()
        controller.focus(post, CommentTarget("e"))
        runCurrent()
        assertEquals(listOf("1:/", "1:/p2"), loader.requests.map { it.key })
        answer(loader, "1:/p2", commentPage("c", "d", next = "p3"))
        answer(loader, "1:/p3", commentPage("e"))

        assertEquals(listOf("1:/", "1:/p2", "1:/p3"), loader.requests.map { it.key })
        assertEquals("comment:e", controller.state.value.getValue(post.id).focusKey)
    }

    @Test fun `a reset cancels every load in flight`() = runTest {
        val loader = GatedCommentsLoader()
        val controller = PostCommentsController(loader, backgroundScope)
        controller.show(post)
        controller.show(commentsTestPost("2"))
        runCurrent()
        answer(loader, "1:/", CommentPage(listOf(testComment("a", hasReplies = true)), null, "p2"))
        controller.loadMore(post)
        controller.toggleReplies(post, testComment("a", hasReplies = true))
        runCurrent()

        controller.reset()
        runCurrent()

        val unanswered = loader.requests.filterNot { it.reply.isCompleted }
        assertEquals(listOf("2:/", "1:/p2", "1:a/"), unanswered.map { it.key })
        assertTrue(unanswered.all { it.cancelled })
        assertTrue(controller.state.value.isEmpty())
    }

    private fun TestScope.answer(loader: GatedCommentsLoader, key: String, page: CommentPage) {
        loader.requests.first { it.key == key && !it.reply.isCompleted }.reply.complete(page)
        runCurrent()
    }

    private class GatedCommentsLoader(private val ignoresCancellation: Boolean = false) : CommentsLoading {
        class Request(val key: String) {
            val reply = CompletableDeferred<CommentPage>()
            var cancelled = false
        }

        val requests = mutableListOf<Request>()

        override fun supports(source: SourceKey) = true

        override suspend fun load(post: Post, pageToken: String?, parent: PostComment?): CommentPage {
            val request = Request("${post.id.sourcePostId}:${parent?.id.orEmpty()}/${pageToken.orEmpty()}").also(requests::add)
            return try {
                if (ignoresCancellation) withContext(NonCancellable) { request.reply.await() } else request.reply.await()
            } catch (cancellation: CancellationException) {
                request.cancelled = true
                throw cancellation
            }
        }
    }
}
