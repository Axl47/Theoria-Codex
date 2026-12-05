package com.theoriacodex.app.codex

import com.theoriacodex.app.search.state.emptySearchQuery
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SearchTermGroup
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
import com.theoriacodex.domain.vision.saveVisualEvidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln

class CodexSaveRelevanceTest {
    @Test fun `small search specialist beats a large common-tag collection (ADR 0078)`() {
        val relevance = CodexSaveRelevance(listOf(post("incoming", listOf("yellow", "common", "popular"))), query("yellow"))
        val specialized = collection(10, listOf("yellow"))
        val generic = collection(200, listOf("common", "popular"))
        assertTrue(relevance.score(specialized) > relevance.score(generic))
        assertEquals(0.95, relevance.score(specialized), 0.000001)
        assertEquals(0.05 * 400.0 / 203 / 2, relevance.score(generic), 0.000001)
        assertEquals(relevance.score(specialized), relevance.score(collection(200, listOf("yellow"))), 0.000001)
    }

    @Test fun `all required groups must co-occur on a post and OR alternatives are equivalent`() {
        val query = query("yellow").withIncludeTermGroups(listOf(
            SearchTermGroup.single(SearchTerm("yellow")),
            SearchTermGroup(listOf(SearchTerm("cat"), SearchTerm("dog"))),
        ))
        val relevance = CodexSaveRelevance(listOf(post("incoming", listOf("yellow", "cat", "common"))), query)
        val full = relevance.score(collection(10, listOf("yellow", "dog")))
        val split = relevance.score(collection(100, listOf("yellow")) + collection(100, listOf("cat"), "other"))
        val partial = relevance.score(collection(200, listOf("yellow")))
        assertEquals(0.95, full, 0.000001)
        assertEquals(full, relevance.score(collection(10, listOf("yellow", "cat"))), 0.000001)
        assertEquals(0.1, split, 0.000001)
        assertEquals(split, partial, 0.000001)
        assertTrue(full > split)
    }

    @Test fun `no context normalizes incidental overlap and counts each saved post and tag once`() {
        val incoming = post("incoming", listOf("Blue Hair", "cat", "cat", " "))
        val relevance = CodexSaveRelevance(listOf(incoming, incoming))
        val one = post("one", listOf("blue_hair", "CAT", "cat"))
        val two = post("two", listOf("cat"))
        assertEquals(3.0 / 5 / 2, relevance.score(listOf(one, two, one)), 0.000001)
        assertEquals(2.0 / 4 / 2, relevance.score(listOf(one.copy(id = PostId(SourceKey.PIXIV, "one")))), 0.000001)
        assertTrue(relevance.score(collection(10, listOf("blue_hair", "cat"))) >
            relevance.score(collection(200, listOf("cat"))))
        assertEquals(0.0, relevance.score(emptyList()), 0.000001)
    }

    @Test fun `missing tags use available search context and raw tags remain a fallback`() {
        val empty = post("empty", emptyList())
        assertFalse(CodexSaveRelevance(listOf(empty)).hasSignals)
        val relevance = CodexSaveRelevance(listOf(empty), query("yellow"))
        assertTrue(relevance.hasSignals)
        assertEquals(0.95, relevance.score(collection(10, listOf("yellow"))), 0.000001)
        val incoming = empty.copy(rawTags = listOf("cat"))
        assertEquals(10.0 / 13, CodexSaveRelevance(listOf(incoming)).score(collection(10, listOf("cat"))), 0.000001)
        assertEquals(0.0, CodexSaveRelevance(listOf(empty)).score(collection(10, listOf("cat"))), 0.000001)
    }

    @Test fun `typed search terms keep facet and namespace identity and exclusions do not boost matches`() {
        val query = emptySearchQuery().withIncludeTermsAsRequired(listOf(SearchTerm("yellow", SearchFacet.ARTIST, "artist")))
            .copy(excludeTerms = listOf(SearchTerm("cat")))
        val relevance = CodexSaveRelevance(listOf(post("incoming", listOf("common"))), query)
        val artist = post("artist", emptyList()).copy(taxonomy = listOf(PostTaxonomyTerm("yellow", SearchFacet.ARTIST, "artist")))
        assertEquals(0.95, relevance.score(listOf(artist)), 0.000001)
        assertEquals(0.0, relevance.score(listOf(post("tag", listOf("yellow", "cat")))), 0.000001)
    }

