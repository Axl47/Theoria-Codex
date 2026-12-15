package com.theoriacodex.app.recommend

import com.theoriacodex.data.repository.LifetimeStatistics
import com.theoriacodex.data.repository.LikedPost
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.data.repository.SearchedTagKey
import com.theoriacodex.data.repository.StatisticsTagKey
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TagAffinityTest {
    private val source = SourceKey.GELBOORU

    @Test
    fun `a tag on most watched posts is universal, so specific liked tags lead (ADR 0087)`() {
        val likes = List(10) { index -> like(if (index < 7) listOf("image", "fox") else listOf("fox_ears")) }
        val watched = statistics(watched = 100, "image" to 95, "fox" to 10, "fox_ears" to 4)
        val inputs = tagAffinityInputs(likes, emptyList(), emptyList(), emptyList(), watched, nowEpochMs = 0L)

        val ranked = tagAffinities(post("image", "fox_ears", "fox", "tree"), inputs)

        assertEquals(listOf("fox", "fox_ears", "tree"), ranked.filterNot { it.universal }.map { it.tag })
        assertTrue(ranked.single { it.tag == "image" }.universal)
        assertFalse(ranked.single { it.tag == "image" }.informative)
    }

    @Test
    fun `saved tags, saved searches and repeated searches outrank incidental Likes (ADR 0087)`() {
        val likes = listOf(like(listOf("sky")), like(listOf("sky")))
        val wolf = SearchedTagKey(source, SearchTerm("Wolf"))
        val river = SearchedTagKey(source, SearchTerm("river"))
        val stats = LifetimeStatistics(searchesByTag = mapOf(wolf to 2L, river to 1L), searchedOn = mapOf(wolf to LocalDate.EPOCH, river to LocalDate.EPOCH))
        val saved = SavedSearchEntry("s", "Rivers", RecentSearchEntry(query("river"), "h", 0L), 0L)
        val inputs = tagAffinityInputs(likes, emptyList(), listOf("cat"), listOf(saved), stats, nowEpochMs = 0L)

        val order = tagAffinities(post("sky", "cat", "river", "wolf", "tree"), inputs).map { it.tag }

        assertEquals(listOf("cat", "river", "wolf", "sky", "tree"), order)
    }

    @Test
    fun `a saved search is an explicit interest only for a profile that has searched or kept its tag (ADR 0297)`() {
        val saved = SavedSearchEntry("s", "Rivers", RecentSearchEntry(query("River"), "h", 0L), 0L)
        fun explicit(
            likes: List<LikedPost> = emptyList(),
            codex: List<Post> = emptyList(),
            savedTags: List<String> = emptyList(),
            statistics: LifetimeStatistics = LifetimeStatistics(),
        ) = tagAffinityInputs(likes, codex, savedTags, listOf(saved), statistics, nowEpochMs = 0L).explicit

        assertEquals(emptySet<String>(), explicit())
        assertEquals(emptySet<String>(), explicit(statistics = statistics(watched = 100, "river" to 10)))
        assertEquals(setOf("cat"), explicit(likes = listOf(like(listOf("sky"))), savedTags = listOf("cat")))
        assertEquals(setOf("river"), explicit(statistics = LifetimeStatistics(searchesByTag = mapOf(SearchedTagKey(source, SearchTerm("river")) to 1L))))
        assertEquals(setOf("river"), explicit(likes = listOf(like(listOf("river")))))
        assertEquals(setOf("river"), explicit(codex = listOf(post("river"))))
    }

    @Test
    fun `one search across several sources is not a repeated search (ADR 0085)`() {
        val keys = listOf(SearchedTagKey(SourceKey.GELBOORU, SearchTerm("wolf")), SearchedTagKey(SourceKey.DANBOORU, SearchTerm("wolf")))
        val stats = LifetimeStatistics(searchesByTag = keys.associateWith { 1L }, searchedOn = keys.associateWith { LocalDate.EPOCH })

        assertFalse("wolf" in tagAffinityInputs(emptyList(), emptyList(), emptyList(), emptyList(), stats, nowEpochMs = 0L).explicit)
    }

    @Test
    fun `two spellings of one searched tag make a repeated search, and an artist and a tag of the same name do not (ADR 0085, 0279)`() {
        val keys = listOf(
            SearchedTagKey(source, SearchTerm("wolf")),
            SearchedTagKey(source, SearchTerm("Wolf")),
            SearchedTagKey(source, SearchTerm("fox")),
            SearchedTagKey(source, SearchTerm("fox", SearchFacet.ARTIST, "artist")),
        )
        val stats = LifetimeStatistics(searchesByTag = keys.associateWith { 1L }, searchedOn = keys.associateWith { LocalDate.EPOCH })

        assertEquals(setOf("wolf"), tagAffinityInputs(emptyList(), emptyList(), emptyList(), emptyList(), stats, nowEpochMs = 0L).explicit)
    }

    @Test
    fun `Codex posts count as interest like Likes do (ADR 0087)`() {
        val inputs = tagAffinityInputs(emptyList(), listOf(post("moth"), post("moth", "lamp")), emptyList(), emptyList(), LifetimeStatistics(), nowEpochMs = 0L)

        assertEquals(listOf("moth", "lamp", "tree"), tagAffinities(post("tree", "lamp", "moth"), inputs).map { it.tag })
    }

    @Test
    fun `a Like learns every tag of the Library's copy of its post, not only the ones it stored (ADR 0085)`() {
        val inputs = tagAffinityInputs(listOf(like(listOf("aardvark"), id = "aardvark-zebra")), listOf(post("aardvark", "zebra")),
            emptyList(), emptyList(), LifetimeStatistics(), nowEpochMs = 0L)

        assertEquals(listOf("aardvark", "zebra"), inputs.liked.single().tags)
        val sparse = tagAffinityInputs(listOf(like(listOf("aardvark", "moth"), id = "zebra")), listOf(post("zebra")),
            emptyList(), emptyList(), LifetimeStatistics(), nowEpochMs = 0L)
        assertEquals(listOf("zebra", "aardvark", "moth"), sparse.liked.single().tags)
        assertEquals(1, inputs.likedCounts["zebra"])
        assertEquals(1, inputs.keptByTag[source]?.get("zebra"))
    }

    @Test
    fun `a post both Liked and in a Codex is one point of interest (ADR 0085, 0087)`() {
        val inputs = tagAffinityInputs(listOf(like(listOf("moth"))), listOf(post("moth")), emptyList(), emptyList(), LifetimeStatistics(), nowEpochMs = 0L)

        assertEquals(1.0, inputs.interest.getValue("moth"), 0.0)
        assertEquals(mapOf(source to 1), inputs.keptBySource)
    }

    @Test
    fun `a tag on nearly every post of the feed at hand is universal there (ADR 0087)`() {
        val feed = List(10) { index -> post("animated", "tag$index") }
        val share = feedTagShare(feed)

        assertTrue(tagAffinities(post("animated", "tag1"), TagAffinityInputs.Empty, share).single { it.tag == "animated" }.universal)
        assertEquals(emptyMap<String, Double>(), feedTagShare(feed.take(9)))
    }

    @Test
    fun `before enough watched posts, Likes alone mark a tag universal unless it was chosen explicitly (ADR 0087)`() {
        val likes = List(5) { like(listOf("solo", "cat")) }
        val inputs = tagAffinityInputs(likes, emptyList(), listOf("cat"), emptyList(), statistics(watched = 5, "solo" to 5), nowEpochMs = 0L)

        val ranked = tagAffinities(post("solo", "cat"), inputs).associateBy { it.tag }

        assertTrue(ranked.getValue("solo").universal)
        assertFalse(ranked.getValue("cat").universal)
    }

    @Test
    fun `with enough history a tag must be clearly more common in what was kept than in what was watched (ADR 0087)`() {
        val likes = List(40) { index ->
            like(listOfNotNull("blush".takeIf { index % 2 == 0 }, "miku".takeIf { index % 4 == 0 }, "tree"), "$index")
        }
        val watched = statistics(watched = 400, "blush" to 190, "miku" to 12, "tree" to 400)
        val inputs = tagAffinityInputs(likes, emptyList(), emptyList(), emptyList(), watched, nowEpochMs = 0L)

        val ranked = tagAffinities(post("blush", "tree", "miku"), inputs)

        assertEquals("miku", ranked.first().tag)
        assertEquals(listOf("miku"), ranked.filter { it.informative }.map { it.tag })
        assertFalse(ranked.single { it.tag == "blush" }.universal)
    }

    @Test
    fun `a tag too rare in what was watched to judge is still offered, after the proven ones (ADR 0087)`() {
        val likes = List(40) { index -> like(listOfNotNull("miku".takeIf { index % 4 == 0 }, "tree"), "$index") }
        val watched = statistics(watched = 400, "miku" to 12, "tree" to 400, "fox" to 1, "dog" to 40, "owl" to 2)
        val inputs = tagAffinityInputs(likes, emptyList(), emptyList(), emptyList(), watched, nowEpochMs = 0L)

        val offered = tagAffinities(post("dog", "owl", "fox", "miku"), inputs).filter { it.informative }.map { it.tag }

        assertEquals(listOf("miku", "fox", "owl"), offered)
    }

    @Test
    fun `text drawn on the image is never offered unless chosen, however specific (ADR 0072)`() {
        val likes = List(40) { index -> like(listOfNotNull("artist_name".takeIf { index % 4 == 0 }, "tree"), "$index") }
        val watched = statistics(watched = 400, "artist_name" to 12, "tree" to 400, "watermark" to 1, "bluesky_username" to 1)
        val inputs = tagAffinityInputs(likes, emptyList(), emptyList(), emptyList(), watched, nowEpochMs = 0L)
        val chosen = tagAffinityInputs(likes, emptyList(), listOf("watermark"), emptyList(), watched, nowEpochMs = 0L)

        val post = post("artist_name", "watermark", "bluesky_username")
        assertEquals(emptyList<String>(), tagAffinities(post, inputs).filter { it.informative }.map { it.tag })
        assertEquals(listOf("watermark"), tagAffinities(post, chosen).filter { it.informative }.map { it.tag })
    }

    @Test
    fun `a tag about the file is never offered unless chosen, however much more often it is kept (ADR 0072)`() {
        val likes = List(40) { index -> like(listOfNotNull("audible_music".takeIf { index % 4 == 0 }, "tree"), "$index") }
        val watched = statistics(watched = 400, "audible_music" to 12, "tree" to 400, "3d" to 1, "longer_than_one_minute" to 1, "fox" to 1)
        val inputs = tagAffinityInputs(likes, emptyList(), emptyList(), emptyList(), watched, nowEpochMs = 0L)
        val chosen = tagAffinityInputs(likes, emptyList(), listOf("3d"), emptyList(), watched, nowEpochMs = 0L)

        val post = post("audible_music", "3d", "longer_than_one_minute", "fox")
        assertEquals(listOf("fox"), tagAffinities(post, inputs).filter { it.informative }.map { it.tag })
        assertEquals(listOf("3d", "fox"), tagAffinities(post, chosen).filter { it.informative }.map { it.tag })
    }

    @Test
    fun `lift compares each source with itself, and a chosen tag on most watched posts is still universal (ADR 0087)`() {
        val kept = List(30) { index -> like(listOf("tree", "moth"), "$index") } +
            List(30) { index -> LikedPost("profile", PostId(SourceKey.DANBOORU, "d$index"), 0L, listOf("tree", "moth")) }
        val watched = LifetimeStatistics(
            watchedBySource = mapOf(source to 300L, SourceKey.DANBOORU to 300L),
            watchedByTag = mapOf(
                StatisticsTagKey(source, "tree") to 280L, StatisticsTagKey(source, "moth") to 3L,
                StatisticsTagKey(SourceKey.DANBOORU, "tree") to 20L, StatisticsTagKey(SourceKey.DANBOORU, "moth") to 150L,
            ),
        )
        val inputs = tagAffinityInputs(kept, emptyList(), listOf("tree"), emptyList(), watched, nowEpochMs = 0L)

        assertEquals(30.5 / 31 / (3.0 / 300), inputs.lift(source, "moth")!!, 1e-9)
        assertEquals(30.5 / 31 / (150.0 / 300), inputs.lift(SourceKey.DANBOORU, "moth")!!, 1e-9)
        assertEquals(null, inputs.lift(SourceKey.NHENTAI, "moth"))
        val tree = tagAffinities(post("tree", "moth"), inputs).single { it.tag == "tree" }
        assertTrue(tree.universal)
        assertFalse(tree.informative)
        assertFalse(tree.proven)
    }

    @Test
    fun `a source with plenty watched but too few kept posts has no lift yet (ADR 0087)`() {
        fun inputs(kept: Int) = tagAffinityInputs(
            List(kept) { index -> like(listOf("moth"), "$index") }, emptyList(), emptyList(), emptyList(), statistics(watched = 300, "moth" to 3), nowEpochMs = 0L,
        )

        assertEquals(null, inputs(3).lift(source, "moth"))
        assertTrue(inputs(60).lift(source, "moth")!! > 10)
    }

    @Test
    fun `a tag kept once is a guess, however rare in what was watched (ADR 0087)`() {
        val kept = List(30) { index -> like(listOfNotNull("tree", "moth".takeIf { index == 0 }), "$index") }
        val inputs = tagAffinityInputs(kept, emptyList(), emptyList(), emptyList(), statistics(watched = 300, "tree" to 280, "moth" to 1), nowEpochMs = 0L)

        val moth = inputs.affinity(source, "moth")

        assertTrue(inputs.lift(source, "moth")!! > 10)
        assertFalse(moth.proven)
        assertTrue(moth.informative)
    }

    @Test
    fun `a tag dropped from a full source reads at most the source's floor, so its lift on kept posts cannot spike (ADR 0087)`() {
        val kept = List(30) { index -> like(listOfNotNull("tree", "moth".takeIf { index < 3 }), "$index") }
        val exact = statistics(watched = 300, "tree" to 280, "moth" to 3)
        val dropped = statistics(watched = 300, "tree" to 280)
            .copy(watchedBySource = mapOf(source to 300L, SourceKey.DANBOORU to 300L), watchedTagFloors = mapOf(source to 4L))
        val before = tagAffinityInputs(kept, emptyList(), emptyList(), emptyList(), exact, nowEpochMs = 0L)
        val after = tagAffinityInputs(kept, emptyList(), emptyList(), emptyList(), dropped, nowEpochMs = 0L)

        assertEquals(4.0 / 300, after.watchedShareAtMost(source, "moth")!!, 1e-9)
        assertEquals(0.0, after.watchedShareAtMost(SourceKey.DANBOORU, "moth")!!, 0.0)
        assertEquals(280.0 / 300, after.watchedShareAtMost(source, "tree")!!, 1e-9)
        assertEquals(3.5 / 31 / (4.0 / 300), after.lift(source, "moth")!!, 1e-9)
        assertTrue(after.lift(source, "moth")!! <= before.lift(source, "moth")!!)
    }

    @Test
    fun `a count inherited from the floor never makes a tag universal or a picture tag proven (ADR 0087)`() {
        val floored = statistics(watched = 300, "tree" to 155).copy(watchedTagFloors = mapOf(source to 30L))
        val inputs = tagAffinityInputs(emptyList(), emptyList(), listOf("tree"), emptyList(), floored, nowEpochMs = 0L)
        val pictures = PictureEvidence(keptByTag = mapOf("fox" to 3.0), postsByTag = mapOf("fox" to 3), kept = 30)

        assertEquals(125.0 / 300, inputs.watchedShare(source, "tree")!!, 1e-9)
        assertFalse(inputs.affinity(source, "tree").universal)
        assertFalse(inputs.copy(pictures = pictures).pictureAffinity(source, "fox", "fox").proven)
        assertTrue(inputs.copy(pictures = pictures, watchedTagFloors = emptyMap()).pictureAffinity(source, "fox", "fox").proven)
    }

    @Test
    fun `a dropped tag kept once stays too rare to judge, so it can still be guessed (ADR 0087)`() {
        val kept = List(30) { index -> like(listOfNotNull("tree", "moth".takeIf { index == 0 }), "$index") }
        val dropped = statistics(watched = 300, "tree" to 280).copy(watchedTagFloors = mapOf(source to 30L))
        val inputs = tagAffinityInputs(kept, emptyList(), emptyList(), emptyList(), dropped, nowEpochMs = 0L)

        val moth = inputs.affinity(source, "moth")

        assertTrue(moth.informative)
        assertFalse(moth.proven)
    }

    @Test
    fun `a chosen tag's weight, scaled by how recently it was searched, moves to its spelling on the source For You fills (ADR 0085)`() {
        val inputs = TagAffinityInputs(keptInterest = mapOf("fox" to 1.0), standing = setOf("fox", "tree", "cat"), searched = mapOf("wolf" to 0.5))

        val spelled = inputs.respellChosen { tag -> mapOf("fox" to "Kitsune", "tree" to "tree", "wolf" to "Okami")[tag] }

        assertEquals(setOf("kitsune", "tree", "cat", "okami"), spelled.explicit)
        assertEquals(mapOf("fox" to 1.0, "tree" to 3.0, "cat" to 3.0, "kitsune" to 3.0, "okami" to 1.5), spelled.interest)
    }

    private fun like(tags: List<String>, id: String = tags.joinToString("-")) = LikedPost("profile", PostId(source, id), 0L, tags)

    private fun statistics(watched: Long, vararg tags: Pair<String, Long>) = LifetimeStatistics(
        watchedBySource = mapOf(source to watched),
        watchedByTag = tags.associate { (tag, count) -> StatisticsTagKey(source, tag) to count },
    )

    private fun query(vararg tags: String) = Query(QueryMode.Source(source), tags.toList(), emptyList(), SortMode.NEWEST, null, null)

    private fun post(vararg tags: String) = Post(
        id = PostId(source, tags.joinToString("-")), preview = ImageRef(null, null, null), full = null,
        pageUrl = null, width = null, height = null, canonicalTags = tags.toList(), rawTags = emptyList(),
        authorName = null, createdAtEpochMs = null,
    )
}
