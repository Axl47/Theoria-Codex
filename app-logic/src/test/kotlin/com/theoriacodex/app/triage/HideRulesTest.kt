package com.theoriacodex.app.triage

import com.theoriacodex.app.recommend.TagAffinityInputs
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HideRulesTest {
    private val nothing = TagAffinityInputs()
    private val pixiv = CreatorProfile(SourceKey.PIXIV, "Mika", "7", "https://www.pixiv.net/en/users/7", "7")
    private val danbooru = CreatorProfile(SourceKey.DANBOORU, "mika pikazo", "mika_pikazo", uploadsQuery = "mika_pikazo")
    private val uploader = CreatorProfile(SourceKey.GELBOORU, "poster", "9", uploadsQuery = "user:poster")

    private fun post(source: SourceKey, vararg tags: String, creators: List<CreatorProfile> = emptyList(), author: String? = null) = Post(
        PostId(source, "1"), ImageRef(null, null, null), null, pageUrl = null, width = 1, height = 1, canonicalTags = tags.toList(),
        rawTags = tags.toList(), authorName = author, createdAtEpochMs = null, creatorProfiles = creators,
    )

    private fun hiding(vararg creators: CreatorProfile, links: List<List<CreatorProfile>> = emptyList()) = AppSettings(creatorAliases = links)
        .let { it.copy(hiddenCreatorsByProfile = mapOf(it.activeProfileId to creators.toList())).hideRules() }

    private fun creatorsOffered(post: Post, rules: HideRules = HideRules()) =
        hideTargets(post, nothing, rules, query = null).filterIsInstance<HideTarget.Creator>().map { it.creator.displayName }

    @Test fun `the creator is offered after three tags, whether a profile, an uploader or only a name (ADR 0089)`() {
        val full = post(SourceKey.PIXIV, "a", "b", "c", "d", creators = listOf(pixiv))

        assertEquals(listOf("a", "b", "c", "Mika"), hideTargets(full, nothing, HideRules(), query = null).map {
            when (it) {
                is HideTarget.Tag -> it.tag
                is HideTarget.Creator -> it.creator.displayName
            }
        })
        assertEquals(listOf("poster"), creatorsOffered(post(SourceKey.GELBOORU, creators = listOf(uploader))))
        assertEquals(listOf("Studio"), creatorsOffered(post(SourceKey.RULE34VIDEO, author = " Studio ")))
        assertEquals(emptyList<String>(), creatorsOffered(post(SourceKey.RULE34VIDEO)))
    }

    @Test fun `a post by several artists offers the first two not hidden, linked accounts once (ADR 0089)`() {
        val artists = listOf("one", "two", "three").map { CreatorProfile(SourceKey.HITOMI, it, it, uploadsQuery = "artist:$it") }
        val post = post(SourceKey.HITOMI, creators = artists)

        assertEquals(listOf("one", "two"), creatorsOffered(post))
        assertEquals(listOf("two", "three"), creatorsOffered(post, hiding(artists[0])))
        assertEquals(listOf("one", "three"), creatorsOffered(post, HideRules(links = listOf(artists.take(2)))))
    }

    @Test fun `a creator's own feed and a search for them do not offer them, a Mix that opens on their cards does (ADR 0089)`() {
        val own = post(SourceKey.PIXIV, creators = listOf(pixiv))
        val shared = post(SourceKey.PIXIV, creators = listOf(pixiv, pixiv.copy(displayName = "Guest", profileId = "8", uploadsQuery = "8")))
        fun offered(post: Post, creatorFeed: List<Post> = emptyList(), searched: SearchTerm? = null) =
            hideTargets(post, nothing, HideRules(), Query(QueryMode.Unified, listOfNotNull(searched), emptyList(), SortMode.NEWEST, null), creatorFeed)
                .filterIsInstance<HideTarget.Creator>().map { it.creator.displayName }
        val drawn = post(SourceKey.DANBOORU, "mika_pikazo", creators = listOf(danbooru))
        val collaboration = post(SourceKey.DANBOORU, "mika_pikazo", creators = listOf(CreatorProfile(SourceKey.DANBOORU, "first", "first", uploadsQuery = "first")))
        val galleryArtist = CreatorProfile(SourceKey.HITOMI, "one", "one", uploadsQuery = "artist:one")

        assertEquals(listOf("Guest"), offered(shared, creatorFeed = listOf(own, shared)))
        assertEquals(emptyList<String>(), offered(drawn, creatorFeed = listOf(drawn, collaboration)))
        assertEquals(listOf("Mika"), offered(own))

        assertEquals(emptyList<String>(), offered(drawn, searched = SearchTerm("mika_pikazo")))
        assertEquals(emptyList<String>(), offered(post(SourceKey.GELBOORU, creators = listOf(uploader)), searched = SearchTerm("user:poster")))
        assertEquals(emptyList<String>(), offered(post(SourceKey.RULE34XXX, author = "poster"), searched = SearchTerm("user:poster")))
        assertEquals(emptyList<String>(), offered(post(SourceKey.HITOMI, creators = listOf(galleryArtist)), searched = SearchTerm("one", SearchFacet.ARTIST)))
        assertEquals(listOf("Mika"), offered(own, searched = SearchTerm("mika")))
    }

    @Test fun `an artist who is also a tag is offered once, as the artist (ADR 0089)`() {
        val post = post(SourceKey.DANBOORU, "mika_pikazo", "smile", creators = listOf(danbooru))

        assertEquals(listOf(HideTarget.Tag(SourceKey.DANBOORU, "smile"), HideTarget.Creator(danbooru)), hideTargets(post, nothing, HideRules(), query = null))
    }

    @Test fun `a hidden creator hides by account, through links and only on its own site when all it has is a name (ADR 0089)`() {
        val byPixiv = post(SourceKey.PIXIV, creators = listOf(pixiv.copy(displayName = "Renamed")))
        val byDanbooru = post(SourceKey.DANBOORU, creators = listOf(danbooru))
        val named = CreatorProfile(SourceKey.RULE34VIDEO, "Studio")

        assertTrue(byPixiv.hiddenBy(hiding(pixiv)))
        assertFalse(byDanbooru.hiddenBy(hiding(pixiv)))
        assertTrue(byDanbooru.hiddenBy(hiding(pixiv, links = listOf(listOf(pixiv, danbooru)))))
        assertTrue(post(SourceKey.PIXIV, creators = listOf(pixiv.copy(profileId = "8", uploadsQuery = "8"), pixiv)).hiddenBy(hiding(pixiv)))
        assertTrue(post(SourceKey.RULE34VIDEO, author = "studio").hiddenBy(hiding(named)))
        assertFalse(post(SourceKey.RULE34GEN, author = "studio").hiddenBy(hiding(named)))
        assertFalse(post(SourceKey.RULE34VIDEO).hiddenBy(hiding(named)))
    }

    @Test fun `a hidden booru artist hides every booru post tagged with them, and no other creator reads as a tag (ADR 0089)`() {
        val linked = hiding(pixiv, links = listOf(listOf(pixiv, danbooru)))

        assertEquals(mapOf(SourceKey.DANBOORU to setOf("mika_pikazo")), linked.artistTags)
        assertTrue(post(SourceKey.GELBOORU, "mika_pikazo", creators = listOf(uploader)).hiddenBy(linked))
        assertTrue(hiding(pixiv, uploader).artistTags.isEmpty())
        assertFalse(post(SourceKey.GELBOORU, "7", "poster").hiddenBy(hiding(pixiv, uploader)))
    }

    @Test fun `taking a target back leaves the other rules as they were`() {
        val rules = HideRules() + HideTarget.Tag(SourceKey.PIXIV, "Blue_Sky") + HideTarget.Creator(pixiv, listOf(pixiv, danbooru))

        assertTrue(rules.hides(danbooru))
        assertEquals(HideRules(tags = mapOf(SourceKey.PIXIV to setOf("blue sky"))), rules - HideTarget.Creator(pixiv, listOf(pixiv, danbooru)))
        assertEquals(HideRules(creators = listOf(pixiv, danbooru)), rules - HideTarget.Tag(SourceKey.PIXIV, "blue sky"))
    }
}
