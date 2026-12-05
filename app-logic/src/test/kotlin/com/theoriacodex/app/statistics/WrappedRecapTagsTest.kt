package com.theoriacodex.app.statistics

import com.theoriacodex.app.recommend.TagAffinityInputs
import com.theoriacodex.data.repository.LifetimeStatistics
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WrappedRecapTagsTest {
    @Test
    fun `file and image text tags never win, even when searched for or without history`() {
        val inputs = WrappedInputs()
        val tags = listOf("2d", "highres", "long_hair", "signature", "artist_name")
        inputs.save("c1", *(1..3).map { still("p$it", tags = tags) to at(2, it) }.toTypedArray())

        assertEquals(listOf("long hair"), inputs.build().tags())

        inputs.affinity = TagAffinityInputs(explicit = setOf("2d", "highres"), interest = mapOf("2d" to 3.0, "highres" to 3.0))
        assertEquals(listOf("long hair"), inputs.build().tags())

        inputs.affinity = history().copy(explicit = setOf("2d", "highres", "long hair"))
        assertEquals(listOf("long hair"), inputs.build().tags())
    }

    @Test
    fun `with watch history only informative, non-universal tags are distinctive`() {
        val inputs = WrappedInputs(affinity = history())
        inputs.save("c1", *(1..3).map { still("p$it", tags = listOf("1girl", "rare_tag", "common")) to at(2, it) }.toTypedArray())

        assertEquals(listOf("rare tag"), inputs.build().tags())
    }

    @Test
    fun `without watch history a tag on most of a source's saves is too common to be distinctive`() {
        val inputs = WrappedInputs()
        inputs.save("c1", *(1..6).map { i -> still("p$i", tags = listOfNotNull("1girl", "solo".takeIf { i <= 4 }, "rain".takeIf { i <= 3 })) to at(2, i) }.toTypedArray())

        assertEquals(listOf("rain"), inputs.build().tags())
    }

    @Test
    fun `tags need three saved posts and merge across sources under the dominant spelling`() {
        val inputs = WrappedInputs()
        inputs.save(
            "c1",
            still("g1", tags = listOf("Long_Hair", "solo")) to at(2, 1),
            still("g2", tags = listOf("Long_Hair", "solo")) to at(2, 2),
            still("x1", SourceKey.PIXIV, tags = listOf("long hair")) to at(2, 3),
        )

        val tags = inputs.build().slide<WrappedSlide.Tags>()!!.distinctiveTags

        assertEquals(listOf(WrappedTag("Long Hair", SourceKey.GELBOORU, 3)), tags)
    }

    @Test
    fun `the top creator comes from creator profiles and artist terms, never the uploader`() {
        val inputs = WrappedInputs()
        inputs.save("c1", *(1..3).map { still("u$it").copy(authorName = "uploader") to at(2, it) }.toTypedArray())

        assertNull(inputs.build().slide<WrappedSlide.Tags>())

        inputs.save(
            "c1",
            still("a1").byArtist("Ink Wash") to at(3, 1),
            still("a2").byArtist("Ink Wash").withArtistTerm("ink_wash") to at(3, 2),
            still("a3").withArtistTerm("ink_wash") to at(3, 3),
            still("a4").byArtist("Solo Artist") to at(3, 4),
        )

        val creator = inputs.build().slide<WrappedSlide.Tags>()!!.topCreator!!
        assertEquals("Ink Wash", creator.name)
        assertEquals(3, creator.postCount)
        assertEquals(SourceKey.GELBOORU, creator.source)
        assertEquals(CreatorProfile(SourceKey.GELBOORU, "Ink Wash"), creator.profile)
    }

    @Test
    fun `a Gelbooru uploader account never wins top creator, whether known by its user query or its account page (ADR 0241)`() {
        val inputs = WrappedInputs()
        val uploader = CreatorProfile(SourceKey.GELBOORU, "prolific_uploader", uploadsQuery = "user:prolific_uploader")
        val legacy = CreatorProfile(SourceKey.GELBOORU, "prolific_uploader", "42", "https://gelbooru.com/index.php?page=account&s=profile&id=42")
        inputs.save(
            "c1",
            still("g1").copy(creatorProfiles = listOf(uploader)).withArtistTerm("ink_wash") to at(2, 1),
            still("g2").copy(creatorProfiles = listOf(legacy)).withArtistTerm("ink_wash") to at(2, 2),
            still("g3").copy(creatorProfiles = listOf(uploader)) to at(2, 3),
            still("g4").copy(creatorProfiles = listOf(legacy)) to at(2, 4),
        )

        val creator = inputs.build().slide<WrappedSlide.Tags>()!!.topCreator!!
        assertEquals("ink_wash", creator.name)
        assertEquals(2, creator.postCount)
        assertEquals(SourceKey.GELBOORU, creator.source)
        assertEquals("ink_wash", creator.profile?.uploadsQuery)
    }

    @Test
    fun `distinct creator accounts with the same display name do not merge into one top creator`() {
        val inputs = WrappedInputs()
        val firstAccount = CreatorProfile(SourceKey.PIXIV, "A", profileId = "100")
        val secondAccount = CreatorProfile(SourceKey.PIXIV, "A", profileId = "200")
        inputs.save(
            "c1",
            still("p1", SourceKey.PIXIV).copy(creatorProfiles = listOf(firstAccount)) to at(2, 1),
            still("p2", SourceKey.PIXIV).copy(creatorProfiles = listOf(secondAccount)) to at(2, 2),
        )

        assertNull(inputs.build().slide<WrappedSlide.Tags>())
    }

    @Test
    fun `tag-based creator profiles merge with artist taxonomy saves and Hitomi fallback uses canonical contract`() {
        val danbooruInputs = WrappedInputs()
        val profile = CreatorProfile(SourceKey.DANBOORU, "ink wash", profileId = "ink_wash", uploadsQuery = "ink_wash")
        danbooruInputs.save(
            "c1",
            still("d1", SourceKey.DANBOORU).copy(creatorProfiles = listOf(profile)) to at(2, 1),
            still("d2", SourceKey.DANBOORU).withArtistTerm("ink_wash") to at(2, 2),
        )
        val danbooruCreator = danbooruInputs.build().slide<WrappedSlide.Tags>()!!.topCreator!!
        assertEquals(2, danbooruCreator.postCount)
        assertEquals(profile, danbooruCreator.profile)

        val hitomiInputs = WrappedInputs()
        hitomiInputs.save(
            "c1",
            still("h1", SourceKey.HITOMI).withArtistTerm("Ink Wash") to at(2, 1),
            still("h2", SourceKey.HITOMI).withArtistTerm("Ink Wash") to at(2, 2),
        )
        val hitomiCreator = hitomiInputs.build().slide<WrappedSlide.Tags>()!!.topCreator!!
        assertEquals("ink wash", hitomiCreator.profile?.profileId)
        assertEquals("artist:ink wash", hitomiCreator.profile?.uploadsQuery)

        val nhentaiInputs = WrappedInputs()
        val nhentaiProfile = requireNotNull(com.theoriacodex.domain.model.nhentaiArtistCreatorProfile("-Ink Wash"))
        nhentaiInputs.save(
            "c1",
            still("n1", SourceKey.NHENTAI).copy(creatorProfiles = listOf(nhentaiProfile)) to at(2, 1),
            still("n2", SourceKey.NHENTAI).withArtistTerm("Ink_Wash") to at(2, 2),
        )
        val nhentaiCreator = nhentaiInputs.build().slide<WrappedSlide.Tags>()!!.topCreator!!
        assertEquals(2, nhentaiCreator.postCount)
        assertEquals("ink wash", nhentaiCreator.profile?.profileId)
        assertEquals("artist:\"ink wash\"", nhentaiCreator.profile?.uploadsQuery)

        val nhentaiTagOnly = WrappedInputs()
        nhentaiTagOnly.save(
            "c1",
            still("t1", SourceKey.NHENTAI).withArtistTerm("Ink_Wash") to at(2, 1),
            still("t2", SourceKey.NHENTAI).withArtistTerm("-Ink Wash") to at(2, 2),
        )
        val nhentaiFallback = nhentaiTagOnly.build().slide<WrappedSlide.Tags>()!!.topCreator!!
        assertEquals(2, nhentaiFallback.postCount)
        assertEquals("ink wash", nhentaiFallback.profile?.profileId)
        assertEquals("artist:\"ink wash\"", nhentaiFallback.profile?.uploadsQuery)
    }

    @Test
    fun `sources slide lists watched and saved counts separately`() {
        val inputs = WrappedInputs(statistics = LifetimeStatistics(watchedBySource = mapOf(SourceKey.PIXIV to 50L, SourceKey.GELBOORU to 10L)))
        inputs.save("c1", still("p1") to at(2, 1))

        val slide = inputs.build().slide<WrappedSlide.Sources>()!!

        assertEquals(SourceKey.PIXIV, slide.watchedSources.first().source)
        assertEquals(SourceKey.GELBOORU, slide.savedSources.first().source)
        assertNull(inputs.build().slide<WrappedSlide.Tags>())
    }

    @Test
    fun `quarterly shifts need five saves in the quarter and a distinctive tag on two of them`() {
        val inputs = WrappedInputs()
        val winter = (1..5).map { i -> still("w$i", tags = listOfNotNull("highres", "snow".takeIf { i <= 2 }, "misc$i")) to at(2, i) }
        val spring = (1..4).map { i -> still("s$i", tags = listOf("rain")) to at(5, i) }
        val summer = (1..5).map { i -> still("u$i", tags = listOf("sun$i")) to at(8, i) }
        inputs.save("c1", *(winter + spring + summer).toTypedArray())

        val slide = inputs.build().slide<WrappedSlide.Tags>()!!

        assertEquals(listOf(WrappedQuarterTag(1, "snow", 2)), slide.quarters)
        assertEquals(listOf("rain"), slide.distinctiveTags.map(WrappedTag::tag))
    }

    private fun WrappedRecap.tags(): List<String> = slide<WrappedSlide.Tags>()!!.distinctiveTags.map(WrappedTag::tag)

    private fun history(): TagAffinityInputs = TagAffinityInputs(
        watchedBySource = mapOf(SourceKey.GELBOORU to 100L),
        keptBySource = mapOf(SourceKey.GELBOORU to 30),
        watchedByTag = mapOf(SourceKey.GELBOORU to mapOf("1girl" to 80L, "rare tag" to 2L, "common" to 20L, "long hair" to 2L)),
        keptByTag = mapOf(SourceKey.GELBOORU to mapOf("1girl" to 25, "rare tag" to 10, "common" to 6, "long hair" to 10)),
    )
}
