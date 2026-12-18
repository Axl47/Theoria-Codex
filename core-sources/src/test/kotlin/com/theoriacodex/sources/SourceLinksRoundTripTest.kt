package com.theoriacodex.sources

import com.theoriacodex.domain.adapter.CreatorPostsSourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.links.PostLink
import com.theoriacodex.domain.links.SourceLinks
import com.theoriacodex.domain.links.WebAddress
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.source.SiteAddress
import com.theoriacodex.domain.source.SiteAddressParse
import com.theoriacodex.domain.source.SiteProfile
import com.theoriacodex.sources.custom.SiteFamilyRegistry
import com.theoriacodex.sources.custom.SiteRequestContext
import com.theoriacodex.sources.hitomi.HitomiMediaCandidate
import com.theoriacodex.sources.hitomi.HitomiMediaFile
import com.theoriacodex.sources.hitomi.HitomiMediaFormat
import com.theoriacodex.sources.hitomi.HitomiSourceAdapter
import com.theoriacodex.sources.hitomi.hitomiArtistProfile
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import com.theoriacodex.sources.testing.FakeHttpClient
import com.theoriacodex.sources.testing.providerPageCredentials
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SourceLinksRoundTripTest {
    @Test
    fun `every address an adapter writes into a post leads back to that post and its creators (ADR 0240)`() = runTest {
        for (site in builtInSites() + customSites()) {
            val source = site.adapter.sourceKey
            val post = requireNotNull(site.adapter.resolvePost(PostId(source, site.postId))) { "$source did not resolve its fixture" }
            assertEquals(source.id, PostLink(site.postId), site.links.post(address(post.pageUrl)))

            val browsing = site.adapter as? CreatorPostsSourceAdapter ?: continue
            val creators = (post.creatorProfiles + listOfNotNull(post.creatorProfile)).distinct()
            assertEquals("$source fixture has no creator", true, creators.isNotEmpty())
            for (creator in creators) {
                val linkedId = requireNotNull(site.links.creatorId(address(creator.profileUrl))) { "${creator.profileUrl} names no creator" }
                val opened = requireNotNull(browsing.creatorFromLink(linkedId)) { "${creator.profileUrl} opened no creator" }
                assertEquals(source.id, creator.identity(), opened.identity())
                assertEquals(source.id, true, browsing.supportsCreator(opened))
            }
        }
    }

    @Test
    fun `every built-in source recognises its own web addresses`() {
        assertEquals(SourceKey.builtIns.toSet(), builtInSourceLinks.keys)
    }

    @Test
    fun `a danbooru tag page opens a creator only for an artist tag`() = runTest {
        val links = builtInSourceLinks.getValue(SourceKey.DANBOORU)
        suspend fun opened(tags: String) = (registry(RoutedSite(tags)).adapterFor(SourceKey.DANBOORU) as CreatorPostsSourceAdapter)
            .creatorFromLink("some_tag")

        assertEquals("some_tag", opened("""[{"name":"some_tag","category":1}]""")?.uploadsQuery)
        assertNull(opened("""[{"name":"some_tag","category":0}]"""))
        assertNull(opened("[]"))
        assertEquals("some_tag", links.creatorId(address("https://danbooru.donmai.us/posts?tags=some_tag&page=2")))
        listOf("a+b", "a%20b", "-a", "~a", "a*", "").forEach { tags ->
            assertNull(tags, links.creatorId(address("https://danbooru.donmai.us/posts?tags=$tags")))
        }
        assertNull(links.creatorId(address("https://danbooru.donmai.us/posts/12?tags=some_tag")))
    }

    @Test
    fun `a custom site only answers for its own host and install path`() {
        val links = SiteFamilyRegistry.default().families.map { it.links("https://booru.example/sub") }
        fun postIds(url: String) = links.mapNotNull { it.post(address(url))?.postId }

        assertEquals(listOf("7"), postIds("https://www.booru.example/sub/posts/7"))
        assertEquals(listOf("7"), postIds("https://booru.example/sub/index.php?page=post&s=view&id=7"))
        listOf("https://booru.example/posts/7", "https://booru.example/subway/posts/7", "https://other.example/sub/posts/7").forEach {
            assertEquals(it, emptyList<String>(), postIds(it))
        }
    }

    @Test
    fun `an nhentai artist link with a lossy slug opens the artist the site names`() = runTest {
        val site = RoutedSite("""[{"id":1,"type":"group","name":"b b joker","slug":"b-b-joker","count":9},{"id":2,"type":"artist","name":"b.b. joker","slug":"b-b-joker","count":4}]""")
        val adapter = registry(site).adapterFor(SourceKey.NHENTAI) as CreatorPostsSourceAdapter
        val linkedId = builtInSourceLinks.getValue(SourceKey.NHENTAI).creatorId(address("https://nhentai.net/artist/b-b-joker/popular"))

        assertEquals("b.b. joker", adapter.creatorFromLink(requireNotNull(linkedId))?.profileId)
        assertEquals("someone new", adapter.creatorFromLink("someone-new")?.profileId)
    }

    @Test
    fun `a hitomi artist address leads back to the artist whatever the name holds`() {
        val links = builtInSourceLinks.getValue(SourceKey.HITOMI)
        for (name in listOf("arisue tsukasa", "c++", "あいう", "\uD83D\uDE00".repeat(256))) {
            assertEquals(name, links.creatorId(address(hitomiArtistProfile(name)?.profileUrl)))
        }
        assertEquals("https://hitomi.la/artist/c%2B%2B-all.html", hitomiArtistProfile("C++")?.profileUrl)
    }

    @Test
    fun `a plus in the address hitomi gives for an artist is a plus, not a space`() {
        val profile = hitomiArtistProfile("C++", "/artist/c++-all.html")

        assertEquals("https://hitomi.la/artist/c++-all.html", profile?.profileUrl)
        assertEquals("c++", builtInSourceLinks.getValue(SourceKey.HITOMI).creatorId(address(profile?.profileUrl)))
        assertEquals(
            "https://hitomi.la/artist/arisue%20tsukasa-all.html",
            hitomiArtistProfile("arisue tsukasa", "/artist/arisue+tsukasa-all.html")?.profileUrl,
        )
        assertEquals("https://hitomi.la/artist/najar-all.html", hitomiArtistProfile("najar", "//a+b/artist/najar-all.html")?.profileUrl)
    }

    private class LinkedSite(val adapter: SourceAdapter, val links: SourceLinks, val postId: String = "42")

    private class RoutedSite(private val body: String) : SourceHttpClient by FakeHttpClient() {
        override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>) = SourceHttpResponse(200, body)

        override suspend fun postJson(url: String, body: String, headers: Map<String, String>) = SourceHttpResponse(200, this.body)
    }

    private class PageRoutes(private val post: String, private val creator: String = "") : SourceHttpClient by FakeHttpClient() {
        override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse {
            val asksForCreator = url.endsWith("/tags.json") || "/profile/" in url || query["page"] == "account"
            return SourceHttpResponse(200, if (asksForCreator) creator else post)
        }

        override suspend fun postJson(url: String, body: String, headers: Map<String, String>) = SourceHttpResponse(200, creator)
    }

    private fun registry(http: SourceHttpClient) = RealAdapterRegistry(providerPageCredentials(), http, SourceKey.builtIns.toSet())

    private fun builtInSites(): List<LinkedSite> = SourceKey.builtIns.map { source ->
        val adapter = when (source) {
            SourceKey.HITOMI -> HitomiSourceAdapter(PageRoutes(resource("/hitomi/2026-07-10/gallery-4042375.js")), mediaCandidates = ::hitomiCandidate)
            else -> requireNotNull(registry(pages(source)).adapterFor(source))
        }
        LinkedSite(adapter, builtInSourceLinks.getValue(source), if (source == SourceKey.HITOMI) "4042375" else "42")
    }

    private suspend fun hitomiCandidate(file: HitomiMediaFile) =
        listOf(HitomiMediaCandidate("https://cdn.example/${file.hash}", "image/webp", HitomiMediaFormat.WEBP, 1, false, "fixture"))

    private fun customSites(): List<LinkedSite> = SiteFamilyRegistry.default().families.map { family ->
        val address = (SiteAddress.parse("https://booru.example/sub") as SiteAddressParse.Valid).address
        val profile = SiteProfile(address.derivedSourceId, address, "Booru", family.family.name, addedAtEpochMs = 0)
        val pages = if (family.family.name == "DANBOORU") DANBOORU_PAGES else GELBOORU_PAGES
        LinkedSite(family.createAdapter(profile, SourceKey.of(profile), SiteRequestContext(pages)), family.links(address.baseUrl))
    }

    private fun pages(source: SourceKey): SourceHttpClient = when (source) {
        SourceKey.DANBOORU, SourceKey.AIBOORU -> DANBOORU_PAGES
        SourceKey.GELBOORU, SourceKey.RULE34XXX -> GELBOORU_PAGES
        SourceKey.PIXIV -> PageRoutes("""{"illust":{"id":42,"user":{"id":7,"name":"Artist"}}}""")
        SourceKey.NHENTAI -> PageRoutes(
            post = """{"id":42,"media_id":100,"tags":[{"type":"artist","name":"b.b. joker"},{"type":"artist","name":"ka-re"}]}""",
            creator = """[{"id":1,"type":"artist","name":"b.b. joker","slug":"b-b-joker","count":4},{"id":2,"type":"artist","name":"ka-re","slug":"ka-re","count":2}]""",
        )
        SourceKey.IWARA -> PageRoutes(
            post = """{"id":"42","slug":"clip","user":$IWARA_USER}""",
            creator = """{"user":$IWARA_USER}""",
        )
        SourceKey.RULE34PAHEAL -> PageRoutes("""<html><body><img id="main_image" src="https://cdn.example/42.png"></body></html>""")
        SourceKey.RULE34VIDEO, SourceKey.RULE34GEN -> PageRoutes(
            """<html><script>var player = {video_title: 'Clip', video_url: 'https://cdn.example/42.mp4'}; kt_player('kt_player');</script></html>""",
        )
        else -> error("No link fixture for $source")
    }

    private fun address(url: String?): WebAddress {
        assertNotNull(url)
        return requireNotNull(WebAddress.parse(url.orEmpty())) { "$url is not a web address" }
    }

    private fun resource(name: String) = requireNotNull(javaClass.getResource(name)).readText()

    private fun CreatorProfile.identity() = listOf(source.id, profileId, profileUrl, uploadsQuery)

    private companion object {
        const val IWARA_USER = """{"id":"u-7","name":"Artist","username":"artist_7"}"""
        val DANBOORU_PAGES = PageRoutes(
            post = """{"id":42,"file_url":"https://cdn.example/42.jpg","tag_string":"sky","tag_string_artist":"a&b_(style)+c"}""",
            creator = """[{"name":"a&b_(style)+c","category":1}]""",
        )
        val GELBOORU_PAGES = PageRoutes(
            post = """[{"id":42,"file_url":"https://cdn.example/42.jpg","tags":"sky","owner":"alice","creator_id":9}]""",
            creator = """<a href="index.php?page=post&amp;s=list&amp;tags=user:alice">Posts</a>""",
        )
    }
}