    @Test fun `a rare shared tag outweighs many common ones, and one lucky match does not make a tiny Codex lead (ADR 0078)`() {
        val relevance = CodexSaveRelevance(listOf(post("incoming", listOf("miku", "1girl", "blush"))))
        val library = mapOf(
            "miku" to collection(6, listOf("miku", "1girl"), "miku"),
            "generic" to collection(40, listOf("1girl", "blush"), "generic"),
            "lucky" to collection(1, listOf("miku"), "lucky"),
        )

        val rarity = TagRarity.of(library.values.flatten())
        val scores = library.mapValues { (_, saved) -> relevance.score(saved, rarity) }

        assertTrue(scores.getValue("miku") > scores.getValue("generic"))
        assertTrue(scores.getValue("miku") > scores.getValue("lucky"))
        assertTrue(relevance.score(library.getValue("generic")) > relevance.score(library.getValue("miku")))
    }

    @Test fun `a tag's weight is the log of the library's posts over the posts holding it, each plus one (ADR 0078)`() {
        val relevance = CodexSaveRelevance(listOf(post("incoming", listOf("miku", "blush"))))
        val library = collection(3, listOf("miku", "blush"), "m") + collection(6, listOf("blush"), "b") + post("none", emptyList())

        val score = relevance.score(listOf(post("saved", listOf("miku"))), TagRarity.of(library))

        val miku = ln(11.0 / 4)
        assertEquals(miku / 4 / (miku + ln(11.0 / 10)), score, 1e-9)
    }

    @Test fun `predicted tags match a Codex whose posts were tagged in another language or not at all (ADR 0078)`() {
        val incoming = post("incoming", emptyList())
        val untaggedFoxes = collection(3, emptyList(), prefix = "fox")
        val untaggedCats = collection(3, emptyList(), prefix = "cat")
        fun guess(tag: String, score: Float) = listOf(PredictedTag(tag, score, PredictedTag.Kind.GENERAL))
        val predicted = PredictedTagIndex(
            byPost = mapOf(incoming.id to guess("fox_ears", 0.9f)) +
                untaggedFoxes.associate { it.id to guess("fox_ears", 0.8f) } + untaggedCats.associate { it.id to guess("cat_ears", 0.8f) },
        )
        val relevance = CodexSaveRelevance(listOf(incoming), predicted = predicted)
        val rarity = TagRarity.of(untaggedFoxes + untaggedCats, predicted)

        assertTrue(relevance.hasSignals)
        assertTrue(relevance.score(untaggedFoxes, rarity) > 0.0)
        assertEquals(0.0, relevance.score(untaggedCats, rarity), 0.0)
        assertFalse(CodexSaveRelevance(listOf(incoming), predicted = PredictedTagIndex(mapOf(incoming.id to guess("fox_ears", 0.4f)))).hasSignals)
    }

    @Test fun `no tag relevance reaches the search-save tier, however well a Codex matches (ADR 0078)`() {
        val incoming = listOf(post("incoming", listOf("yellow", "cat")))
        val perfect = collection(1000, listOf("yellow", "cat"))

        assertTrue(CodexSaveRelevance(incoming, query("yellow")).score(perfect) < SEARCH_SAVE_TIER)
        assertTrue(CodexSaveRelevance(incoming).score(perfect) < SEARCH_SAVE_TIER)
        val guess = listOf(PredictedTag("yellow", 0.9f, PredictedTag.Kind.GENERAL))
        val predicted = PredictedTagIndex(byPost = (incoming + perfect).associate { it.id to guess })
        assertTrue(CodexSaveRelevance(incoming, predicted = predicted).score(perfect) < SEARCH_SAVE_TIER)
    }

    @Test fun `one library snapshot answers each search as a fresh snapshot would (ADR 0121)`() {
        val shared = post("shared", listOf("yellow", "cat"))
        val posts = mapOf(
            "yellow" to collection(4, listOf("yellow"), prefix = "yellow") + shared + shared,
            "cats" to collection(2, listOf("cat"), prefix = "cat") + shared,
        )
        val reused = SavedLibrary(posts)
        val incoming = listOf(post("incoming", listOf("yellow", "cat")))
        val searches = listOf(query("yellow"), query("cat"), query("yellow", "cat"), null, query("yellow"))

        searches.forEach { search ->
            val relevance = CodexSaveRelevance(incoming, search)
            assertEquals(relevance.scoreEach(SavedLibrary(posts)), relevance.scoreEach(reused))
        }
        val cats = CodexSaveRelevance(incoming, query("cat")).scoreEach(reused)
        assertTrue(cats.getValue("cats") > cats.getValue("yellow"))
    }

