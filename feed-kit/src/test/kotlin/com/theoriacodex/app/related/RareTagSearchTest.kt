package com.theoriacodex.app.related

import com.theoriacodex.domain.model.MediaFilter
import com.theoriacodex.domain.adapter.AnimatedSearchTerm
import com.theoriacodex.domain.adapter.TypedTagCountLookupSourceAdapter
import com.theoriacodex.domain.adapter.TagKind
import com.theoriacodex.domain.adapter.TagCount
import com.theoriacodex.app.source.PostResolutionFlights
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.adapter.SourceAdapterException
import java.util.Collections
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitCancellation
import com.theoriacodex.app.search.RecordingTagStore
import com.theoriacodex.app.search.TagCountCoordinator
import com.theoriacodex.domain.testing.FakeRegistry
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.adapter.FacetedSearchScope
import com.theoriacodex.domain.adapter.FacetedSearchSourceAdapter
import com.theoriacodex.domain.adapter.FacetedTagSuggestion
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.adapter.SourceCapabilities
import com.theoriacodex.domain.adapter.TagCountLookupSourceAdapter
import com.theoriacodex.domain.adapter.TagSuggestion
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.query.SearchTermLimit
import com.theoriacodex.domain.vision.PictureLook
import com.theoriacodex.domain.vision.PictureTags
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RareTagSearchTest {
    private val seed = post("seed", "1girl", "rare_dress", "red_eyes", "highres", "the_artist", "lone_tag")
        .copy(authorName = "The Artist")
    private val counts = mapOf("1girl" to 9_000_000, "rare_dress" to 40, "red_eyes" to 800, "highres" to 500, "the_artist" to 30, "lone_tag" to 1)

    @Test
    fun `a source without related posts searches the two rarest telling tags (ADR 0344)`() = runTest {
        val adapter = SearchingAdapter(counts) { (1..6).map { post("r$it") } + seed }
        val loader = loader(adapter)

        assertTrue(loader.supports(SourceKey.DANBOORU))
        assertEquals((1..6).map { "r$it" }, loader.load(seed).map { it.id.sourcePostId })
        assertEquals(listOf(listOf("rare_dress", "red_eyes")), adapter.searches)
        assertEquals(SortMode.NEWEST, adapter.sorts.single())
    }

    @Test
    fun `a short pair result widens to each tag alone (ADR 0344)`() = runTest {
        val adapter = SearchingAdapter(counts) { tags ->
            when (tags) {
                listOf("rare_dress", "red_eyes") -> listOf(post("both"), seed)
                listOf("rare_dress") -> listOf(post("both"), post("dress"))
                else -> listOf(post("eyes"))
            }
        }

        assertEquals(listOf("both", "dress", "eyes"), loader(adapter).load(seed).map { it.id.sourcePostId })
        assertEquals(listOf("rare_dress", "red_eyes"), adapter.searches.first())
        assertEquals(setOf(listOf("rare_dress"), listOf("red_eyes")), adapter.searches.drop(1).toSet())
    }

    @Test
    fun `a one term source searches single tags only (ADR 0344)`() = runTest {
        val adapter = SearchingAdapter(counts, SearchTermLimit(maxTerms = 1)) { emptyList() }

        assertEquals(emptyList<Post>(), loader(adapter).load(seed))
        assertEquals(setOf(listOf("rare_dress"), listOf("red_eyes")), adapter.searches.toSet())
    }

    @Test
    fun `the two single tag searches run side by side (ADR 0344)`() = runTest {
        val adapter = SearchingAdapter(counts) { tags ->
            if (tags.size == 1) delay(5_000)
            tags.filter { tags.size == 1 }.map { post(it) }
        }

        assertEquals(listOf("rare_dress", "red_eyes"), search(adapter).posts(adapter, seed).map { it.id.sourcePostId })
        assertEquals(5_000L, testScheduler.currentTime)
    }

    @Test
    fun `posts already found are kept when another search never answers (ADR 0344)`() = runTest {
        val adapter = SearchingAdapter(counts) { tags ->
            if (tags == listOf("rare_dress")) awaitCancellation()
            listOf(post(tags.joinToString("+")))
        }

        assertEquals(listOf("rare_dress+red_eyes", "red_eyes"), search(adapter).posts(adapter, seed).map { it.id.sourcePostId })
        assertTrue(testScheduler.currentTime < DEFAULT_RELATED_POSTS_TIMEOUT_MS)
    }

    @Test
    fun `Similar that found nothing in time says it timed out (ADR 0344)`() = runTest {
        val adapter = SearchingAdapter(counts) { awaitCancellation() }

        val failure = runCatching { search(adapter).posts(adapter, seed) }.exceptionOrNull()

        assertEquals(SourceFailureReason.TIMED_OUT, (failure as SourceAdapterException).reason)
    }

    @Test
    fun `tags the source files under artists or upkeep are never searched (ADR 0344)`() = runTest {
        val plain = SearchingAdapter(counts + ("wlop" to 12) + ("check_commentary" to 20)) { (1..6).map { post("r$it") } }
        val adapter = object : SourceAdapter by plain, TypedTagCountLookupSourceAdapter {
            private val kinds = mapOf("wlop" to TagKind.ARTIST, "check_commentary" to TagKind.META)
            override suspend fun fetchTagCounts(tags: List<String>) = plain.fetchTagCounts(tags)
            override suspend fun fetchTagCountsWithKinds(tags: List<String>, onCounts: (Map<String, TagCount>) -> Unit) =
                onCounts(plain.fetchTagCounts(tags).mapValues { (tag, count) -> TagCount(count, kinds[tag] ?: TagKind.GENERAL) })
        }
        val registry = FakeRegistry(listOf(adapter))
        val store = RecordingTagStore().apply { put(SourceKey.DANBOORU, listOf(TagSuggestion("wlop", "tag", 12))) }

        RelatedPostsLoader(registry, TagCountCoordinator(registry, store)).load(post("seed", "wlop", "check_commentary", "red_eyes", "rare_dress"))

        assertEquals(listOf(listOf("rare_dress", "red_eyes")), plain.searches)
    }

    @Test
    fun `an animated only search asks the source for animated posts (ADR 0344)`() = runTest {
        val adapter = SearchingAdapter(counts, animatedTerm = AnimatedSearchTerm(SearchTerm("animated"))) { (1..6).map { post("r$it") } }

        search(adapter).posts(adapter, seed, MediaFilter.ANIMATED)

        assertEquals(listOf(listOf("rare_dress", "red_eyes", "animated")), adapter.searches)
    }

    @Test
    fun `tags too rare to fill a list rank behind usable ones`() = runTest {
        val adapter = SearchingAdapter(counts + ("rare_dress" to 3)) { (1..6).map { post("r$it") } }

        loader(adapter).load(seed)

        assertEquals(listOf(listOf("red_eyes", "1girl")), adapter.searches)
    }

    @Test
    fun `a post with few tags of its own borrows what its picture shows`() = runTest {
        val bare = post("bare", "highres")
        val adapter = SearchingAdapter(mapOf("witch_hat" to 90)) { (1..6).map { post("r$it") } }
        val pictures = object : PictureTags by PictureTags.None {
            override suspend fun look(post: Post) = PictureLook.Seen(
                listOf(PredictedTag("witch hat", 0.9f, PredictedTag.Kind.GENERAL), PredictedTag("doubtful", 0.4f, PredictedTag.Kind.GENERAL)),
            )
        }

        loader(adapter, pictures).load(bare)

        assertEquals(listOf(listOf("witch_hat")), adapter.searches)
    }

    @Test
    fun `every tag is counted however many the post has (ADR 0344)`() = runTest {
        val many = (1..40).map { "tag_%02d".format(it) }
        val adapter = SearchingAdapter(many.associateWith { 1_000 } + ("tag_39" to 50) + ("tag_40" to 60)) { (1..6).map { post("r$it") } }

        loader(adapter).load(post("long", *many.toTypedArray()))

        assertEquals(listOf(listOf("tag_39", "tag_40")), adapter.searches)
    }

    @Test
    fun `a listing without tags reads them from the post itself (ADR 0344)`() = runTest {
        val full = post("bare", "rare_dress", "red_eyes")
        val adapter = SearchingAdapter(counts, resolved = full) { (1..6).map { post("r$it") } }

        loader(adapter).load(post("bare"))

        assertEquals(listOf(listOf("rare_dress", "red_eyes")), adapter.searches)
    }

    @Test
    fun `predictions are spelled for the source and keep their kind (ADR 0344)`() = runTest {
        val adapter = SearchingAdapter(emptyMap(), sourceKey = SourceKey.HITOMI) { (1..6).map { post("r$it", source = SourceKey.HITOMI) } }
        val pictures = object : PictureTags by PictureTags.None {
            override suspend fun look(post: Post) = PictureLook.Seen(
                listOf(PredictedTag("hakurei_reimu", 0.95f, PredictedTag.Kind.CHARACTER), PredictedTag("witch_hat", 0.9f, PredictedTag.Kind.GENERAL)),
            )
        }

        loader(adapter, pictures).load(post("bare", source = SourceKey.HITOMI))

        assertEquals(listOf(listOf("hakurei reimu", "witch hat")), adapter.searches)
        assertEquals(listOf(SearchFacet.CHARACTER, SearchFacet.TAG), adapter.facets.single())
    }

    @Test
    fun `a failed pair search still widens to each tag (ADR 0344)`() = runTest {
        val adapter = SearchingAdapter(counts) { tags -> if (tags.size == 2) error("rejected") else listOf(post(tags.single())) }

        assertEquals(listOf("rare_dress", "red_eyes"), loader(adapter).load(seed).map { it.id.sourcePostId })
    }

    @Test
    fun `a source without a count lookup ranks by how rarely the tagger sees each tag (ADR 0344)`() = runTest {
        val searching = SearchingAdapter(emptyMap()) { (1..6).map { post("r$it") } }
        val plain = object : SourceAdapter by searching {}
        val store = RecordingTagStore().apply { put(SourceKey.DANBOORU, listOf(TagSuggestion("rare_dress", "trending", 9_000_000))) }
        val registry = FakeRegistry(listOf(plain))
        val pictures = object : PictureTags by PictureTags.None {
            override val library = MutableStateFlow(PredictedTagIndex(baseRates = mapOf("1girl" to 0.4, "red eyes" to 0.1, "rare dress" to 0.01)))
        }
        val loader = RelatedPostsLoader(registry, tagCounts = TagCountCoordinator(registry, store), pictures = pictures)

        loader.load(post("plain", "1girl", "red_eyes", "rare_dress"))

        assertEquals(listOf(listOf("rare_dress", "red_eyes")), searching.searches)
        assertTrue(searching.counted.isEmpty())
    }

    @Test
    fun `typed tags are counted by their own lookup, never the plain tag store (ADR 0344)`() = runTest {
        val searching = SearchingAdapter(mapOf("witch_hat" to 300, "bow" to 900), sourceKey = SourceKey.HITOMI) { (1..6).map { post("r$it") } }
        val faceted = object : SourceAdapter by searching, TagCountLookupSourceAdapter by searching, FacetedSearchSourceAdapter {
            override val supportedSearchScopes = setOf(FacetedSearchScope(SearchFacet.CHARACTER))
            override suspend fun autocompleteFaceted(prefix: String, scope: FacetedSearchScope, limit: Int) =
                listOf(FacetedTagSuggestion("hakurei_reimu", SearchFacet.CHARACTER, count = 40))
        }
        val registry = FakeRegistry(listOf(faceted))
        val loader = RelatedPostsLoader(registry, tagCounts = TagCountCoordinator(registry, RecordingTagStore()))

        loader.load(typed(SourceKey.HITOMI))

        assertEquals(listOf("witch_hat", "bow"), searching.counted.distinct())
        assertEquals(listOf(listOf("hakurei_reimu", "witch_hat")), searching.searches)
    }

    @Test
    fun `a character on a source without typed search is counted as a plain tag (ADR 0344)`() = runTest {
        val adapter = SearchingAdapter(mapOf("hakurei_reimu" to 40, "witch_hat" to 300, "bow" to 900)) { (1..6).map { post("r$it") } }

        loader(adapter).load(typed(SourceKey.DANBOORU))

        assertEquals(listOf(listOf("hakurei_reimu", "witch_hat")), adapter.searches)
    }

    private fun typed(source: SourceKey) = post("typed", source = source).copy(
        taxonomy = listOf(
            PostTaxonomyTerm("hakurei_reimu", SearchFacet.CHARACTER),
            PostTaxonomyTerm("witch_hat"),
            PostTaxonomyTerm("bow"),
        ),
    )

    @Test
    fun `a tagless post whose read fails reports the failure (ADR 0344)`() {
        val adapter = SearchingAdapter(counts, resolved = null, resolveFails = true) { (1..6).map { post("r$it") } }

        assertThrows(IllegalStateException::class.java) { runBlocking { loader(adapter).load(post("bare")) } }
        assertTrue(adapter.searches.isEmpty())
    }

    @Test
    fun `a post with nothing to search finds nothing and a failed search is reported`() = runTest {
        val silent = SearchingAdapter(emptyMap()) { error("unreachable") }
        assertEquals(emptyList<Post>(), loader(silent).load(post("plain", "highres")))
        assertTrue(silent.searches.isEmpty())

        val failing = SearchingAdapter(counts) { error("offline") }
        assertThrows(IllegalStateException::class.java) { runBlocking { loader(failing).load(seed) } }
    }

    private fun TestScope.search(adapter: SearchingAdapter): RareTagSearch {
        val registry = FakeRegistry(listOf(adapter))
        val tagCounts = TagCountCoordinator(registry, RecordingTagStore(), dispatcher = StandardTestDispatcher(testScheduler))
        return RareTagSearch(registry, tagCounts, PictureTags.None, PostResolutionFlights())
    }

    private fun loader(adapter: SearchingAdapter, pictures: PictureTags = PictureTags.None): RelatedPostsLoader {
        val registry = FakeRegistry(listOf(adapter))
        return RelatedPostsLoader(registry, tagCounts = TagCountCoordinator(registry, RecordingTagStore()), pictures = pictures)
    }

    private fun post(id: String, vararg tags: String, source: SourceKey = SourceKey.DANBOORU) =
        testPost(source, id).copy(canonicalTags = tags.toList(), rawTags = emptyList(), taxonomy = emptyList())

    private class SearchingAdapter(
        private val counts: Map<String, Int>,
        termLimit: SearchTermLimit? = null,
        private val resolved: Post? = null,
        animatedTerm: AnimatedSearchTerm? = null,
        private val resolveFails: Boolean = false,
        override val sourceKey: SourceKey = SourceKey.DANBOORU,
        private val results: suspend (List<String>) -> List<Post>,
    ) : SourceAdapter, TagCountLookupSourceAdapter {
        val searches: MutableList<List<String>> = Collections.synchronizedList(mutableListOf())
        val counted = mutableListOf<String>()
        val facets: MutableList<List<SearchFacet>> = Collections.synchronizedList(mutableListOf())
        val sorts: MutableList<SortMode> = Collections.synchronizedList(mutableListOf())
        override val capabilities = SourceCapabilities(
            supportsSortNewest = true,
            supportsSortPopular = false,
            supportsSortTop = false,
            supportsSortRandom = false,
            supportsExcludeTagsServerSide = false,
            mediaLinksExpire = false,
            listingOmitsPages = false,
            searchTermLimit = termLimit,
            animatedTerm = animatedTerm,
        )

        override suspend fun search(query: Query, pageToken: String?): Page<Post> {
            searches += query.includeTags
            facets += query.includeTerms.map(SearchTerm::facet)
            sorts += query.sort
            return Page(results(query.includeTags), null)
        }

        override suspend fun fetchTagCounts(tags: List<String>): Map<String, Int> {
            counted += tags
            return counts.filterKeys { it in tags }
        }
        override suspend fun trendingTags(limit: Int): List<TagSuggestion> = emptyList()
        override suspend fun autocompleteTags(prefix: String, limit: Int): List<TagSuggestion> = emptyList()
        override suspend fun resolvePost(id: PostId): Post? = if (resolveFails) error("offline") else resolved
    }
}
