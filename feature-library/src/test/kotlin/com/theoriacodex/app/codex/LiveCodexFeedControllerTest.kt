package com.theoriacodex.app.codex

import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveCodexFeedControllerTest {
    @Test fun `a failing branch fails alone and no more than two branches load at once`() = runTest {
        var active = 0
        var peak = 0
        val feed = controller { branch, _ ->
            active++
            peak = maxOf(peak, active)
            try {
                delay(if (branch.id == "slow") 30_000 else 100)
                check(branch.id != "slow") { "timed out" }
                Page(listOf(testPost(SourceKey.PIXIV, branch.id)), null)
            } finally { active-- }
        }
        feed.reset(listOf("slow", "a", "b", "c").map(::Branch))
        advanceUntilIdle()
        assertEquals(2, peak)
        assertEquals(3, feed.state.value.posts.size)
        assertEquals(setOf("slow"), feed.state.value.errors.keys)
        assertFalse(feed.state.value.loading)
    }

    private data class Branch(
        override val id: String,
        override val posts: List<Post> = emptyList(),
        val nextPageToken: String? = null,
        val exhausted: Boolean = false,
        override val error: String? = null,
    ) : LiveCodexBranch {
        override val canLoadMore get() = !exhausted && error == null
    }

    private fun TestScope.controller(fetch: suspend (Branch, String?) -> Page<Post>) =
        LiveCodexFeedController<Branch>(
            this,
            fetch = { branch, _ ->
                runCatchingExceptionsPreservingCancellation {
                    val page = fetch(branch, branch.nextPageToken)
                    branch.copy(
                        posts = (branch.posts + page.items).distinctBy(Post::id),
                        nextPageToken = page.nextPageToken,
                        exhausted = page.nextPageToken.isNullOrBlank(),
                        error = null,
                    )
                }.getOrElse { branch.copy(error = it.message) }
            },
            cacheCover = {},
        )
}
