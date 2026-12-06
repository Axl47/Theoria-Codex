package com.theoriacodex.app.codex

import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.markKey
import com.theoriacodex.domain.model.Post
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedNewPostsTest {
    private fun follow(seen: List<String>, latest: List<String>) =
        FollowedCreator(CreatorProfile(SourceKey.PIXIV, "Artist", "1", uploadsQuery = "user:1"), "m", seen, latest, 1L)

    @Test fun `nothing new lists nothing, so no dot shows`() {
        assertTrue(savedNewPosts(listOf(follow(listOf("a"), listOf("a"))), listOf(NewPostMarks())).isEmpty())
    }

    @Test fun `new posts sum per collection and raise it above Likes`() {
        val counts = savedNewPosts(
            listOf(follow(listOf("a"), listOf("b", "a")), follow(emptyList(), listOf("c", "d"))),
            listOf(NewPostMarks(listOf("x"), listOf("y", "x"))),
        )
        assertEquals(mapOf(FOLLOWED_CODEX_ID to 3, SAVED_SEARCHES_CODEX_ID to 1), counts.mapValues { it.value.size })
        val children = savedCodexChildren("likes")
        assertEquals(listOf("Followed", "Likes", "Searches"), children.newFirst(counts - SAVED_SEARCHES_CODEX_ID).map { it.name })
        assertEquals(listOf("Likes", "Followed", "Searches"), children.newFirst(emptyMap()).map { it.name })
    }

    @Test fun `a card stands for the mirror of its file that is still unread, whichever copy the shelf kept (ADR 0248)`() {
        val kept = testPost(SourceKey.PIXIV, "p1")
        val dropped = testPost(SourceKey.IWARA, "w1")
        val news = setOf(dropped.id.markKey())
        val copies = { post: Post -> setOf(kept.id, dropped.id).takeIf { post.id == kept.id } ?: setOf(post.id) }

        assertFalse(kept.standsForUnread(news))
        assertTrue(kept.standsForUnread(news, copies))
        assertFalse(testPost(SourceKey.PIXIV, "p2").standsForUnread(news, copies))
    }
}
