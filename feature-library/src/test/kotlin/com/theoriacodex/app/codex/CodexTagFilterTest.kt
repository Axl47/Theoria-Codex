package com.theoriacodex.app.codex

import com.theoriacodex.app.testing.testPost
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CodexTagFilterTest {
    private val fog = testPost(sourcePostId = "1", canonicalTags = listOf("fog", "Boats", "sea"), authorName = null)
    private val harbor = testPost(source = SourceKey.DANBOORU, sourcePostId = "2", canonicalTags = listOf("boats", "sea"), authorName = null)
    private val field = testPost(sourcePostId = "3", canonicalTags = listOf("field", "sea"), authorName = null)
    private val posts = listOf(fog, harbor, field)
    private val index = CodexTagIndex(CodexSourceTags(posts))

    @Test fun `chips count posts across sources and skip tags every post carries`() {
        assertEquals(listOf("Boats" to 2, "field" to 1, "fog" to 1), index.chipTags.map { it.tag to it.count })
    }

    @Test fun `the tag list keeps tags every post carries so they stay searchable`() {
        assertEquals(listOf("sea" to 3, "Boats" to 2, "field" to 1, "fog" to 1), index.tags.map { it.tag to it.count })
        val single = CodexTagIndex(CodexSourceTags(listOf(fog)))
        assertEquals(emptyList<String>(), single.chipTags.map { it.tag })
        assertEquals(listOf("Boats", "fog", "sea"), single.tags.map { it.tag })
    }

    @Test fun `filtering keeps posts carrying every chosen tag in any spelling`() {
        val keys = index.tags.associate { it.tag to it.key }
        assertEquals(listOf(fog, harbor), index.filter(posts, listOf(keys.getValue("Boats"))))
        assertEquals(listOf(fog), index.filter(posts, listOf(keys.getValue("Boats"), keys.getValue("fog"))))
        assertEquals(posts, index.filter(posts, emptyList()))
    }

    @Test fun `confident predicted tags find posts in English and join the list but not the chips (ADR 0244)`() {
        val umbrella = testPost(sourcePostId = "4", canonicalTags = listOf("傘"), authorName = null)
        val rain = testPost(source = SourceKey.IWARA, sourcePostId = "5", canonicalTags = listOf("雨"), authorName = null)
        val custom = testPost(source = requireNotNull(SourceKey.parse("custom_example_org")), sourcePostId = "6", canonicalTags = listOf("Long_Hair"), authorName = null)
        val predicted = PredictedTagIndex(
            mapOf(
                umbrella.id to listOf(general("umbrella", 0.5f), general("rain", 0.49f)),
                rain.id to listOf(general("rain", 0.9f), PredictedTag("hatsune_miku", 0.69f, PredictedTag.Kind.CHARACTER)),
                custom.id to listOf(general("long_hair", 0.8f), general("smile", 0.8f)),
            ),
        )
        val library = listOf(umbrella, rain, custom)
        val tagged = CodexTagIndex(CodexSourceTags(library), predicted)
        assertEquals(listOf(umbrella), tagged.filter(library, listOf("umbrella")))
        assertEquals(listOf(rain), tagged.filter(library, listOf("rain")))
        assertEquals(emptyList<Any>(), tagged.filter(library, listOf("hatsune miku")))
        assertEquals(listOf(custom), tagged.filter(library, listOf("long hair")))
        assertEquals(listOf(custom), tagged.filter(library, listOf("smile")))
        assertEquals(1, tagged.tags.first { it.key == "long hair" }.count)
        assertEquals(listOf("Long_Hair", "rain", "smile", "umbrella", "傘", "雨"), tagged.tags.map { it.tag }.sorted())
        assertEquals(emptyList<String>(), tagged.chipTags.map { it.tag }.filter { it in setOf("rain", "umbrella") })
    }

    @Test fun `translations, creators and a site's author name are keys too, but not an exclusion's translation`() {
        val pixiv = testPost(sourcePostId = "7", canonicalTags = emptyList()).copy(
            taxonomy = listOf(PostTaxonomyTerm("傘", translation = "umbrella"), PostTaxonomyTerm("-雨", translation = "rain")),
            creatorProfiles = listOf(CreatorProfile(SourceKey.PIXIV, "Mika Pikazo", profileId = "9")),
        )
        val custom = requireNotNull(SourceKey.parse("custom_example_org"))
        val other = testPost(source = custom, sourcePostId = "8", canonicalTags = listOf("sea"), authorName = "Booru Artist")
        val both = listOf(pixiv, other)
        val tagged = CodexTagIndex(CodexSourceTags(both))
        assertEquals(listOf(pixiv), tagged.filter(both, listOf("umbrella")))
        assertEquals(listOf(pixiv), tagged.filter(both, listOf("creator:${SourceKey.PIXIV.id}:9")))
        assertEquals(listOf(pixiv), tagged.filter(both, listOf("傘")))
        assertEquals(emptyList<Any>(), tagged.filter(both, listOf("rain")))
        assertEquals(listOf(other), tagged.filter(both, listOf("booru artist")))
    }

    @Test fun `a selected tag that no longer exists keeps its text and matches nothing (ADR 0244)`() {
        assertEquals("ghost", index.label("ghost"))
        assertEquals(emptyList<Any>(), index.filter(posts, listOf("ghost")))
        val filter = CodexTagFilter(index, listOf("fog", "ghost"), {}, sheet = null, onSheetChange = {})
        assertEquals("ghost" to 0, filter.tags.last().let { it.tag to it.count })
    }

    @Test fun `posts the index has not seen are keyed on the spot`() {
        val retagged = fog.copy(canonicalTags = listOf("snow"), rawTags = listOf("snow"), taxonomy = listOf(PostTaxonomyTerm("snow")))
        val added = testPost(sourcePostId = "9", canonicalTags = listOf("fog"))
        assertEquals(listOf(added), index.filter(listOf(retagged, harbor, added), listOf("fog")))
        assertEquals(listOf(retagged), index.filter(listOf(retagged, harbor, added), listOf("snow")))
    }

    @Test fun `a site search starts from the chosen tags on the source that has the most of them`() {
        val keys = index.tags.filter { it.tag in setOf("Boats", "fog") }.map { it.key }
        val pixiv = codexSearchTerms(posts, SourceKey.PIXIV)
        val danbooru = codexSearchTerms(posts, SourceKey.DANBOORU)
        assertEquals(listOf("fog", "Boats"), pixiv.seededTerms(keys.reversed()).map(SearchTerm::value))
        val sources = listOf(SourceKey.DANBOORU, SourceKey.PIXIV)
        assertEquals(SourceKey.PIXIV, seededSource(sources, mapOf(SourceKey.PIXIV to pixiv, SourceKey.DANBOORU to danbooru), keys))
        assertNull(seededSource(sources, mapOf(SourceKey.PIXIV to pixiv), emptyList()))
    }

    private fun general(tag: String, score: Float) = PredictedTag(tag, score, PredictedTag.Kind.GENERAL)
}
