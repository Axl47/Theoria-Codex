package com.theoriacodex.app.codex

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Test

class UnfiledLikesTest {
    private val source = SourceKey.parseOrThrow("custom_mihon_1")

    private fun post(id: String) = Post(
        PostId(source, id), ImageRef("p", null, "image/jpeg"), null, pageUrl = null, width = null, height = null,
        canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = null,
    )

    @Test
    fun `likes held by a made codex drop out and the rest keep their order`() {
        val likes = listOf(post("a"), post("b"), post("c"))
        assertEquals(listOf("a", "c"), unfiledLikes(likes, setOf(PostId(source, "b"))).map { it.id.sourcePostId })
        assertEquals(likes, unfiledLikes(likes, emptySet()))
    }

    @Test
    fun `likes left unfiled are not offered again until only those are left, per profile (ADR 0248)`() {
        val unfiled = listOf(post("a"), post("b"), post("c"))
        val left = setOf(leftUnfiledKey("likes-a", unfiled[0].id), leftUnfiledKey("likes-b", unfiled[1].id))
        assertEquals(listOf("b", "c"), unfiledOffer(unfiled, "likes-a", left).map { it.id.sourcePostId })
        assertEquals(unfiled, unfiledOffer(unfiled, "likes-a", unfiled.map { leftUnfiledKey("likes-a", it.id) }.toSet()))
    }
}
