package com.theoriacodex.app.codex

import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Test

class CodexCreatorKeysTest {
    private val mika = CreatorProfile(SourceKey.PIXIV, "Mika", profileId = "1", uploadsQuery = "user:1")
    private val mikaElsewhere = CreatorProfile(SourceKey.DANBOORU, "Mika", profileId = "2", uploadsQuery = "user:2")
    private val mikaAlt = CreatorProfile(SourceKey.PIXIV, "Mika (sub)", profileId = "3", uploadsQuery = "user:3")

    private fun post(id: String, creator: CreatorProfile): Post =
        testPost(sourcePostId = id, canonicalTags = emptyList(), authorName = null).copy(creatorProfiles = listOf(creator))

    private val library = listOf(post("1", mika), post("2", mikaElsewhere), post("3", mikaAlt), post("4", mika))

    private fun index(aliases: List<List<CreatorProfile>> = emptyList()) = CodexTagIndex(CodexSourceTags(library, aliases))

    @Test fun `creators with the same display name but different identities are separate chips`() {
        val tags = index().tags.map { it.tag to it.count }
        assertEquals(listOf("Mika" to 2, "Mika" to 1, "Mika (sub)" to 1), tags)
    }

    @Test fun `picking a creator chip matches only that creator's posts`() {
        val chips = index().tags
        val pixivMika = chips.first { it.count == 2 }
        assertEquals(listOf(library[0], library[3]), index().filter(library, listOf(pixivMika.key)))
    }

    @Test fun `linked creators collapse to one chip named after the primary and match every linked profile (ADR 0258)`() {
        val linked = index(listOf(listOf(mikaAlt, mika)))
        assertEquals(listOf("Mika (sub)" to 3, "Mika" to 1), linked.tags.map { it.tag to it.count })
        val chip = linked.tags.first()
        assertEquals(listOf(library[0], library[2], library[3]), linked.filter(library, listOf(chip.key)))
    }

    @Test fun `unlinking separates the members again`() {
        val group = listOf(mika, mikaAlt)
        assertEquals(listOf("Mika" to 3, "Mika" to 1), index(listOf(group)).tags.map { it.tag to it.count })
        assertEquals(listOf("Mika" to 2, "Mika" to 1, "Mika (sub)" to 1), index(emptyList()).tags.map { it.tag to it.count })
    }

    @Test fun `creators without a profile stay apart by name within their source (ADR 0258)`() {
        val bare = listOf(
            post("5", CreatorProfile(SourceKey.GELBOORU, "Aoi")),
            post("6", CreatorProfile(SourceKey.GELBOORU, "Ren")),
            post("7", CreatorProfile(SourceKey.GELBOORU, "aoi")),
        )
        assertEquals(listOf(2, 1), CodexTagIndex(CodexSourceTags(bare, emptyList())).tags.map { it.count })
    }
}
