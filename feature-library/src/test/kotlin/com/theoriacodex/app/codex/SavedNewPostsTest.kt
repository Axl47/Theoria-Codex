package com.theoriacodex.app.codex

import com.theoriacodex.data.repository.CardMarks
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.markKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedNewPostsTest {
    private fun follow(seen: List<String>, latest: List<String>, baseline: List<String> = emptyList()) =
        FollowedCreator(CreatorProfile(SourceKey.PIXIV, "Artist", "1", uploadsQuery = "user:1"), "m", NewPostMarks(seen, latest, 1L, baselinePostIds = baseline))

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

    @Test fun `seen marks join each follow's seen posts, keyed by its source, with each search's (ADR 0248)`() {
        val key = { id: String -> testPost(SourceKey.PIXIV, id).id.markKey() }
        val marks = savedMarks(listOf(follow(listOf("a"), listOf("b", "a"))), listOf(NewPostMarks(listOf("s:x"), listOf("s:y", "s:x"))))

        assertEquals(setOf(key("a"), "s:x"), marks.seen)
        assertEquals(mapOf(FOLLOWED_CODEX_ID to setOf(key("b")), SAVED_SEARCHES_CODEX_ID to setOf("s:y")), marks.news)
    }

    @Test fun `a post new for a follow stays new when a saved search only listed it at its first check (ADR 0248)`() {
        val post = testPost(SourceKey.PIXIV, "x").id
        val search = NewPostMarks().checked(listOf(post.markKey()), 1L)
        val marks = savedMarks(listOf(follow(emptyList(), listOf("x"))), listOf(search))

        assertTrue(CardMarks(emptyMap(), marks.news.getValue(FOLLOWED_CODEX_ID), marks.seen).isNew(post))
    }

    @Test fun `posts only listed when a follow or search began are not seen marks (ADR 0248)`() {
        val key = { id: String -> testPost(SourceKey.PIXIV, id).id.markKey() }
        val follow = follow(listOf("a", "listed"), listOf("b", "a", "listed"), listOf("listed"))
        val search = NewPostMarks(listOf("s:x", "s:listed"), listOf("s:y", "s:x", "s:listed"), baselinePostIds = listOf("s:listed"))
        val marks = savedMarks(listOf(follow), listOf(search))

        assertEquals(setOf(key("a"), "s:x"), marks.seen)
        assertEquals(mapOf(FOLLOWED_CODEX_ID to setOf(key("b")), SAVED_SEARCHES_CODEX_ID to setOf("s:y")), marks.news)
    }
}
