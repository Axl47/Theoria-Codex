package com.theoriacodex.app.viewer

import com.theoriacodex.app.source.mediaLookupSources
import com.theoriacodex.data.repository.chapterPost
import com.theoriacodex.data.repository.episodePost
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.UnifiedSearchOrchestrator
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.extensionSourceKey
import com.theoriacodex.domain.source.SiteAddress
import com.theoriacodex.domain.source.SiteAddressParse
import com.theoriacodex.domain.source.SiteProfile
import com.theoriacodex.sources.RealAdapterRegistry
import com.theoriacodex.sources.custom.SiteFamilyRegistry
import com.theoriacodex.sources.custom.SiteRequestContext
import org.junit.Assert.assertEquals
import org.junit.Test

class LazyMediaResolutionTest {
    private val page = ImageRef(url = "https://cdn.example.test/1.jpg", localPath = null, mime = "image/jpeg")
    private val unnamed = page.copy(url = null)
    private val video = ImageRef(url = "https://cdn.example.test/v.mp4", localPath = null, mime = "video/mp4")

    private val customSites = SiteFamilyRegistry.default().families.associate { family ->
        val address = (SiteAddress.parse("https://${family.family.name.lowercase().replace('_', '-')}.example") as SiteAddressParse.Valid).address
        val profile = SiteProfile(address.derivedSourceId, address, label = "Custom", familyId = family.family.name, addedAtEpochMs = 0)
        val source = SourceKey.of(profile)
        source to family.createAdapter(profile, source, SiteRequestContext(UnusedHttpClient))
    }
    private val manga = SeriesKind.MANGA.extensionSourceKey(1)
    private val anime = SeriesKind.ANIME.extensionSourceKey(1)
    private val sources = SourceKey.builtIns + customSites.keys + manga + anime
    private val lookup = AdapterDeclarations(customSites).mediaLookupSources()

    @Test
    fun `saved links are refreshed for every source but Pixiv and nhentai, and a saved copy never is (ADR 0105)`() {
        val refreshed = sources.toSet() - SourceKey.PIXIV - SourceKey.NHENTAI

        assertEquals(refreshed, sources.filter { it.hasRefreshableRemoteMedia(lookup) }.toSet())
        assertEquals(refreshed, resolving(post(video)))
        assertEquals(emptySet<SourceKey>(), resolving(post(video.copy(localPath = "/saved/v.mp4"))))
        assertEquals(emptySet<SourceKey>(), resolving(post(page)))
    }

    @Test
    fun `a listing's stand-in clip resolves whatever its source, and only a clip it marks is one (ADR 0320)`() {
        val clip = video.copy(isStandIn = true)
        val listing = post(clip).copy(full = null)

        assertEquals(sources.toSet(), resolving(listing))
        assertEquals(true, listsStandInVideo(listing))
        assertEquals(false, listsStandInVideo(listing.copy(media = listOf(video))))
        assertEquals(false, listsStandInVideo(post(clip.copy(url = null, localPath = "/saved/v.mp4")).copy(full = null)))
    }

    @Test
    fun `a post whose listing named no media address resolves whatever its source (ADR 0105)`() {
        assertEquals(sources.toSet(), resolving(post(unnamed)))
        assertEquals(sources.toSet(), resolving(post(unnamed).copy(isVideo = true)))
        assertEquals(sources.toSet(), resolving(post(unnamed).copy(full = null, media = emptyList())))
        assertEquals(sources.toSet(), resolving(post(unnamed).copy(galleryLengthUnknown = true)))
        assertEquals(emptySet<SourceKey>(), resolving(post(unnamed.copy(localPath = "/saved/1.jpg"))))
    }

    @Test
    fun `fewer pages than the post's count resolves only a source that says its listing omits pages (ADR 0105)`() {
        val partial = post(page).copy(mediaCount = 60)

        assertEquals(setOf(SourceKey.NHENTAI, SourceKey.HITOMI), resolving(partial))
        assertEquals(emptySet<SourceKey>(), resolving(partial.copy(media = List(60) { page })))
        assertEquals(emptySet<SourceKey>(), resolving(post(page).copy(media = emptyList(), mediaCount = 1)))
    }

    @Test
    fun `a chapter or episode resolves until its pages or streams are named (ADR 0105)`() {
        val entry = SeriesEntry("/1", "One")
        val stream = MediaStream(url = "https://cdn.example.test/e.m3u8", label = "1080p")
        val chapters = Series(SeriesId(manga, "/manga"), "Manga")
        val episodes = Series(SeriesId(anime, "/anime"), "Anime")
        val posts = listOf(
            chapterPost(chapters, entry, cover = null),
            chapterPost(chapters, entry, cover = null, pages = listOf(page, page)),
            episodePost(episodes, entry, cover = null),
            episodePost(episodes, entry, cover = null, streams = listOf(stream)),
        )

        assertEquals(listOf(true, false, true, false), posts.map { requiresLazyMediaResolution(it, lookup) })
        assertEquals(emptySet<SourceKey>(), resolving(post(video.copy(streams = listOf(stream)))))
    }

    private fun resolving(post: Post): Set<SourceKey> =
        sources.filter { source -> requiresLazyMediaResolution(post.copy(id = PostId(source, "1")), lookup) }.toSet()

    private fun post(media: ImageRef) = Post(
        id = PostId(SourceKey.PIXIV, "1"),
        preview = ImageRef(url = "https://cdn.example.test/preview.jpg", localPath = null, mime = "image/jpeg"),
        full = media,
        media = listOf(media),
        pageUrl = null,
        width = null,
        height = null,
        canonicalTags = emptyList(),
        rawTags = emptyList(),
        authorName = null,
        createdAtEpochMs = null,
    )
}

private class AdapterDeclarations(private val customSites: Map<SourceKey, SourceAdapter>) : SourceAdapterRegistry {
    private val builtIns = RealAdapterRegistry(SavingCredentialsProvider(), UnusedHttpClient, SourceKey.builtIns.toSet())

    override fun availableSources(): Set<SourceKey> = builtIns.availableSources() + customSites.keys

    override fun adapterFor(sourceKey: SourceKey): SourceAdapter? = builtIns.adapterFor(sourceKey) ?: customSites[sourceKey]

    override fun unifiedOrchestrator(): UnifiedSearchOrchestrator = builtIns.unifiedOrchestrator()
}
