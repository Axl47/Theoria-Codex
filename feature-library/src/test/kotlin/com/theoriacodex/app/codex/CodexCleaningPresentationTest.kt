package com.theoriacodex.app.codex

import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Test

class CodexCleaningPresentationTest {
    @Test fun `the removal count counts a post held by several comparisons once`() {
        val shared = PostId(SourceKey.PIXIV, "1")
        val matches = mapOf("a" to setOf(shared), "b" to setOf(shared, PostId(SourceKey.PIXIV, "2")))
        assertEquals(2, codexCleaningRemovalCount(setOf("a", "b"), matches))
        assertEquals(null, codexCleaningRemovalCount(setOf("a", "c"), matches))
        assertEquals(null, codexCleaningRemovalCount(emptySet(), matches))
    }

    @Test fun `the deck reviews the target's posts any chosen comparison holds, in the target's order`() {
        val posts = (1..4).map { testPost(sourcePostId = "p$it") }
        val inA = listOf(CodexItem("a", posts[3].id, 1L), CodexItem("a", posts[1].id, 2L))
        val inB = listOf(CodexItem("b", posts[1].id, 3L), CodexItem("b", PostId(SourceKey.PIXIV, "elsewhere"), 4L))
        assertEquals(listOf(posts[1], posts[3]), codexCleaningReviewPosts(posts, listOf(inA, inB)))
        assertEquals(emptyList<Post>(), codexCleaningReviewPosts(posts, emptyList()))
    }
}
