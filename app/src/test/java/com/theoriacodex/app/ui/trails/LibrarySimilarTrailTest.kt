package com.theoriacodex.app.ui.trails

import com.theoriacodex.app.post.FileMirrorIndex
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.app.trails.TrailPager
import com.theoriacodex.app.ui.navigation.TrailOutcome
import com.theoriacodex.app.ui.navigation.TrailRequest
import com.theoriacodex.app.ui.trails.TrailTestData.post
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.LibraryCopy
import com.theoriacodex.domain.vision.LibraryScope
import com.theoriacodex.domain.vision.LibraryMatch
import com.theoriacodex.domain.vision.LikenessSearch
import com.theoriacodex.domain.vision.PictureLikeness
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySimilarTrailTest {
    private val seed = post("seed")
    private val similar = TrailRequest.Similar(seed)
    private val library = TrailRequest.LibrarySimilar(seed)
    private val scope = LibraryScope("profile-main", setOf("mine"))

    @Test fun `Similar falls back to the Library when online Similar fails, finds nothing or is too slow, and then reports the Library's answer (ADR 0245)`() = runTest {
        val opened = ArrayList<TrailRequest>()
        var ready = true
        suspend fun open(online: suspend () -> TrailOutcome, saved: TrailOutcome = TrailOutcome.Opened): TrailOutcome {
            opened.clear()
            return openSimilar(similar, online = true, library = { ready }, open = { request ->
                opened += request
                if (request is TrailRequest.Similar) online() else saved
            })
        }

        assertEquals(TrailOutcome.Opened, open({ TrailOutcome.Opened }))
        assertEquals(listOf<TrailRequest>(similar), opened)
        for (online in listOf<suspend () -> TrailOutcome>({ TrailOutcome.Failed }, { TrailOutcome.Empty }, { awaitCancellation() })) {
            assertEquals(TrailOutcome.Opened, open(online))
            assertEquals(listOf(similar, library), opened)
        }
        assertEquals(TrailOutcome.Empty, open({ TrailOutcome.Failed }, saved = TrailOutcome.Empty))
        assertEquals(TrailOutcome.Failed, open({ TrailOutcome.Empty }, saved = TrailOutcome.Failed))
        ready = false
        assertEquals(TrailOutcome.Opened, open({ ready = true; TrailOutcome.Failed }))
        assertEquals(listOf(similar, library), opened)
    }

    @Test fun `without online Similar the Library opens directly, and without a ready model Similar stays online only (ADR 0245)`() = runTest {
        val opened = ArrayList<TrailRequest>()
        val open: suspend (TrailRequest) -> TrailOutcome = { request -> opened += request; TrailOutcome.Empty }

        openSimilar(similar, online = false, library = { true }, open = open)
        assertEquals(listOf<TrailRequest>(library), opened)
        opened.clear()
        openSimilar(similar, online = true, library = { false }, open = open)
        assertEquals(listOf<TrailRequest>(similar), opened)
    }

    @Test fun `the Library level lists saved look-alikes in order, skips posts no longer saved and the seed's file mirrors, honours Animated only and stops at thirty (ADR 0245)`() =
        runTest {
            val saved = (0 until 40).associate { index ->
                val id = PostId(SourceKey.PIXIV, "p$index")
                id to post(id.sourcePostId).copy(canonicalTags = if (index % 2 == 0) listOf("animated") else emptyList())
            }
            val likeness = FakeLikeness(LikenessSearch.Found(saved.keys.map { LibraryMatch(it, 0.9f) } + LibraryMatch(PostId(SourceKey.PIXIV, "gone"), 0.8f)))
            val mirrors = FileMirrorIndex().apply {
                learnPictures(mapOf(seed.id to 7L, PostId(SourceKey.PIXIV, "p1") to 7L))
                learn(listOf(seed, saved.getValue(PostId(SourceKey.PIXIV, "p1"))), stored = true)
            }

            val all = librarySimilarTrailPager(likeness, seed, scope, libraryTrailFilters(SearchVisibilityFilters()), saved::get, mirrors).next()
            val animated = librarySimilarTrailPager(likeness, seed, scope, SearchVisibilityFilters(animatedOnly = true), saved::get, FileMirrorIndex()).next().posts

            assertEquals((0..30).map { "p$it" } - "p1", all.posts.map { it.id.sourcePostId })
            assertEquals(false, all.canLoadMore)
            assertEquals(Triple(seed, mirrors.copiesOf(seed), true), likeness.asked.first())
            assertEquals(scope, likeness.scopes.first())
            assertTrue(PostId(SourceKey.PIXIV, "p1") in likeness.asked.first().second)
            assertEquals((0 until 40 step 2).map { "p$it" }, animated.map { it.id.sourcePostId })
            likeness.answer = LikenessSearch.Failed
            assertThrows(IllegalStateException::class.java) {
                kotlinx.coroutines.runBlocking { librarySimilarTrailPager(likeness, seed, scope, SearchVisibilityFilters(), saved::get, FileMirrorIndex()).next() }
            }
        }

    @Test fun `under Animated only a look-alike whose best copy is a still shows its animated copy, and without filters only the best copy (ADR 0245)`() =
        runTest {
            val (still, other) = post("still") to post("other")
            val animated = post("animated").copy(canonicalTags = listOf("animated"))
            val saved = listOf(still, animated, other).associateBy(Post::id)
            val copies = listOf(PostId(SourceKey.PIXIV, "gone"), animated.id)
            val likeness = FakeLikeness(LikenessSearch.Found(listOf(LibraryMatch(still.id, 0.9f, copies), LibraryMatch(other.id, 0.8f))))
            suspend fun level(filters: SearchVisibilityFilters) =
                librarySimilarTrailPager(likeness, seed, scope, filters, saved::get, FileMirrorIndex()).next().posts.map { it.id.sourcePostId }

            assertEquals(listOf("animated"), level(SearchVisibilityFilters(animatedOnly = true)))
            assertEquals(listOf("still", "other"), level(libraryTrailFilters(SearchVisibilityFilters())))
        }

    @Test fun `a Library level keeps Animated only and never hides liked, saved or watched posts, and Similar specs such as For You's stay online (ADR 0245)`() {
        val parent = SearchVisibilityFilters(animatedOnly = true, hideLiked = true, hideSaved = true, hideWatched = true)
        val pager = TrailPager { error("unused") }
        val sources = object : TrailSources {
            var filters: SearchVisibilityFilters? = null
            override fun tag(query: Query) = pager
            override fun creator(creator: CreatorProfile) = null
            override fun similar(seed: Post) = null
            override fun librarySimilar(seed: Post, filters: SearchVisibilityFilters) = pager.also { this.filters = filters }
        }

        val spec = trailSpec(library, sources, parent)

        assertEquals("Similar in Library", spec?.label)
        assertNull(spec?.query)
        assertEquals(SearchVisibilityFilters(animatedOnly = true), sources.filters)
        assertNull(trailSpec(similar, sources, parent))
        assertTrue(trailSpec(library, object : TrailSources {
            override fun tag(query: Query) = pager
            override fun creator(creator: CreatorProfile) = null
            override fun similar(seed: Post) = null
        }) == null)
    }

    private class FakeLikeness(var answer: LikenessSearch) : PictureLikeness {
        val asked = ArrayList<Triple<Post, Set<PostId>, Boolean>>()
        val scopes = ArrayList<LibraryScope>()
        override val ready = MutableStateFlow(true)
        override val revision = MutableStateFlow(0L)

        override suspend fun similar(post: Post, scope: LibraryScope, limit: Int, analyse: Boolean, exclude: Set<PostId>): LikenessSearch {
            scopes += scope
            asked += Triple(post, exclude, analyse)
            return answer
        }

        override suspend fun copies(hash: Long?, embedding: ByteArray?, embeddingModelId: String?): List<LibraryCopy> = emptyList()

        override suspend fun codexLikeness(embedding: ByteArray, modelId: String, codexIds: Set<String>, perCodex: Int) = emptyMap<String, List<Float>>()

        override suspend fun copyCandidates(profileId: String, targetCodexId: String, comparisonCodexIds: Set<String>) = emptyMap<String, Set<PostId>>()

        override suspend fun saveLikeness(posts: List<Post>, analyse: Boolean, codexIds: Set<String>) = emptyMap<String, List<Float>>()
    }
}
