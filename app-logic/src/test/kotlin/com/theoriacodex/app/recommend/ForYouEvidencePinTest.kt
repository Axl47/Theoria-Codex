package com.theoriacodex.app.recommend

import com.theoriacodex.app.codex.CodexSaveRelevance
import com.theoriacodex.app.codex.SavedLibrary
import com.theoriacodex.app.codex.TagRarity
import com.theoriacodex.data.repository.LifetimeStatistics
import com.theoriacodex.data.repository.LikedPost
import com.theoriacodex.data.repository.StatisticsTagKey
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class ForYouEvidencePinTest {
    @Test
    fun `For You learns and scores the same words from a mixed Library (ADR 0258)`() {
        val inputs = tagAffinityInputs(
            likes = listOf(
                LikedPost("main", pixiv.id, 1_000L, listOf("夕焼け")),
                LikedPost("main", booru.id, 2_000L, emptyList()),
                LikedPost("main", gallery.id, 3_000L, listOf("Full Color")),
            ),
            libraryPosts = listOf(pixiv, booru, gallery, negated),
            savedTags = listOf("fox ears"),
            savedSearches = emptyList(),
            statistics = statistics,
            nowEpochMs = 10_000L,
            predicted = predicted,
            saveDates = mapOf(negated.id to 4_000L),
        )
        val feed = List(10) { index -> booru.copy(id = PostId(SourceKey.GELBOORU, "feed-$index")) } + pixiv
        val share = feedTagShare(feed)
        val rendered = buildString {
            appendLine("likedCounts=${inputs.likedCounts.sorted()}")
            appendLine("keptByTag=${inputs.keptByTag.mapValues { it.value.sorted() }.toSortedMap(compareBy(SourceKey::id))}")
            appendLine("keptBySource=${inputs.keptBySource.toSortedMap(compareBy(SourceKey::id))}")
            appendLine("interest=${inputs.interest.rounded()}")
            appendLine("pictures=${inputs.pictures.keptByTag.rounded()} posts=${inputs.pictures.postsByTag.sorted()} kept=${inputs.pictures.kept}")
            appendLine("feedShare=${share.rounded()}")
            listOf(pixiv, booru, gallery, negated).forEach { post ->
                appendLine("affinities ${post.id.sourcePostId}=" + tagAffinities(post, inputs, share).joinToString { it.render() })
            }
            appendLine("picture=" + inputs.pictureAffinity(SourceKey.GELBOORU, "solo", "solo").render() + "; " +
                inputs.pictureAffinity(SourceKey.GELBOORU, "fox ears", "fox_ears").render())
            appendLine("training=" + listOf(pixiv, booru, gallery, negated).map(::trainingTagsFor))
            appendLine("rarity=" + listOf("cat", "fox ears", "solo", "watermark", "full color").map { token ->
                "%.6f".format(Locale.ROOT, TagRarity.of(listOf(pixiv, booru, gallery, negated), predicted).weight(token))
            })
            val incoming = post(SourceKey.GELBOORU, "new", canonical = listOf("fox_ears", "solo"), raw = emptyList())
            val library = SavedLibrary(mapOf("a" to listOf(pixiv, negated), "b" to listOf(booru, gallery)), predicted)
            appendLine("saveRelevance=" + CodexSaveRelevance(listOf(incoming), predicted = predicted).scoreEach(library).rounded())
            appendLine("taxonomy=" + listOf(pixiv, booru, gallery, negated).map { post ->
                recommendationTaxonomyFor(post).map { "${it.facet}/${it.sourceNamespace}/${it.value}/${it.translation}" }
            })
            appendLine("seed=" + codexLaneSeed("main", "c", "C", listOf(pixiv, booru, gallery, negated), listOf(SourceKey.PIXIV, SourceKey.GELBOORU, SourceKey.NHENTAI, SourceKey.DANBOORU), emptySet())?.lanes)
        }

        assertEquals(PINNED, rendered)
    }

    private val pixiv = post(
        SourceKey.PIXIV, "p1", canonical = listOf("cat", "blue sky"), raw = listOf("猫", "青空"),
        taxonomy = listOf(PostTaxonomyTerm("猫", translation = "cat"), PostTaxonomyTerm("青空", translation = "blue sky")),
        creators = listOf(CreatorProfile(SourceKey.PIXIV, "Aoi", profileId = "11", uploadsQuery = "user:11")),
    )
    private val booru = post(
        SourceKey.GELBOORU, "b1", canonical = listOf("fox_ears", "hatsune_miku", "1girl", "watermark"), raw = emptyList(),
        taxonomy = listOf(
            PostTaxonomyTerm("fox_ears"), PostTaxonomyTerm("hatsune_miku", SearchFacet.CHARACTER),
            PostTaxonomyTerm("1girl"), PostTaxonomyTerm("watermark"),
        ),
        author = "uploader",
    )
    private val gallery = post(
        SourceKey.NHENTAI, "n1", canonical = listOf("artist x", "full color", "english"), raw = emptyList(),
        taxonomy = listOf(
            PostTaxonomyTerm("artist x", SearchFacet.ARTIST), PostTaxonomyTerm("full color"),
            PostTaxonomyTerm("english", SearchFacet.LANGUAGE),
        ),
    )
    private val negated = post(SourceKey.DANBOORU, "d1", canonical = listOf("-sketch", "cat", "Cat"), raw = listOf("cat"))

    private val predicted = PredictedTagIndex(
        byPost = mapOf(
            pixiv.id to listOf(tag("solo", 0.95f), tag("cat", 0.8f), tag("cloud", 0.4f), tag("watermark", 0.9f)),
            booru.id to listOf(tag("solo", 0.9f), tag("hatsune miku", 0.8f, PredictedTag.Kind.CHARACTER), tag("fox ears", 0.6f)),
            negated.id to listOf(tag("kagamine rin", 0.65f, PredictedTag.Kind.CHARACTER), tag("cat", 0.55f)),
        ),
        baseRates = mapOf("solo" to 0.6, "cat" to 0.1, "fox ears" to 0.05),
    )

    private val statistics = LifetimeStatistics(
        watchedBySource = mapOf(SourceKey.GELBOORU to 40L, SourceKey.PIXIV to 25L),
        watchedByTag = mapOf(
            StatisticsTagKey(SourceKey.GELBOORU, "fox_ears") to 6L,
            StatisticsTagKey(SourceKey.GELBOORU, "1girl") to 30L,
            StatisticsTagKey(SourceKey.PIXIV, "猫") to 5L,
        ),
    )

    private fun post(
        source: SourceKey,
        id: String,
        canonical: List<String>,
        raw: List<String>,
        taxonomy: List<PostTaxonomyTerm> = canonical.map { PostTaxonomyTerm(it) },
        creators: List<CreatorProfile> = emptyList(),
        author: String? = null,
    ) = Post(
        id = PostId(source, id), preview = ImageRef("https://example.invalid/$id.jpg", null, null), full = null, pageUrl = null,
        width = 1, height = 1, canonicalTags = canonical, rawTags = raw, authorName = author, createdAtEpochMs = null,
        taxonomy = taxonomy, creatorProfiles = creators,
    )

    private fun tag(name: String, score: Float, kind: PredictedTag.Kind = PredictedTag.Kind.GENERAL) = PredictedTag(name, score, kind)

    private fun <V : Comparable<V>> Map<String, V>.sorted() = toSortedMap()

    private fun Map<String, Double>.rounded() = toSortedMap().mapValues { "%.6f".format(Locale.ROOT, it.value) }

    private fun TagAffinity.render() =
        "$tag:${"%.6f".format(Locale.ROOT, interest)}/${"%.6f".format(Locale.ROOT, score)}/$universal/$informative/$proven"

    private companion object {
        val PINNED = """
            |likedCounts={1girl=1, fox ears=1, full color=1, watermark=1, 夕焼け=1, 猫=1, 青空=1}
            |keptByTag={DANBOORU={-sketch=1, cat=1}, GELBOORU={1girl=1, fox ears=1, watermark=1}, NHENTAI={full color=1}, PIXIV={夕焼け=1, 猫=1, 青空=1}}
            |keptBySource={DANBOORU=1, GELBOORU=1, NHENTAI=1, PIXIV=1}
            |interest={-sketch=0.999999, 1girl=0.999999, cat=0.999999, fox ears=3.999999, full color=0.999999, watermark=0.999999, 夕焼け=0.999999, 猫=0.999999, 青空=0.999999}
            |pictures={cat=1.350000, fox ears=0.600000, hatsune miku=0.800000} posts={cat=2, fox ears=1, hatsune miku=1} kept=3
            |feedShare={1girl=0.909091, blue sky=0.090909, cat=0.090909, fox ears=0.909091, hatsune miku=0.909091, watermark=0.909091}
            |affinities p1=cat:0.999999/1.499999/false/true/false, blue sky:0.000000/0.500000/false/true/false
            |affinities b1=fox_ears:3.999999/3.824999/true/false/false, watermark:0.999999/1.499999/true/false/false, hatsune_miku:0.000000/0.500000/true/false/false, 1girl:0.999999/0.375000/true/false/false
            |affinities n1=full color:0.999999/1.499999/false/true/false, artist x:0.000000/0.500000/false/true/false, english:0.000000/0.500000/false/true/false
            |affinities d1=-sketch:0.999999/1.499999/false/true/false, cat:0.999999/1.499999/false/true/false
            |picture=solo:0.000000/0.000000/true/false/false; fox_ears:0.600000/0.325781/false/false/false
            |training=[[猫, 青空], [fox_ears, 1girl, watermark], [full color], [-sketch, cat]]
            |rarity=[0.510826, 0.916291, 1.609438, 0.916291, 0.916291]
            |saveRelevance={a=0.000000, b=0.072557}
            |taxonomy=[[TAG/null/猫/cat, TAG/null/青空/blue sky], [TAG/null/fox_ears/null, TAG/null/1girl/null, TAG/null/watermark/null], [TAG/null/full color/null], [TAG/null/-sketch/null, TAG/null/cat/null]]
            |seed=[CodexLaneTag(source=PIXIV, tags=[猫]), CodexLaneTag(source=PIXIV, tags=[青空]), CodexLaneTag(source=GELBOORU, tags=[fox_ears]), CodexLaneTag(source=GELBOORU, tags=[1girl])]
            |""".trimMargin()
    }
}
