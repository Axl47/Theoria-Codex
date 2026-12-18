package com.theoriacodex.app.related

import com.theoriacodex.app.search.RecordingTagStore
import com.theoriacodex.app.search.TagCountCoordinator
import com.theoriacodex.app.search.TestRegistry
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.adapter.SourceCapabilities
import com.theoriacodex.domain.adapter.TagCountLookupSourceAdapter
import com.theoriacodex.domain.adapter.TagSuggestion
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.query.SearchTermLimit
import com.theoriacodex.domain.vision.PictureLook
import com.theoriacodex.domain.vision.PictureTags
import com.theoriacodex.domain.vision.PredictedTag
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
        assertEquals(listOf(listOf("rare_dress", "red_eyes"), listOf("rare_dress"), listOf("red_eyes")), adapter.searches)
    }

    @Test
    fun `a one term source searches single tags only (ADR 0344)`() = runTest {
        val adapter = SearchingAdapter(counts, SearchTermLimit(maxTerms = 1)) { emptyList() }

        assertEquals(emptyList<Post>(), loader(adapter).load(seed))
        assertEquals(listOf(listOf("rare_dress"), listOf("red_eyes")), adapter.searches)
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
        val adapter = SearchingAdapter(mapOf("witch hat" to 90)) { (1..6).map { post("r$it") } }
        val pictures = object : PictureTags by PictureTags.None {
            override suspend fun look(post: Post) = PictureLook.Seen(
                listOf(PredictedTag("witch hat", 0.9f, PredictedTag.Kind.GENERAL), PredictedTag("doubtful", 0.4f, PredictedTag.Kind.GENERAL)),
            )
        }

        loader(adapter, pictures).load(bare)

        assertEquals(listOf(listOf("witch hat")), adapter.searches)
    }

    @Test
    fun `a post with nothing to search finds nothing and a failed search is reported`() = runTest {
        val silent = SearchingAdapter(emptyMap()) { error("unreachable") }
        assertEquals(emptyList<Post>(), loader(silent).load(post("plain", "highres")))
        assertTrue(silent.searches.isEmpty())

        val failing = SearchingAdapter(counts) { error("offline") }
        assertThrows(IllegalStateException::class.java) { runBlocking { loader(failing).load(seed) } }
    }

    private fun loader(adapter: SearchingAdapter, pictures: PictureTags = PictureTags.None): RelatedPostsLoader {
        val registry = TestRegistry(listOf(adapter))
        return RelatedPostsLoader(registry, tagCounts = TagCountCoordinator(registry, RecordingTagStore(), { _, tag -> tag }), pictures = pictures)
    }

    private fun post(id: String, vararg tags: String) = testPost(SourceKey.DANBOORU, id).copy(canonicalTags = tags.toList(), rawTags = emptyList(), taxonomy = emptyList())

    private class SearchingAdapter(
        private val counts: Map<String, Int>,
        termLimit: SearchTermLimit? = null,
        private val results: (List<String>) -> List<Post>,
    ) : SourceAdapter, TagCountLookupSourceAdapter {
        val searches = mutableListOf<List<String>>()
        val sorts = mutableListOf<SortMode>()
        override val sourceKey = SourceKey.DANBOORU
        override val capabilities = SourceCapabilities(
            supportsSortNewest = true,
            supportsSortPopular = false,
            supportsSortTop = false,
            supportsSortRandom = false,
            supportsExcludeTagsServerSide = false,
            mediaLinksExpire = false,
            listingOmitsPages = false,
            searchTermLimit = termLimit,
        )

        override suspend fun search(query: Query, pageToken: String?): Page<Post> {
            searches += query.includeTags
            sorts += query.sort
            return Page(results(query.includeTags), null)
        }

        override suspend fun fetchTagCounts(tags: List<String>): Map<String, Int> = counts.filterKeys { it in tags }
        override suspend fun trendingTags(limit: Int): List<TagSuggestion> = emptyList()
        override suspend fun autocompleteTags(prefix: String, limit: Int): List<TagSuggestion> = emptyList()
        override suspend fun resolvePost(id: PostId): Post? = null
    }
}
