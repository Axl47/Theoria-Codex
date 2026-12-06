package com.theoriacodex.app.recommend

import com.theoriacodex.data.repository.LifetimeStatistics
import com.theoriacodex.data.repository.LikedPost
import com.theoriacodex.data.repository.SearchedTagKey
import com.theoriacodex.data.repository.StatisticsTagKey
import com.theoriacodex.data.repository.repositoryTestPost
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
import java.time.LocalDate
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TagRecencyTest {
    private val source = SourceKey.GELBOORU

    @Test fun `a like loses half its weight every sixty days and a future date counts as today (ADR 0248)`() {
        assertEquals(1.0, recencyWeight(-DAY), 0.0)
        assertEquals(0.5, recencyWeight(HALF_LIFE_DAYS * DAY), 1e-12)
        assertEquals(0.25, MIN_EXPLICIT_SEARCH_WEIGHT, 1e-12)
    }

    @Test fun `before enough history, three recent likes lead ten from six months ago (ADR 0248)`() {
        val likes = likes("old", 10, daysAgo = 200) + likes("fresh", 3, daysAgo = 5)

        assertEquals("fresh", anchors(inputs(likes)).first())
    }

    @Test fun `with history, three recent kept posts lead ten old ones of equal lift`() {
        val inputs = history()

        assertEquals(inputs.lift(source, "old")!!, inputs.lift(source, "fresh")!!, 1e-9)
        assertTrue(inputs.affinity(source, "old").proven)
        assertEquals("fresh", anchors(inputs).first())
    }

    @Test fun `the recent lead survives the picker's jitter`() {
        val inputs = history()
        val picker = ForYouInterests.prepare(source, inputs.liked.map { it.tags }, inputs)

        repeat(50) { seed -> assertEquals("fresh", picker.pick(random = Random(seed)).first().tags.first()) }
    }

    @Test fun `Codex saves weigh by when they were saved, and a post with no save date weighs as new`() {
        val old = posts("old", 10)
        val fresh = posts("fresh", 3)
        val undated = posts("undated", 1)
        val dates = old.associate { it.id to NOW - 200 * DAY } + fresh.associate { it.id to NOW - 5 * DAY }

        val inputs = tagAffinityInputs(emptyList(), old + fresh + undated, emptyList(), emptyList(), LifetimeStatistics(), NOW, saveDates = dates)

        assertEquals("fresh", anchors(inputs, old.first().id.source).first())
        assertEquals(1.0, inputs.keptInterest.getValue("undated"), 1e-12)
    }

    @Test fun `a picture-only lead fades in volume but stays a proven candidate`() {
        val kept = posts("x", 30)
        val index = PredictedTagIndex(
            byPost = kept.take(12).associate { it.id to listOf(PredictedTag("cat_ears", 0.9f, PredictedTag.Kind.GENERAL)) } +
                kept.drop(12).associate { it.id to listOf(PredictedTag("tree", 0.9f, PredictedTag.Kind.GENERAL)) },
            baseRates = mapOf("cat ears" to 0.01, "tree" to 0.01),
        )
        fun savedDaysAgo(days: Int) = tagAffinityInputs(
            emptyList(), kept, emptyList(), emptyList(), LifetimeStatistics(), NOW, index, kept.associate { it.id to NOW - days * DAY },
        )
        val faded = savedDaysAgo(200)
        val recent = savedDaysAgo(0)
        val postSource = kept.first().id.source

        assertTrue("cat ears" in faded.pictures.candidates)
        assertTrue(faded.pictureAffinity(postSource, "cat ears", "cat_ears").proven)
        assertTrue(faded.pictureAffinity(postSource, "cat ears", "cat_ears").score < recent.pictureAffinity(postSource, "cat ears", "cat_ears").score)
        val picked = ForYouInterests.prepare(postSource, emptyList(), faded, pictureCandidates = mapOf("cat_ears" to "cat ears")).pick()
        assertTrue(picked.toString(), picked.any { "cat_ears" in it.tags })
    }

    @Test fun `a tag searched twice counts as chosen only while its last search is recent`() {
        val sky = likes("sky", 1, daysAgo = 0)
        fun searched(vararg keys: Triple<SourceKey, Long, Int>, tag: String = "wolf") = inputs(
            sky,
            LifetimeStatistics(
                searchesByTag = keys.associate { (from, count, _) -> SearchedTagKey(from, SearchTerm(tag)) to count },
                searchedOn = keys.associate { (from, _, daysAgo) -> SearchedTagKey(from, SearchTerm(tag)) to day(daysAgo) },
            ),
        )

        assertEquals(listOf("sky"), anchors(searched(Triple(source, 2L, 200))))
        assertEquals("wolf", anchors(searched(Triple(source, 2L, 1))).first())
        assertFalse("wolf" in searched(Triple(source, 2L, 200), Triple(SourceKey.DANBOORU, 1L, 1)).explicit)
        assertFalse("wolf" in inputs(sky, LifetimeStatistics(searchesByTag = mapOf(SearchedTagKey(source, SearchTerm("wolf")) to 5L))).explicit)
    }

    @Test fun `time passing without a like lets a saved tag overtake fading likes`() {
        val inputs = inputs(likes("newt", 4, daysAgo = 0) + likes("moss", 2, daysAgo = 400), savedTags = listOf("owl"))

        assertEquals("newt", anchors(inputs).first())
        assertEquals("owl", anchors(inputs.agedTo(NOW + HALF_LIFE_DAYS * DAY)).first())
    }

    @Test fun `a repeated search stops counting as chosen once it is more than two half-lives old`() {
        val wolf = SearchedTagKey(source, SearchTerm("wolf"))
        val inputs = inputs(emptyList(), LifetimeStatistics(searchesByTag = mapOf(wolf to 2L), searchedOn = mapOf(wolf to day(1))))

        assertTrue("wolf" in inputs.agedTo(NOW + 118 * DAY).explicit)
        assertFalse("wolf" in inputs.agedTo(NOW + 120 * DAY).explicit)
    }

    @Test fun `aging inputs equals building them later, for undated saves and dates after the snapshot too (ADR 0087)`() {
        val wolf = SearchedTagKey(source, SearchTerm("wolf"))
        val fox = SearchedTagKey(SourceKey.DANBOORU, SearchTerm("fox"))
        val bat = SearchedTagKey(source, SearchTerm("bat"))
        val saved = posts("moth", 4)
        val undated = posts("undated", 1)
        val ahead = posts("ahead", 2)
        val index = PredictedTagIndex((saved + undated + ahead).associate { it.id to listOf(PredictedTag("cat_ears", 0.9f, PredictedTag.Kind.GENERAL)) })
        val statistics = LifetimeStatistics(
            watchedBySource = mapOf(source to 100L),
            watchedByTag = mapOf(StatisticsTagKey(source, "old") to 10L),
            searchesByTag = mapOf(wolf to 2L, fox to 3L, bat to 2L),
            searchedOn = mapOf(wolf to day(100), fox to day(3), bat to day(-45)),
        )
        val likes = likes("old", 5, daysAgo = 90) + likes("fresh", 2, daysAgo = 3) + likes("ahead", 2, daysAgo = -10)
        val dates = saved.associate { it.id to NOW - 40 * DAY } + ahead.associate { it.id to NOW + 20 * DAY }
        fun at(now: Long) = tagAffinityInputs(likes, saved + undated + ahead, listOf("owl"), emptyList(), statistics, now, index, dates)
        val later = NOW + 30 * DAY

        val aged = at(NOW).agedTo(later)
        val direct = at(later)

        assertEquals(setOf("fox", "bat"), direct.searched.keys)
        assertEquals(1.0, aged.keptInterest.getValue("undated"), 1e-12)
        assertClose(direct.keptInterest, aged.keptInterest)
        assertClose(direct.searched, aged.searched)
        assertEquals(direct.keptRecency.keys, aged.keptRecency.keys)
        direct.keptRecency.forEach { (from, tags) -> assertClose(tags, aged.keptRecency.getValue(from)) }
        assertEquals(direct.keptRecencyTotals, aged.keptRecencyTotals)
        assertClose(direct.pictures.datedByTag, aged.pictures.datedByTag)
        assertEquals(direct.pictures.recentKept, aged.pictures.recentKept, 1e-9)
        fun TagAffinityInputs.undated() = copy(
            keptInterest = emptyMap(), searched = emptyMap(), keptRecency = emptyMap(), keptRecencyTotals = null, dating = null,
            pictures = pictures.copy(datedByTag = emptyMap(), datedKept = null),
        )
        assertEquals(direct.undated(), aged.undated())
    }

    @Test fun `a repeated search lapses 120 days after the UTC midnight that starts its recorded day, aged or built fresh (ADR 0087)`() {
        val wolf = SearchedTagKey(source, SearchTerm("wolf"))
        val statistics = LifetimeStatistics(searchesByTag = mapOf(wolf to 2L), searchedOn = mapOf(wolf to day(0)))
        val built = inputs(emptyList(), statistics)
        val lastMoment = NOW + 120 * DAY
        fun explicitAt(now: Long, aged: Boolean) = (if (aged) built.agedTo(now) else inputs(emptyList(), statistics, now = now)).explicit

        listOf(true, false).forEach { aged ->
            assertTrue("wolf" in explicitAt(lastMoment, aged))
            assertFalse("wolf" in explicitAt(lastMoment + 1, aged))
        }
    }

    @Test fun `at equal exposure, three recent likes outrank ten from six months ago once history exists (ADR 0087)`() {
        val inputs = inputs(
            likes("old", 10, daysAgo = 182) + likes("fresh", 3, daysAgo = 5) + likes("filler", 12, daysAgo = 0),
            LifetimeStatistics(
                watchedBySource = mapOf(source to 1_000L),
                watchedByTag = mapOf("old" to 67L, "fresh" to 67L, "filler" to 600L).mapKeys { StatisticsTagKey(source, it.key) },
            ),
        )

        assertTrue(inputs.affinity(source, "old").proven)
        assertTrue(inputs.affinity(source, "fresh").proven)
        assertTrue(inputs.affinity(source, "fresh").score > inputs.affinity(source, "old").score)
        assertEquals("fresh", anchors(inputs).first())
    }

    @Test fun `at equal exposure, a picture tag on three recent kept posts outranks one on ten from six months ago (ADR 0087)`() {
        val kept = posts("x", 25)
        val index = PredictedTagIndex(
            byPost = kept.withIndex().associate { (position, post) ->
                post.id to listOf(PredictedTag(if (position < 10) "cat_ears" else if (position < 13) "tree" else "sky", 0.9f, PredictedTag.Kind.GENERAL))
            },
            baseRates = mapOf("cat ears" to 0.01, "tree" to 0.01, "sky" to 0.01),
        )
        val dates = kept.withIndex().associate { (position, post) -> post.id to NOW - (if (position < 10) 182 else if (position < 13) 5 else 0) * DAY }
        val inputs = tagAffinityInputs(
            emptyList(), kept, emptyList(), emptyList(),
            LifetimeStatistics(
                watchedBySource = mapOf(kept.first().id.source to 1_000L),
                watchedByTag = mapOf("cat ears" to 50L, "tree" to 50L).mapKeys { StatisticsTagKey(kept.first().id.source, it.key) },
            ),
            NOW, index, dates,
        )
        val from = kept.first().id.source

        val old = inputs.pictureAffinity(from, "cat ears", "cat_ears")
        val fresh = inputs.pictureAffinity(from, "tree", "tree")

        assertTrue(old.proven)
        assertTrue(fresh.proven)
        assertTrue("fresh ${fresh.score} old ${old.score}", fresh.score > old.score)
    }

    private fun history(): TagAffinityInputs = inputs(
        likes("old", 10, daysAgo = 200) + likes("fresh", 3, daysAgo = 5) + likes("filler", 12, daysAgo = 0),
        LifetimeStatistics(
            watchedBySource = mapOf(source to 1_000L),
            watchedByTag = mapOf("old" to 105L, "fresh" to 35L, "filler" to 600L).mapKeys { StatisticsTagKey(source, it.key) },
        ),
    )

    private fun inputs(
        likes: List<LikedPost>,
        statistics: LifetimeStatistics = LifetimeStatistics(),
        savedTags: List<String> = emptyList(),
        now: Long = NOW,
    ) = tagAffinityInputs(likes, emptyList(), savedTags, emptyList(), statistics, now)

    private fun anchors(inputs: TagAffinityInputs, from: SourceKey = source): List<String> =
        ForYouInterests.prepare(from, inputs.liked.map { it.tags }, inputs).pick(random = null).map { it.tags.first() }

    private fun likes(tag: String, count: Int, daysAgo: Int) =
        List(count) { LikedPost("profile", PostId(source, "$tag-$it"), NOW - daysAgo * DAY, listOf(tag)) }

    private fun posts(tag: String, count: Int): List<Post> = List(count) {
        repositoryTestPost("$tag-$it").copy(rawTags = listOf(tag), canonicalTags = listOf(tag), taxonomy = emptyList())
    }

    private fun day(daysAgo: Int): LocalDate = LocalDate.ofEpochDay(NOW / DAY - daysAgo)

    private fun assertClose(expected: Map<String, Double>, actual: Map<String, Double>) {
        assertEquals(expected.keys, actual.keys)
        expected.forEach { (key, value) -> assertEquals(key, value, actual.getValue(key), 1e-9) }
    }
}

private const val DAY = 86_400_000L
private const val NOW = 20_000 * DAY
