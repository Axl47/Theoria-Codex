package com.theoriacodex.app.recommend

import com.theoriacodex.data.repository.LifetimeStatistics
import com.theoriacodex.data.repository.LikedPost
import com.theoriacodex.data.repository.StatisticsTagKey
import com.theoriacodex.data.repository.repositoryTestPost
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
import kotlin.math.floor
import kotlin.math.pow
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TagRecencyPropertyTest {
    private val source = SourceKey.GELBOORU

    private fun historyScore(volume: Int, tagDays: Int, fillerDays: Int, exposure: Int): Pair<Double, Boolean> {
        val likes = likes("x", volume, tagDays) + likes("filler", FILLER, fillerDays)
        val statistics = LifetimeStatistics(
            watchedBySource = mapOf(source to WATCHED),
            watchedByTag = mapOf("x" to exposure.toLong(), "filler" to 600L).mapKeys { StatisticsTagKey(source, it.key) },
        )
        val affinity = tagAffinityInputs(likes, emptyList(), emptyList(), emptyList(), statistics, NOW).affinity(source, "x")
        return affinity.score to affinity.proven
    }

    @Test fun `with fully dated evidence, a provider tag's score never rises as its evidence ages, whether only that tag's likes age or the whole history does (ADR 0087, 0249)`() {
        val random = Random(87)
        var checked = 0
        repeat(CASES) {
            val volume = random.nextInt(3, 26)
            val exposure = exposureFor(volume, 0, random.nextDouble(2.1, 4.0))
            val young = random.nextInt(0, 400)
            val old = young + random.nextInt(1, 400)
            val tagOnly = historyScore(volume, young, 0, exposure) to historyScore(volume, old, 0, exposure)
            val whole = historyScore(volume, young, young, exposure) to historyScore(volume, old, old, exposure)
            listOf(tagOnly, whole).filter { (a, b) -> a.second && b.second }.forEach { (a, b) ->
                checked++
                assertTrue("$volume likes at $exposure/$WATCHED, $young vs $old days: ${a.first} then ${b.first}", a.first >= b.first - EPSILON)
            }
        }
        assertTrue(checked > CASES)
    }

    @Test fun `before the picker's jitter, a recent provider tag outranks an older one of up to two to the power of the age gap over sixty days times its volume at equal exposure (ADR 0087, 0249)`() {
        val random = Random(248)
        var checked = 0
        repeat(CASES) {
            val volume = random.nextInt(2, 14)
            val recentDays = random.nextInt(0, 200)
            val gap = random.nextInt(20, 500)
            val multiple = 2.0.pow(gap.toDouble() / HALF_LIFE_DAYS)
            val olderVolume = maxOf(1, floor(volume * multiple * random.nextDouble(0.5, 1.0)).toInt())
            val exposure = exposureFor(volume, olderVolume, random.nextDouble(2.1, 4.0))
            val likes = likes("recent", volume, recentDays) + likes("older", olderVolume, recentDays + gap) + likes("filler", FILLER, 0)
            val statistics = LifetimeStatistics(
                watchedBySource = mapOf(source to WATCHED),
                watchedByTag = mapOf("recent" to exposure.toLong(), "older" to exposure.toLong(), "filler" to 600L).mapKeys { StatisticsTagKey(source, it.key) },
            )
            val inputs = tagAffinityInputs(likes, emptyList(), emptyList(), emptyList(), statistics, NOW)
            val recent = inputs.affinity(source, "recent")
            val older = inputs.affinity(source, "older")
            if (!recent.proven || !older.proven) return@repeat
            checked++
            assertTrue("$volume at $recentDays days vs $olderVolume ${gap} days further back: ${recent.score} vs ${older.score}", recent.score >= older.score - EPSILON)
        }
        assertTrue(checked > CASES / 2)
    }

    @Test fun `with fully dated evidence, a picture tag's score never rises as its evidence ages, and a recent one outranks an older one within the same multiple (ADR 0087, 0249)`() {
        val random = Random(2480)
        var checked = 0
        repeat(CASES) {
            val volume = random.nextInt(3, 12)
            val young = random.nextInt(0, 300)
            val old = young + random.nextInt(1, 300)
            val multiple = 2.0.pow((old - young).toDouble() / HALF_LIFE_DAYS)
            val olderVolume = maxOf(1, floor(volume * multiple * random.nextDouble(0.5, 1.0)).toInt()).coerceAtMost(30)
            val rate = random.nextDouble(0.005, 0.03)
            val aging = pictureScore(volume, 0, young, rate) to pictureScore(volume, 0, old, rate)
            val whole = pictureScore(volume, young, young, rate) to pictureScore(volume, old, old, rate)
            listOf(aging, whole).filter { (a, b) -> a.second && b.second }.forEach { (a, b) ->
                checked++
                assertTrue("$volume posts at $rate, $young vs $old days: ${a.first} then ${b.first}", a.first >= b.first - EPSILON)
            }
            val recent = pictureScore(volume, 0, young, rate, other = olderVolume to old)
            if (recent.second) {
                checked++
                assertTrue("recent ${recent.first} older ${recent.third}", recent.first >= recent.third - EPSILON)
            }
        }
        assertTrue(checked > CASES)
    }

    @Test fun `a proven tag is listed before an unproven guess even when its old evidence has faded to nearly nothing (ADR 0087, 0249)`() {
        val statistics = LifetimeStatistics(
            watchedBySource = mapOf(source to WATCHED),
            watchedByTag = mapOf("x" to 80L, "y" to 100L, "filler" to 600L).mapKeys { StatisticsTagKey(source, it.key) },
        )
        val likes = likes("x", 20, 700) + likes("y", 1, 0) + likes("filler", FILLER, 700)
        val inputs = tagAffinityInputs(likes, emptyList(), emptyList(), emptyList(), statistics, NOW)
        val post = repositoryTestPost("listed").copy(id = PostId(source, "listed"), rawTags = listOf("y", "x"), canonicalTags = listOf("y", "x"), taxonomy = emptyList())

        val ranked = tagAffinities(post, inputs)

        assertTrue(ranked.first { it.tag == "x" }.proven)
        assertTrue(!ranked.first { it.tag == "y" }.proven)
        assertTrue(ranked.first { it.tag == "y" }.score > ranked.first { it.tag == "x" }.score)
        assertEquals(listOf("x", "y"), ranked.map { it.tag })
    }

    private fun pictureScore(volume: Int, fillerDays: Int, tagDays: Int, rate: Double, other: Pair<Int, Int>? = null): Triple<Double, Boolean, Double> {
        val fillerPosts = 18
        val kept = posts("tag", volume) + posts("other", other?.first ?: 0) + posts("sky", fillerPosts)
        val tagOf = kept.associate { it.id to it.rawTags.first() }
        val index = PredictedTagIndex(
            byPost = kept.associate { post ->
                post.id to listOf(PredictedTag(PICTURE_TAGS.getValue(tagOf.getValue(post.id)), 0.9f, PredictedTag.Kind.GENERAL))
            },
            baseRates = PICTURE_TAGS.values.associate { it.replace('_', ' ') to rate },
        )
        val dates = kept.associate { post ->
            post.id to NOW - DAY * when (tagOf.getValue(post.id)) {
                "tag" -> tagDays
                "other" -> checkNotNull(other).second
                else -> fillerDays
            }
        }
        val statistics = LifetimeStatistics(
            watchedBySource = mapOf(source to WATCHED),
            watchedByTag = mapOf("cat ears" to 50L, "tree" to 50L).mapKeys { StatisticsTagKey(source, it.key) },
        )
        val inputs = tagAffinityInputs(emptyList(), kept, emptyList(), emptyList(), statistics, NOW, index, dates)
        val tag = inputs.pictureAffinity(source, "cat ears", "cat_ears")
        val older = inputs.pictureAffinity(source, "tree", "tree")
        return Triple(tag.score, tag.proven && (other == null || older.proven), older.score)
    }

    private fun exposureFor(volume: Int, others: Int, lift: Double): Int =
        maxOf(1, ((volume + 0.5) / (volume + others + FILLER + 1.0) / lift * WATCHED).toInt())

    private fun likes(tag: String, count: Int, daysAgo: Int) =
        List(count) { LikedPost("profile", PostId(source, "$tag-$it"), NOW - daysAgo * DAY, listOf(tag)) }

    private fun posts(tag: String, count: Int): List<Post> = List(count) {
        repositoryTestPost("$tag-$it").copy(rawTags = listOf(tag), canonicalTags = listOf(tag), taxonomy = emptyList())
    }

    private companion object {
        const val CASES = 300
        const val FILLER = 20
        const val WATCHED = 1_000L
        const val EPSILON = 1e-9
        val PICTURE_TAGS = mapOf("tag" to "cat_ears", "other" to "tree", "sky" to "sky")
    }
}

private const val DAY = 86_400_000L
private const val NOW = 20_000 * DAY
