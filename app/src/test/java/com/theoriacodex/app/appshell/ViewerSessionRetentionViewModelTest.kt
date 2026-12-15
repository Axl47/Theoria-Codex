package com.theoriacodex.app.appshell

import androidx.lifecycle.SavedStateHandle
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.app.viewer.testViewerOwner
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerSessionRetentionViewModelTest {
    @Test
    fun `retained navigation payload transfers once into the route owner`() {
        val holder = ViewerSessionRetentionViewModel()
        val retained = viewerSession(postId = "bridge")
        holder.retain(retained)
        val owner = testViewerOwner(SavedStateHandle(), scopeOverride = TestScope())

        assertTrue(holder.handoffTo(owner, retained.sessionId))

        assertNull(holder.session.value)
        assertEquals(retained, owner.session.value)
        assertEquals(retained.sessionId, owner.state.value.session?.value)
        assertEquals(retained.posts, owner.state.value.pages.map { page -> page.post })
        assertEquals(false, holder.handoffTo(owner, retained.sessionId))
    }

    @Test
    fun `exiting route claim cannot consume a newer rapid reentry payload`() {
        val holder = ViewerSessionRetentionViewModel()
        val exitingSession = viewerSession(postId = "exiting")
        val reentrySession = viewerSession(postId = "reentry")
        val exitingClaim = exitingSession.sessionId
        holder.retain(exitingSession)
        holder.retain(reentrySession)
        val exitingOwner = testViewerOwner(SavedStateHandle(), scopeOverride = TestScope())
        val reentryOwner = testViewerOwner(SavedStateHandle(), scopeOverride = TestScope())

        assertEquals(false, holder.handoffTo(exitingOwner, exitingClaim))
        assertNull(exitingOwner.session.value)
        assertEquals(reentrySession, holder.session.value)

        assertTrue(holder.handoffTo(reentryOwner, reentrySession.sessionId))
        assertEquals(reentrySession, reentryOwner.session.value)
        assertNull(holder.session.value)
    }

    @Test
    fun `update refreshes a retained payload before claim, clear discards it, and update ignores an empty slot`() {
        val holder = ViewerSessionRetentionViewModel()
        val initial = viewerSession(postId = "initial")
        holder.update { error("update must not run when empty") }
        assertNull(holder.session.value)

        holder.retain(initial)
        holder.update { it.copy(posts = it.posts + post("updated")) }
        val refreshed = holder.session.value
        assertEquals(listOf("initial", "updated"), refreshed?.posts?.map { it.id.sourcePostId })

        holder.clear()
        assertNull(holder.session.value)
        val owner = testViewerOwner(SavedStateHandle(), scopeOverride = TestScope())
        assertEquals(false, holder.handoffTo(owner, initial.sessionId))
        assertNull(owner.session.value)
    }

    private fun viewerSession(postId: String): ViewerSession {
        return ViewerSession(
            posts = listOf(post(postId)),
            context = ViewerLaunchContext(
                queryHash = "search:$postId",
                startIndex = 0,
                streamSource = ViewerStreamSource.SEARCH,
                scrollOffsetHint = 0,
            ),
            liveSearchBinding = true,
            searchVisibilityFilters = SearchVisibilityFilters(),
        )
    }

    private fun post(postId: String): Post {
        return Post(
            id = PostId(SourceKey.PIXIV, postId),
            preview = ImageRef(
                url = "https://example.test/$postId.jpg",
                localPath = null,
                mime = "image/jpeg",
            ),
            full = null,
            pageUrl = null,
            width = null,
            height = null,
            canonicalTags = emptyList(),
            rawTags = emptyList(),
            authorName = null,
            createdAtEpochMs = null,
        )
    }
}
