package com.theoriacodex.app.codex

import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.CodexLanguageFilter
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.libraryEvidence
import com.theoriacodex.domain.tags.libraryPictureEvidence
import com.theoriacodex.domain.tags.normalizeMatchToken
import com.theoriacodex.domain.vision.LibraryMatch
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.LikenessSearch
import com.theoriacodex.domain.vision.PictureLikeness
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
import kotlin.random.Random
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmartCodexMembersTest {
    private val random = Random(47)
    private val vocabulary = (0 until 12).map { "tag $it" }
    private val sources = listOf(SourceKey.PIXIV, SourceKey.DANBOORU, SourceKey.NHENTAI)
    private val library = (0 until 120).map(::post)
    private val predicted = PredictedTagIndex(
        library.filterIndexed { index, _ -> index % 4 == 0 }.associate { it.id to listOf(PredictedTag("blue sky", 0.9f, PredictedTag.Kind.GENERAL)) },
    )
    private val index = CodexTagIndex(CodexSourceTags(library), predicted)

    @Test fun `members of a random rule are the posts that pass every condition on their own (ADR 0257)`() {
        repeat(200) {
            val rule = randomRule()
            val expected = library.filter { post -> passes(post, rule) }
            assertEquals(rule.toString(), expected, smartCodexMembers(library, rule, index, null))
        }
    }

    @Test fun `a tag rule has no answer until its index exists and a look-alike rule until its matches exist`() {
        assertNull(smartCodexMembers(library, SmartCodexRule(tags = listOf("tag 1")), null, null))
        assertNull(smartCodexMembers(library, SmartCodexRule(lookAlike = library[0].id), index, null))
        assertEquals(library, smartCodexMembers(library, SmartCodexRule(), null, null))
    }

    @Test fun `look-alikes keep the anchor and matches above the likeness floor, an anchor gone from the Library matches nothing, and an unanalysed one has no answer yet (ADR 0257)`() = runTest {
        val anchor = library[0]
        val likeness = object : PictureLikeness by PictureLikeness.None {
            override suspend fun similar(post: Post, scope: LibraryScope, limit: Int, analyse: Boolean, exclude: Set<PostId>) =
                LikenessSearch.Found(listOf(LibraryMatch(library[5].id, 0.9f), LibraryMatch(library[6].id, 0.84f)))
        }
        val scope = LibraryScope("main", setOf("likes"))
        assertEquals(LookAlikes.Found(setOf(anchor.id, library[5].id)), lookAlikeIds(likeness, anchor.id, library, scope, predicted))
        assertEquals(LookAlikes.Found(emptySet()), lookAlikeIds(likeness, PostId(SourceKey.PIXIV, "gone"), library, scope, predicted))
        assertEquals(LookAlikes.NotReady, lookAlikeIds(PictureLikeness.None, anchor.id, library, scope, predicted))
        assertEquals(LookAlikes.NotReady, lookAlikeIds(likeness, library[1].id, library, scope, predicted))
        val members = smartCodexMembers(library, SmartCodexRule(lookAlike = anchor.id), index, LookAlikes.Found(setOf(anchor.id, library[5].id)))
        assertEquals(listOf(anchor, library[5]), members)
    }

    @Test fun `a look-alike rule with another condition keeps the copy that passes it (ADR 0257)`() = runTest {
        val (anchor, still, animated) = Triple(library[0], library[4], library[5])
        val likeness = object : PictureLikeness by PictureLikeness.None {
            override suspend fun similar(post: Post, scope: LibraryScope, limit: Int, analyse: Boolean, exclude: Set<PostId>) =
                LikenessSearch.Found(listOf(LibraryMatch(still.id, 0.9f, listOf(library[8].id, animated.id))))
        }
        suspend fun members(rule: SmartCodexRule) =
            smartCodexMembers(library, rule, index, smartLookAlikes(likeness, rule, library, index, LibraryScope("main", setOf("likes")), predicted))

        assertEquals(listOf(animated), members(SmartCodexRule(animatedOnly = true, lookAlike = anchor.id)))
        assertEquals(listOf(anchor, still), members(SmartCodexRule(lookAlike = anchor.id)))
    }

    @Test fun `a creator rule keeps matching after its creator is linked under another primary (ADR 0257)`() {
        val primary = CreatorProfile(SourceKey.PIXIV, "artist 1", profileId = "1")
        val linked = CreatorProfile(SourceKey.PIXIV, "artist 2", profileId = "2")
        val aliases = listOf(listOf(primary, linked))
        val linkedIndex = CodexTagIndex(CodexSourceTags(library, aliases), predicted)
        val group = setOf(primary, linked)

        val members = smartCodexMembers(library, SmartCodexRule(tags = listOf("creator:${SourceKey.PIXIV.id}:2")), linkedIndex, null).orEmpty()

        assertEquals(library.filter { post -> post.creatorProfiles.any { it in group } }, members)
        assert(members.any { linked in it.creatorProfiles })
    }

    @Test fun `keying a Library that gained a post from the previous keys matches keying it from scratch`() {
        val first = CodexSourceTags(library)
        val grown = library + post(500)
        val reused = CodexTagIndex(CodexSourceTags(grown, previous = first), predicted)
        val fresh = CodexTagIndex(CodexSourceTags(grown), predicted)
        assertEquals(fresh.tags.map { it.key to it.count }.toSet(), reused.tags.map { it.key to it.count }.toSet())
        repeat(50) {
            val tags = randomTags()
            assertEquals(fresh.filter(grown, tags), reused.filter(grown, tags))
        }
    }

    private fun passes(post: Post, rule: SmartCodexRule): Boolean {
        if (filterCodexCollectionPosts(listOf(post), rule.collectionFilters()).isEmpty()) return false
        val keys = (libraryEvidence(post, emptyList<List<CreatorProfile>>()::creatorKey) + predicted[post.id]?.let(::libraryPictureEvidence).orEmpty())
            .mapTo(HashSet()) { it.first }
        return keys.containsAll(rule.tags)
    }

    private fun randomTags(): List<String> =
        (vocabulary + "blue sky").shuffled(random).take(random.nextInt(0, 3)).map(::normalizeMatchToken) +
            listOfNotNull("creator:${SourceKey.PIXIV.id}:${random.nextInt(5)}".takeIf { random.nextInt(4) == 0 })

    private fun randomRule() = SmartCodexRule(
        tags = randomTags(),
        animatedOnly = random.nextInt(4) == 0,
        source = sources.random(random).takeIf { random.nextInt(3) == 0 },
        language = CodexLanguageFilter.entries.random(random).takeIf { random.nextInt(3) == 0 } ?: CodexLanguageFilter.ANY,
        fullColorOnly = random.nextInt(5) == 0,
    )

    private fun post(index: Int): Post {
        val source = sources[index % sources.size]
        val tags = vocabulary.filterIndexed { tag, _ -> (index + tag) % 3 == 0 || (index * tag) % 7 == 1 }
        val taxonomy = tags.map { PostTaxonomyTerm(it) } + listOfNotNull(
            PostTaxonomyTerm("english", SearchFacet.LANGUAGE).takeIf { source == SourceKey.NHENTAI && index % 2 == 0 },
            PostTaxonomyTerm("full color").takeIf { source == SourceKey.NHENTAI && index % 3 == 0 },
        )
        return testPost(
            source = source,
            sourcePostId = "p$index",
            preview = ImageRef("https://example.com/$index.jpg", null, "image/jpeg", isAnimated = index % 4 == 1),
            canonicalTags = tags,
            authorName = null,
        ).copy(taxonomy = taxonomy, creatorProfiles = listOf(CreatorProfile(source, "artist ${index % 5}", profileId = "${index % 5}")))
    }
}
