package com.theoriacodex.sources.hitomi

import com.theoriacodex.domain.adapter.FacetedSearchScope
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.http.SourceByteRange
import com.theoriacodex.sources.http.SourceByteResponse
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpBodyTooLargeException
import com.theoriacodex.sources.http.SourceHttpResponse
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class HitomiFacetHydrationSourceAdapterTest : HitomiSourceAdapterTestFixture() {
    @Test
    fun `featured closed facets expose discoverable type and language values`() = runTest {
        val adapter = adapter(RoutingHitomiHttpClient())

        val types = adapter.featuredFacetedSuggestions(
            FacetedSearchScope(SearchFacet.TYPE, "type"),
            limit = 20,
        )
        val languages = adapter.featuredFacetedSuggestions(
            FacetedSearchScope(SearchFacet.LANGUAGE, "language"),
            limit = 3,
        )

        assertEquals(
            listOf("doujinshi", "manga", "artistcg", "gamecg", "imageset", "anime"),
            types.map { suggestion -> suggestion.text },
        )
        assertEquals(
            listOf("japanese", "english", "chinese"),
            languages.map { suggestion -> suggestion.text },
        )
        assertTrue(types.all { it.facet == SearchFacet.TYPE && it.sourceNamespace == "type" })
    }

    @Test
    fun `autocomplete preserves global and scoped Hitomi taxonomy`() = runTest {
        val http = RoutingHitomiHttpClient().apply {
            textRoutes[HitomiProtocol.autocompleteUrl("global", "tag")] = fixture("global-tags.json")
            textRoutes[HitomiProtocol.autocompleteUrl("artist", "kio")] = fixture("artist-kio.json")
        }
        val adapter = adapter(http)

        val global = adapter.autocompleteFaceted("tag", FacetedSearchScope.All, limit = 20)
        val artists = adapter.autocompleteFaceted(
            "kio",
            FacetedSearchScope(SearchFacet.ARTIST, "artist"),
            limit = 4,
        )

        assertEquals(10, global.size)
        assertTrue(global.any { it.text == "frottage" && it.sourceNamespace == "female" })
        assertTrue(global.any { it.text == "tagame gengoroh" && it.facet == SearchFacet.ARTIST })
        assertEquals(4, artists.size)
        assertTrue(artists.all { it.facet == SearchFacet.ARTIST && it.sourceNamespace == "artist" })
        assertTrue(http.textRequests.all { it.headers["Referer"] == "https://hitomi.la/" })
        assertTrue(http.textRequests.all { it.headers["User-Agent"] == "Mozilla/5.0" })
    }

    @Test
    fun `count capability retains authoritative autocomplete counts`() = runTest {
        val http = RoutingHitomiHttpClient().apply {
            textRoutes[HitomiProtocol.autocompleteUrl("global", "tag")] = fixture("global-tags.json")
        }
        val source = adapter(http)
        val exact = source.autocompleteTags("tag", 30).first { it.count != null }
        http.textRoutes[HitomiProtocol.autocompleteUrl("global", exact.text)] = fixture("global-tags.json")
        assertEquals(mapOf(exact.text to exact.count), source.fetchTagCounts(listOf(exact.text)))
    }

    @Test
    fun `media 404 recovery refreshes config then orders the alternate shard as fallback`() = runTest {
        val staleConfig = fixture("gg-shape.js")
        val refreshedConfig = staleConfig.replace("1783681201/", "1783689999/")
        val http = RoutingHitomiHttpClient().apply {
            textRoutes[HitomiMediaUrlResolver.GG_CONFIGURATION_URL] = staleConfig
        }
        val resolver = HitomiMediaUrlResolver(http)
        val file = HitomiMediaFile(
            hash = "2733fb24ac9ec065e6af94adb500554e56093df4481a92e85425955f368fa7f1",
            name = "01.webp",
            hasAvif = true,
        )
        val staleCandidates = resolver.candidates(file)
        val staleWebp = staleCandidates.first { candidate ->
            candidate.format == HitomiMediaFormat.WEBP && !candidate.isAlternateShard
        }
        val staleRef = ImageRef(
            url = staleWebp.url,
            localPath = null,
            mime = staleWebp.mime,
            fallbackUrls = staleCandidates.map(HitomiMediaCandidate::url),
        )
        val staleAvif = staleCandidates.first { candidate ->
            candidate.format == HitomiMediaFormat.AVIF && !candidate.isAlternateShard
        }
        val staleFullRef = staleRef.copy(url = staleAvif.url, mime = staleAvif.mime)
        val post = Post(
            id = PostId(SourceKey.HITOMI, "4042375"),
            preview = staleRef,
            full = staleFullRef,
            media = listOf(staleFullRef),
            pageUrl = "https://hitomi.la/cg/example-4042375.html",
            width = 1080,
            height = 1920,
            canonicalTags = listOf("animated"),
            rawTags = listOf("animated"),
            authorName = "najar",
            createdAtEpochMs = null,
        )
        http.textRoutes[HitomiMediaUrlResolver.GG_CONFIGURATION_URL] = refreshedConfig
        val adapter = HitomiSourceAdapter(httpClient = http, mediaUrlResolver = resolver)

        val recovered = requireNotNull(adapter.recoverPostMedia(post, staleRef))
        val refreshedWebpUrls = recovered.preview.fallbackUrls.take(2)
        val secondRecovery = requireNotNull(adapter.recoverPostMedia(recovered, staleRef))

        assertTrue(refreshedWebpUrls[0].startsWith("https://w1.gold-usergeneratedcontent.net/1783689999/"))
        assertTrue(refreshedWebpUrls[1].startsWith("https://w2.gold-usergeneratedcontent.net/1783689999/"))
        assertTrue(recovered.full?.url.orEmpty().startsWith("https://a1.gold-usergeneratedcontent.net/1783689999/"))
        assertTrue(
            recovered.full?.fallbackUrls?.getOrNull(1).orEmpty()
                .startsWith("https://a2.gold-usergeneratedcontent.net/1783689999/"),
        )
        assertEquals(refreshedWebpUrls, secondRecovery.preview.fallbackUrls.take(2))
        assertEquals(
            2,
            http.textRequests.count { request ->
                request.url == HitomiMediaUrlResolver.GG_CONFIGURATION_URL
            },
        )
    }

    @Test
    fun `still gallery cards lead with a thumbnail that survives media recovery (ADR 0043)`() = runTest {
        val config = fixture("gg-shape.js")
        val http = RoutingHitomiHttpClient().apply {
            textRoutes[HitomiMediaUrlResolver.GG_CONFIGURATION_URL] = config
            galleryBodies[4_042_375] = fixture("gallery-4042375.js").replace("\"tag\":\"animated\"", "\"tag\":\"still\"")
        }
        val adapter = HitomiSourceAdapter(httpClient = http, mediaUrlResolver = HitomiMediaUrlResolver(http))

        val post = requireNotNull(adapter.resolvePost(PostId(SourceKey.HITOMI, "4042375")))

        assertTrue(post.preview.url.orEmpty().contains("tn.gold-usergeneratedcontent.net/webpbigtn/"))
        assertTrue(post.preview.fallbackUrls.any { it.contains("/1783681201/") })
        assertEquals(emptyList<String>(), post.preview.progressiveUrls)
        assertTrue(post.media.all { it.thumbnailUrl.orEmpty().contains("tn.gold-usergeneratedcontent.net/webpsmalltn/") })

        http.textRoutes[HitomiMediaUrlResolver.GG_CONFIGURATION_URL] = config.replace("1783681201/", "1783689999/")
        val recovered = requireNotNull(adapter.recoverPostMedia(post, post.preview))

        assertEquals(post.preview.url, recovered.preview.url)
        assertTrue(recovered.preview.fallbackUrls.any { it.contains("/1783689999/") })
    }

    @Test
    fun `each page carries its own file's size (ADR 0345)`() = runTest {
        val http = RoutingHitomiHttpClient().apply {
            textRoutes[HitomiMediaUrlResolver.GG_CONFIGURATION_URL] = fixture("gg-shape.js")
            galleryBodies[4_042_375] = fixture("gallery-4042375.js").replace("\"name\":\"01.webp\",\"height\":1920", "\"name\":\"01.webp\",\"height\":3000")
        }
        val post = requireNotNull(HitomiSourceAdapter(httpClient = http, mediaUrlResolver = HitomiMediaUrlResolver(http)).resolvePost(PostId(SourceKey.HITOMI, "4042375")))

        assertEquals(1080 to 3000, post.media[0].width to post.media[0].height)
        assertEquals(1080 to 1920, post.media[1].width to post.media[1].height)
    }

    @Test
    fun `an animated gallery flags only its animated files, and a still cover keeps a thumbnail card (ADR 0043)`() = runTest {
        val http = RoutingHitomiHttpClient().apply {
            textRoutes[HitomiMediaUrlResolver.GG_CONFIGURATION_URL] = fixture("gg-shape.js")
            binaryIndexes[HitomiNozomi.urlFor(HitomiNozomiRequest())] = listOf(4_042_375)
            galleryBodies[4_042_375] = fixture("gallery-4042375.js")
                .replace("\"name\":\"01.webp\"", "\"name\":\"01.jpg\"")
                .replace("\"name\":\"02.webp\"", "\"name\":\"02.GIF\"")
        }
        val adapter = adapter(http)

        val card = adapter.search(query(), null).items.single()
        val post = requireNotNull(adapter.resolvePost(PostId(SourceKey.HITOMI, "4042375")))

        listOf(card.preview, post.preview).forEach { preview ->
            assertFalse(preview.isAnimated)
            assertTrue(preview.url.orEmpty().contains("tn.gold-usergeneratedcontent.net/webpbigtn/"))
        }
        assertEquals(listOf(false, true, true), post.media.take(3).map(ImageRef::isAnimated))
        assertTrue(post.media[0].thumbnailUrl.orEmpty().contains("/webpsmalltn/"))
        assertNull(post.media[1].thumbnailUrl)
        assertTrue(post.media[1].url.orEmpty().contains("/webp/"))
    }

    @Test
    fun `an animated cover keeps its animation and names its thumbnail, so a card paints the thumbnail first (ADR 0105)`() = runTest {
        val http = RoutingHitomiHttpClient().apply {
            textRoutes[HitomiMediaUrlResolver.GG_CONFIGURATION_URL] = fixture("gg-shape.js")
            binaryIndexes[HitomiNozomi.urlFor(HitomiNozomiRequest())] = listOf(4_042_375)
            galleryBodies[4_042_375] = fixture("gallery-4042375.js").replace("\"name\":\"01.webp\"", "\"name\":\"01.GIF\"")
        }
        val adapter = adapter(http)

        val card = adapter.search(query(), null).items.single()
        val post = requireNotNull(adapter.resolvePost(PostId(SourceKey.HITOMI, "4042375")))

        listOf(card.preview, post.preview).forEach { preview ->
            assertTrue(preview.isAnimated)
            assertFalse(preview.url.orEmpty().contains("tn.gold-usergeneratedcontent.net"))
            assertTrue(preview.thumbnailUrl.orEmpty().contains("tn.gold-usergeneratedcontent.net/webpbigtn/"))
        }
        assertNull(card.full)
    }

    @Test
    fun `an animated cover's thumbnail moves with its animation when recovery changes servers (ADR 0105)`() = runTest {
        val config = fixture("gg-shape.js")
        val http = RoutingHitomiHttpClient().apply {
            textRoutes[HitomiMediaUrlResolver.GG_CONFIGURATION_URL] = config
            galleryBodies[4_042_375] = fixture("gallery-4042375.js").replace("\"name\":\"01.webp\"", "\"name\":\"01.GIF\"")
        }
        val adapter = HitomiSourceAdapter(httpClient = http, mediaUrlResolver = HitomiMediaUrlResolver(http))
        val post = requireNotNull(adapter.resolvePost(PostId(SourceKey.HITOMI, "4042375")))
        val thumbnail = requireNotNull(post.preview.thumbnailUrl)

        http.textRoutes[HitomiMediaUrlResolver.GG_CONFIGURATION_URL] = config
            .replace("var o = 0;", "var o = 1;")
            .replace("o = 1; break;", "o = 0; break;")
        val recovered = requireNotNull(adapter.recoverPostMedia(post, post.preview))

        assertTrue(recovered.preview.isAnimated)
        val server = Regex("""^https://([ab])tn\.""")
        val before = requireNotNull(server.find(thumbnail)).groupValues[1]
        val after = requireNotNull(server.find(recovered.preview.thumbnailUrl.orEmpty())).groupValues[1]
        assertTrue(before != after)
        assertEquals(thumbnail.substringAfter("/webpbigtn/"), recovered.preview.thumbnailUrl.orEmpty().substringAfter("/webpbigtn/"))
    }

    @Test
    fun `smallest typed include drives popular range intersection and exclusions`() = runTest {
        val artistAutocomplete = HitomiProtocol.autocompleteUrl("artist", "najar")
        val typeAutocomplete = HitomiProtocol.autocompleteUrl("type", "artistcg")
        val typePopular = HitomiNozomi.urlFor(
            HitomiNozomiRequest(
                area = "type",
                tag = "artistcg",
                language = "english",
                sort = HitomiNozomiSort.POPULAR_MONTH,
            ),
        )
        val artistNewest = HitomiNozomi.urlFor(
            HitomiNozomiRequest(area = "artist", tag = "najar", language = "english"),
        )
        val excludedFemale = HitomiNozomi.urlFor(
            HitomiNozomiRequest(area = "tag", tag = "female:x-ray", language = "english"),
        )
        val http = RoutingHitomiHttpClient().apply {
            textRoutes[artistAutocomplete] = "[[\"najar\",100,\"artist\"]]"
            textRoutes[typeAutocomplete] = "[[\"artistcg\",2,\"type\"]]"
            binaryIndexes[typePopular] = listOf(4, 3)
            binaryIndexes[artistNewest] = listOf(5, 4, 3, 2)
            binaryIndexes[excludedFemale] = listOf(3)
        }
        val adapter = adapter(http, pageSize = 3)
        adapter.autocompleteFaceted(
            "najar",
            FacetedSearchScope(SearchFacet.ARTIST, "artist"),
            10,
        )
        adapter.autocompleteFaceted(
            "artistcg",
            FacetedSearchScope(SearchFacet.TYPE, "type"),
            10,
        )
        val query = query(
            include = listOf(
                SearchTerm("najar", SearchFacet.ARTIST, "artist"),
                SearchTerm("artistcg", SearchFacet.TYPE, "type"),
                SearchTerm("english", SearchFacet.LANGUAGE, "language"),
            ),
            exclude = listOf(SearchTerm("x-ray", SearchFacet.TAG, "female")),
            sort = SortMode.POPULAR,
        )

        val page = adapter.search(query, null)

        assertEquals(listOf("4"), page.items.map { it.id.sourcePostId })
        assertEquals(typePopular, http.binaryRequests.last().url)
        assertTrue(http.binaryRequests.any { it.url == artistNewest })
        assertTrue(http.binaryRequests.any { it.url == excludedFemale })
        assertNull(page.nextPageToken)
    }

    @Test
    fun `negative language is subtracted as an exact membership list`() = runTest {
        val all = HitomiNozomi.urlFor(HitomiNozomiRequest())
        val english = HitomiNozomi.urlFor(HitomiNozomiRequest(language = "english"))
        val http = RoutingHitomiHttpClient().apply {
            binaryIndexes[all] = listOf(4, 3, 2)
            binaryIndexes[english] = listOf(3, 2)
        }
        val adapter = adapter(http, pageSize = 3)

        val page = adapter.search(
            query(exclude = listOf(SearchTerm("english", SearchFacet.LANGUAGE, "language"))),
            null,
        )

        assertEquals(listOf("4"), page.items.map { it.id.sourcePostId })
        assertTrue(http.binaryRequests.any { it.url == english })
    }

    @Test
    fun `a page whose galleries could not be fetched fails instead of moving past them`() = runTest {
        val all = HitomiNozomi.urlFor(HitomiNozomiRequest())
        suspend fun failure(status: Int): SourceFailureReason? {
            val http = RoutingHitomiHttpClient().apply {
                binaryIndexes[all] = listOf(3, 2, 1)
                galleryStatuses[2] = status
            }
            return (runCatching { adapter(http, pageSize = 2).search(query(), null) }.exceptionOrNull() as? SourceAdapterException)?.reason
        }

        assertEquals(SourceFailureReason.NETWORK, failure(503))
        assertEquals(SourceFailureReason.RATE_LIMITED, failure(429))
        assertNull(failure(404))
    }

    @Test
    fun `the indexes a search combines download together`() = runTest {
        val first = HitomiNozomi.urlFor(HitomiNozomiRequest(area = "tag", tag = "female:x-ray"))
        val second = HitomiNozomi.urlFor(HitomiNozomiRequest(area = "tag", tag = "female:glasses"))
        val release = CompletableDeferred<Unit>()
        val started = listOf(first, second).associateWith { CompletableDeferred<Unit>() }
        val http = RoutingHitomiHttpClient().apply {
            binaryIndexes[HitomiNozomi.urlFor(HitomiNozomiRequest())] = listOf(4, 3, 2, 1)
            binaryIndexes[first] = listOf(3)
            binaryIndexes[second] = listOf(2)
            binaryRequestStarted.putAll(started)
            binaryRequestRelease.putAll(started.mapValues { release })
        }
        val exclude = listOf("x-ray", "glasses").map { SearchTerm(it, SearchFacet.TAG, "female") }

        val page = async { adapter(http, callContext = EmptyCoroutineContext).search(query(exclude = exclude), null) }
        runCurrent()

        assertTrue(started.values.all { it.isCompleted })
        release.complete(Unit)
        assertEquals(listOf("4", "1"), page.await().items.map { it.id.sourcePostId })
    }

    @Test
    fun `search hydration is bounded ordered isolated and sparse while resolve is complete (ADR 0043)`() = runTest {
        val all = HitomiNozomi.urlFor(HitomiNozomiRequest())
        val mediaCalls = AtomicInteger(0)
        val http = RoutingHitomiHttpClient().apply {
            binaryIndexes[all] = listOf(4_042_375, 999, 7_231)
            galleryBodies[4_042_375] = fixture("gallery-4042375.js")
            galleryBodies[999] = "var galleryinfo = {broken};"
            galleryBodies[7_231] = fixture("gallery-7231.js")
            galleryDelayMs = 50L
        }
        val adapter = adapter(
            http = http,
            pageSize = 3,
            hydrationConcurrency = 2,
            mediaCalls = mediaCalls,
        )

        val cards = adapter.search(query(), null).items

        assertEquals(listOf("4042375", "7231"), cards.map { it.id.sourcePostId })
        assertEquals(2, http.maxGalleryConcurrency.get())
        val animatedCard = cards.first()
        assertEquals("Hana 12/2024 webp Animated", animatedCard.title)
        assertEquals("najar", animatedCard.authorName)
        assertEquals("najar", animatedCard.creatorProfile?.profileId)
        assertEquals("artist:najar", animatedCard.creatorProfile?.uploadsQuery)
        assertEquals("https://hitomi.la/artist/najar-all.html", animatedCard.creatorProfile?.profileUrl)
        assertEquals(1, animatedCard.creatorProfiles.size)
        assertEquals(44, animatedCard.mediaCount)
        assertTrue(animatedCard.media.isEmpty())
        assertNull(animatedCard.full)
        assertTrue(animatedCard.preview.url?.contains("/webp/") == true)
        assertTrue(animatedCard.preview.isAnimated)
        assertTrue(animatedCard.taxonomy.any { it.facet == SearchFacet.SERIES && it.value == "the idolmaster" })
        assertTrue(animatedCard.taxonomy.any { it.facet == SearchFacet.TAG && it.sourceNamespace == "female" })
        assertEquals(
            OffsetDateTime.parse("2026-07-09T23:41:00-05:00").toInstant().toEpochMilli(),
            animatedCard.createdAtEpochMs,
        )
        assertSparseAnimeCard(cards.last())
        assertEquals(2, mediaCalls.get())

        val resolved = requireNotNull(adapter.resolvePost(PostId(SourceKey.HITOMI, "4042375")))
        assertEquals(44, resolved.media.size)
        assertEquals(44, resolved.mediaCount)
        assertTrue(resolved.preview.url?.contains("/webp/") == true)
        assertTrue(resolved.full?.url?.contains("/webp/") == true)
        assertEquals("image/webp", resolved.full?.mime)
        assertTrue(resolved.media.all { it.isAnimated })
        assertTrue(resolved.media.all { it.url?.contains("/webp/") == true })
        assertTrue(resolved.media.all { it.progressiveUrls.isEmpty() })
        assertTrue(resolved.media.all { media ->
            media.fallbackUrls.firstOrNull()?.contains("/webp/") == true &&
                media.fallbackUrls.any { it.contains("/avif/") } &&
                media.fallbackUrls.any { it.contains("/original/") }
        })
        assertEquals(46, mediaCalls.get())

        val anime = requireNotNull(adapter.resolvePost(PostId(SourceKey.HITOMI, "7231")))
        assertResolvedAnime(anime)
        assertEquals(47, mediaCalls.get())
        assertEquals(1, http.galleryRequestCount(4_042_375))
        assertEquals(1, http.galleryRequestCount(7_231))
    }

    private fun assertSparseAnimeCard(post: Post) {
        assertEquals(1, post.mediaCount)
        assertEquals(1, post.media.size)
        assertEquals("video/mp4", post.full?.mime)
        assertTrue(post.full?.url?.contains("/videos/") == true)
        assertNull(post.creatorProfile)
        assertTrue(post.creatorProfiles.isEmpty())
    }

    private fun assertResolvedAnime(post: Post) {
        assertEquals(1, post.media.size)
        assertEquals("video/mp4", post.media.single().mime)
        assertTrue(post.media.single().url?.contains("/videos/") == true)
        assertEquals(1, post.mediaCount)
        assertNull(post.creatorProfile)
        assertTrue(post.creatorProfiles.isEmpty())
        assertNull(post.authorName)
    }
}
