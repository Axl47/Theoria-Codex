package com.theoriacodex.sources.custom

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.adapter.TagCount
import com.theoriacodex.domain.adapter.TagKind
import com.theoriacodex.domain.adapter.TypedTagCountLookupSourceAdapter
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.query.SearchTermLimit
import com.theoriacodex.domain.source.ProtocolFamily
import com.theoriacodex.domain.source.SiteAddress
import com.theoriacodex.domain.source.SiteAddressParse
import com.theoriacodex.domain.source.SiteCredentials
import com.theoriacodex.domain.source.SiteHeaders
import com.theoriacodex.domain.source.SiteProfile
import com.theoriacodex.sources.testing.ScriptedHttpClient
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class FamilyAdapterTest {
    private val http = ScriptedHttpClient()

    @Test
    fun `a custom Danbooru site sends its keys, headers and term limit (ADR 0041)`() = runTest {
        val context = SiteRequestContext(http, SiteHeaders(userAgent = "Custom/1.0", referer = "https://booru.example/"), SiteCredentials("alice", "k1"))
        val profile = profile(ProtocolFamily.DANBOORU, termLimit = 4)
        val adapter = DanbooruFamily.createAdapter(profile, SourceKey.of(profile), context)
        http.enqueueGet(
            url = "https://booru.example/posts/7.json",
            query = mapOf("login" to "alice", "api_key" to "k1"),
            requiredHeaders = mapOf("User-Agent" to "Custom/1.0", "Referer" to "https://booru.example/"),
            body = """{"id":7,"file_url":"http://cdn.booru.example/7.jpg","large_file_url":"//cdn.booru.example/s/7.jpg","tag_string":"a"}""",
        )

        val post = adapter.resolvePost(PostId(SourceKey.of(profile), "7"))!!

        assertEquals(SearchTermLimit(maxTerms = 4, rankedSortUsesTerm = true), adapter.capabilities.searchTermLimit)
        assertEquals("https://cdn.booru.example/7.jpg", post.full?.url)
        assertEquals(listOf("https://cdn.booru.example/s/7.jpg"), post.full?.progressiveUrls)
        http.assertExhausted()
    }

    @Test
    fun `a keyed site without saved keys fails before any request`() = runTest {
        val profile = profile(ProtocolFamily.GELBOORU_02, credentialsRequired = true)
        val adapter = GelbooruFamily.createAdapter(profile, SourceKey.of(profile), SiteRequestContext(http))

        val failure = runCatching { adapter.search(query(), null) }.exceptionOrNull()

        assertEquals(SourceFailureReason.AUTH_REQUIRED, (failure as SourceAdapterException).reason)
        http.assertExhausted()
    }

    @Test
    fun `a custom Gelbooru site expands OR groups client-side and sends keys as user_id (ADR 0040)`() = runTest {
        val profile = profile(ProtocolFamily.GELBOORU_02)
        val adapter = GelbooruFamily.createAdapter(
            profile,
            SourceKey.of(profile),
            SiteRequestContext(http, credentials = SiteCredentials("42", "k2")),
        )
        http.enqueueGet(
            url = "https://booru.example/index.php",
            query = mapOf(
                "page" to "dapi", "json" to "1", "s" to "post", "q" to "index", "pid" to "0", "limit" to "40",
                "tags" to "sky", "user_id" to "42", "api_key" to "k2",
            ),
            requiredHeaders = mapOf("User-Agent" to com.theoriacodex.sources.http.THEORIA_SOURCE_USER_AGENT),
            body = "",
        )

        adapter.search(query(), null)

        assertEquals(false, adapter.capabilities.supportsGroupedIncludeTagsServerSide)
        http.assertExhausted()
    }

    @Test
    fun `an XML-only tag list switches suggestions to autocomplete and counts to one tag at a time (ADR 0040, 0042)`() = runTest {
        val profile = profile(ProtocolFamily.GELBOORU_02)
        val adapter = GelbooruFamily.createAdapter(profile, SourceKey.of(profile), SiteRequestContext(http))
        val safebooruTagList = FixtureSiteTransport.resource("safebooru/tag_list_ignores_json.xml").decodeToString()
        val autocomplete = """[{"label":"sky (355769)","value":"sky"},{"label":"skyline (2705)","value":"skyline"}]"""
        http.enqueueGet(
            url = "https://booru.example/index.php",
            query = mapOf(
                "page" to "dapi", "json" to "1", "s" to "tag", "q" to "index", "name_pattern" to "sky%",
                "orderby" to "count", "order" to "desc", "limit" to "10",
            ),
            body = safebooruTagList,
        )
        http.enqueueGet(url = "https://booru.example/autocomplete.php", query = mapOf("q" to "sky"), body = autocomplete)
        http.enqueueGet(
            url = "https://booru.example/index.php",
            query = mapOf("page" to "dapi", "json" to "1", "s" to "tag", "q" to "index", "name" to "wlop", "limit" to "1"),
            body = """<?xml version="1.0" encoding="UTF-8"?><tags type="array"><tag type="1" count="27" name="wlop" ambiguous="false" id="1"/></tags>""",
        )
        http.enqueueGet(
            url = "https://booru.example/index.php",
            query = mapOf("page" to "dapi", "json" to "1", "s" to "tag", "q" to "index", "name" to "sky", "limit" to "1"),
            body = """<?xml version="1.0" encoding="UTF-8"?><tag type="array"/>""",
        )
        http.enqueueGet(url = "https://booru.example/autocomplete.php", query = mapOf("q" to "sky"), body = autocomplete)

        val suggestions = adapter.autocompleteTags("sky", limit = 10)
        val counts = mutableMapOf<String, TagCount>()
        listOf("wlop", "sky").forEach { tag -> (adapter as TypedTagCountLookupSourceAdapter).fetchTagCountsWithKinds(listOf(tag)) { counts += it } }
        val trending = adapter.trendingTags(limit = 10)

        assertEquals(listOf("sky", "skyline"), suggestions.map { it.text })
        assertEquals(mapOf("wlop" to TagCount(27, TagKind.ARTIST), "sky" to TagCount(355_769)), counts)
        assertEquals(emptyList<Any>(), trending)
        http.assertExhausted()
    }

    @Test
    fun `a stored site keeps its stored id whatever its address now derives (ADR 0004)`() {
        val families = SiteFamilyRegistry.default().families

        val sources = families.map { siteFamily ->
            val stored = profile(siteFamily.family).copy(sourceId = "custom_old_example")
            siteFamily.createAdapter(stored, SourceKey.of(stored), SiteRequestContext(http)).sourceKey.id
        }

        assertEquals(List(families.size) { "custom_old_example" }, sources)
        assertEquals(true, families.isNotEmpty())
    }

    private fun profile(family: ProtocolFamily, termLimit: Int? = null, credentialsRequired: Boolean = false): SiteProfile {
        val address = (SiteAddress.parse("booru.example") as SiteAddressParse.Valid).address
        return SiteProfile(
            sourceId = address.derivedSourceId,
            address = address,
            label = "Booru",
            familyId = family.name,
            searchTermLimit = termLimit,
            credentialsRequired = credentialsRequired,
            addedAtEpochMs = 0,
        )
    }

    private fun query() = Query(
        mode = QueryMode.Source(SourceKey.GELBOORU),
        includeTags = listOf("sky"),
        excludeTags = emptyList(),
        sort = SortMode.NEWEST,
        dateRange = null,
    )
}