    @Test fun `a near-copy Codex outranks one saved to a minute ago, a weak look-alike does not, and no look reaches a recorded search save (ADR 0243)`() {
        val incoming = listOf(post("incoming", listOf("cat")))
        val library = SavedLibrary(
            mapOf("copies" to collection(3, listOf("dog"), "c"), "recent" to collection(3, listOf("bird"), "r"), "weak" to collection(3, listOf("fish"), "w")),
        )
        val visual = codexVisualEvidence(mapOf("copies" to listOf(0.97f, 0.96f, 0.95f), "weak" to listOf(0.845f)))
        val codices = listOf("recent", "weak", "copies").map { Codex(it, it, 0) }
        val now = 10_000_000L
        fun ranked(scores: Map<String, Double>, saves: SearchSaveMemory? = null, search: Query? = null) =
            rankSaveTargets(codices, "profile-main", emptySet(), scores, saves, search, mapOf("recent" to now - 60_000), nowEpochMs = now).suggestions.map { it.codexId }

        assertEquals(listOf("copies", "recent", "weak"), ranked(CodexSaveRelevance(incoming).scoreEach(library, visual)))
        assertEquals(listOf("recent", "weak", "copies"), ranked(CodexSaveRelevance(incoming).scoreEach(library)))
        val search = query("cat")
        val saves = SearchSaveMemory().apply { record(search, "weak") }
        assertEquals("weak", ranked(CodexSaveRelevance(incoming, search).scoreEach(library, visual), saves, search).first())
        assertTrue(CodexSaveRelevance(incoming).scoreEach(library, mapOf("copies" to 1.0)).values.all { it < SEARCH_SAVE_TIER })
    }

    @Test fun `visual evidence rises from a same-kind picture to a copy, none means today's scores exactly, and a look elsewhere never lowers a Codex (ADR 0243)`() {
        assertEquals(0.0, saveVisualEvidence(listOf(0.8f, 0.7f)), 1e-6)
        assertEquals(0.5, saveVisualEvidence(listOf(0.875f)), 1e-6)
        assertEquals(1.0, saveVisualEvidence(listOf(0.99f, 0.95f)), 1e-6)
        assertEquals(null, codexVisualEvidence(emptyMap()))
        val incoming = listOf(post("incoming", listOf("yellow", "cat")))
        val library = SavedLibrary(mapOf("a" to collection(2, listOf("yellow")), "b" to collection(5, listOf("cat", "dog"), "b")))
        for (search in listOf(null, query("yellow"))) {
            val relevance = CodexSaveRelevance(incoming, search)
            assertEquals(library.codexIds.associateWith { relevance.score(if (it == "a") collection(2, listOf("yellow")) else collection(5, listOf("cat", "dog"), "b"), library.rarity) }, relevance.scoreEach(library, null))
        }
        val big = SavedLibrary(mapOf("big" to collection(400, listOf("yellow")), "a" to collection(2, listOf("dog"), "a")))
        val tagsOnly = CodexSaveRelevance(listOf(post("incoming", listOf("yellow")))).scoreEach(big).getValue("big")
        assertTrue(tagsOnly > 0.99)
        assertEquals(tagsOnly, CodexSaveRelevance(listOf(post("incoming", listOf("yellow")))).scoreEach(big, mapOf("a" to 1.0)).getValue("big"), 0.0)
    }

    private fun query(vararg tags: String) = emptySearchQuery().withIncludeTermsAsRequired(tags.map(::SearchTerm))
    private fun collection(count: Int, tags: List<String>, prefix: String = "saved") =
        (1..count).map { post("$prefix-$it", tags) }

    private fun post(id: String, tags: List<String>) = Post(
        id = PostId(SourceKey.GELBOORU, id), preview = ImageRef(null, null, null), full = null,
        pageUrl = null, width = null, height = null, canonicalTags = tags, rawTags = tags,
        authorName = null, createdAtEpochMs = null,
    )
}
