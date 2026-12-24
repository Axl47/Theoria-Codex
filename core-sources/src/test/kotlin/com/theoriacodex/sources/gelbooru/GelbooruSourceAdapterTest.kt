package com.theoriacodex.sources.gelbooru

import com.theoriacodex.domain.adapter.TagKind
import com.theoriacodex.domain.adapter.CreatorPostsSourceAdapter
import com.theoriacodex.domain.adapter.RelatedPostsSourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.TagCount
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.CreatorRole
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SearchTermGroup
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.credentials.UserApiKey
import com.theoriacodex.sources.credentials.SourceCredentialsProvider
import com.theoriacodex.sources.http.SourceHttpResponse
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.testing.FakeCredentialsProvider
import com.theoriacodex.sources.testing.FakeHttpClient
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GelbooruSourceAdapterTest {
    @Test
    fun `search compiles required groups with native Gelbooru OR braces`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(statusCode = 200, body = "{\"post\":[]}")
        }
        val adapter = gelbooru(httpClient)
        val query = sampleQuery().withIncludeTermGroups(
            listOf(
                SearchTermGroup.single(SearchTerm("landscape")),
                SearchTermGroup(listOf(SearchTerm("cat"), SearchTerm("dog"))),
            )
        )

        adapter.search(query, pageToken = null)

        assertEquals(
            "landscape {cat ~ dog} sort:id:desc",
            httpClient.lastGet?.query?.get("tags"),
        )
        assertTrue(adapter.capabilities.supportsGroupedIncludeTagsServerSide)
    }

    @Test
    fun `a post is dated by its upload time, not its last edit`() = runTest {
        val body = """{"post":[{"id":"1","file_url":"https://gelbooru.com/f.jpg","created_at":"Sun Nov 23 23:05:41 -0600 2025","change":1795000000}]}"""
        val httpClient = FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(statusCode = 200, body = body) }
        val post = gelbooru(httpClient).search(sampleQuery(), pageToken = null).items.single()
        assertEquals(java.time.OffsetDateTime.parse("2025-11-23T23:05:41-06:00").toInstant().toEpochMilli(), post.createdAtEpochMs)
    }

    @Test
    fun `search attaches credentials when configured`() = runTest {
        val credentials = FakeCredentialsProvider().apply {
            gelbooruCredentials = UserApiKey(userId = "user1", apiKey = "key1")
        }
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """{"post":[{"id":"1","preview_url":"https://gelbooru.com/p.jpg","file_url":"https://gelbooru.com/f.jpg","tags":"a b"}]}""",
            )
        }
        val adapter = gelbooru(httpClient, credentials)

        adapter.search(sampleQuery(), pageToken = null)

        assertEquals("user1", httpClient.lastGet?.query?.get("user_id"))
        assertEquals("key1", httpClient.lastGet?.query?.get("api_key"))
    }

    @Test
    fun `search maps auth blocked response to auth required`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """{"success":false,"message":"API key required"}""",
            )
        }
        val adapter = gelbooru(httpClient)

        val failure = runCatching { adapter.search(sampleQuery(), pageToken = null) }.exceptionOrNull()

        require(failure is SourceAdapterException)
        assertEquals(SourceFailureReason.AUTH_REQUIRED, failure.reason)
        assertTrue(failure.message?.contains("credentials", ignoreCase = true) == true)
    }

    @Test
    fun `search maps canonical index php post url`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """{"post":[{"id":"12345678","preview_url":"https://gelbooru.com/p.jpg","file_url":"https://gelbooru.com/f.jpg","md5":"0123456789abcdef0123456789abcdef","source":"https://x.com/artist/status/1","tags":"a jojo&#039;s_bizarre_adventure"}]}""",
            )
        }
        val adapter = gelbooru(httpClient)

        val page = adapter.search(sampleQuery(), pageToken = null)

        assertEquals(
            "https://gelbooru.com/index.php?page=post&s=view&id=12345678",
            page.items.firstOrNull()?.pageUrl,
        )
        assertEquals(listOf("a", "jojo's_bizarre_adventure"), page.items.firstOrNull()?.canonicalTags)
        assertEquals("0123456789abcdef0123456789abcdef", page.items.firstOrNull()?.contentHash)
        assertEquals("https://x.com/artist/status/1", page.items.firstOrNull()?.originUrl)
    }

    @Test
    fun `search keeps pagination when a full provider page contains an unparseable post (ADR 0045)`() = runTest {
        val gelbooruHttp = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(statusCode = 200, body = fullProviderPageWithMalformedPost(enveloped = true))
        }
        val gelbooruAdapter = gelbooru(gelbooruHttp)
        val searchPage = gelbooruAdapter.search(sampleQuery(), pageToken = "1")
        assertEquals(39, searchPage.items.size)
        assertEquals("1", searchPage.items.first().id.sourcePostId)
        assertEquals("39", searchPage.items.last().id.sourcePostId)
        assertEquals("2", searchPage.nextPageToken)

        val creatorPage = (gelbooruAdapter as CreatorPostsSourceAdapter).searchCreatorPosts(
            creator = CreatorProfile(SourceKey.GELBOORU, "artist", uploadsQuery = "user:artist"),
            pageToken = "2",
        )
        assertEquals(39, creatorPage.items.size)
        assertEquals("3", creatorPage.nextPageToken)

        val rule34Http = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(statusCode = 200, body = fullProviderPageWithMalformedPost(enveloped = false))
        }
        val rule34Page = rule34(rule34Http, rule34Credentials()).search(rule34Query(), pageToken = "1")
        assertEquals(39, rule34Page.items.size)
        assertEquals("1", rule34Page.items.first().id.sourcePostId)
        assertEquals("39", rule34Page.items.last().id.sourcePostId)
        assertEquals("2", rule34Page.nextPageToken)
    }

    @Test
    fun `a well-formed page past the last full page ends paging (ADR 0042)`() = runTest {
        val bodies = listOf("", " \n", "[]", "{}", """{"@attributes":{"limit":40,"offset":1040,"count":1040}}""",
            """{"@attributes":{"limit":40,"offset":1040,"count":1040},"post":[]}""")
        for (body in bodies) {
            val page = gelbooru(FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(200, body) })
                .search(sampleQuery(), pageToken = "26")
            assertTrue(body, page.items.isEmpty() && page.nextPageToken == null)
        }
        val shortPage = (1..39).joinToString(",", """{"post":[""", "]}") { id ->
            """{"id":"$id","preview_url":"https://gelbooru.com/p$id.jpg","file_url":"https://gelbooru.com/f$id.jpg","tags":"a"}"""
        }
        val last = gelbooru(FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(200, shortPage) })
            .search(sampleQuery(), pageToken = "26")
        assertEquals(39, last.items.size)
        assertNull(last.nextPageToken)
    }

    @Test
    fun `a malformed page fails instead of ending paging (ADR 0042)`() = runTest {
        val bodies = listOf("<!DOCTYPE html><html><body>Error</body></html>", "<html>", """{"post":[{"id":"1"""",
            "Search is down. Try again later.")
        for (body in bodies) {
            val adapter = gelbooru(FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(200, body) })
            val failure = runCatching { adapter.search(sampleQuery(), pageToken = "26") }.exceptionOrNull()
            assertEquals(body, SourceFailureReason.PARSE, (failure as? SourceAdapterException)?.reason)
        }
    }

    @Test
    fun `a depth refusal fails without ending paging (ADR 0042)`() = runTest {
        val body = "Too deep! Pull it back some. Holy fuck."
        val adapter = gelbooru(FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(200, body) })
        val failure = runCatching { adapter.search(sampleQuery(), pageToken = "26") }.exceptionOrNull()
        require(failure is SourceAdapterException)
        assertEquals(SourceFailureReason.UNKNOWN, failure.reason)
    }

    @Test
    fun `search accepts direct arrays and ignores malformed optional values (ADR 0042)`() = runTest {
        suspend fun verify(id: String, fullUrl: String, adapterFactory: (SourceHttpClient) -> GelbooruFamilySourceAdapter, query: Query) {
            val httpClient = FakeHttpClient().apply {
                nextGetResponse = SourceHttpResponse(
                    statusCode = 200,
                    body = """
                        [
                          null,
                          "not-a-post",
                          {
                            "id":$id,
                            "preview_url":{},
                            "file_url":"$fullUrl",
                            "tags":[],
                            "width":"wide",
                            "created_at":"not-a-timestamp"
                          }
                        ]
                    """.trimIndent(),
                )
            }
            val post = adapterFactory(httpClient).search(query, pageToken = null).items.single()
            assertEquals(id, post.id.sourcePostId)
            assertEquals(fullUrl, post.preview.url)
            assertNull(post.width)
            assertNull(post.createdAtEpochMs)
            assertEquals(emptyList<String>(), post.canonicalTags)
            assertNull(post.creatorProfile)
        }

        verify("123", "https://gelbooru.com/full.jpg", ::gelbooru, sampleQuery())
        verify("123456", "https://img.rule34.xxx/full.jpg", { rule34(it, rule34Credentials()) }, rule34Query())
    }

    @Test
    fun `search maps creator metadata and marks the account an uploader (ADR 0241)`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """
                    {"post":[{"id":"123","preview_url":"https://gelbooru.com/p.jpg","file_url":"https://gelbooru.com/f.jpg","tags":"a b","owner":"ssfl","creator_id":"179338"}]}
                """.trimIndent(),
            )
        }
        val adapter = gelbooru(httpClient)

        val post = adapter.search(sampleQuery(), pageToken = null).items.first()

        assertNotNull(post.creatorProfile)
        assertEquals("ssfl", post.creatorProfile?.displayName)
        assertEquals("179338", post.creatorProfile?.profileId)
        assertEquals("user:ssfl", post.creatorProfile?.uploadsQuery)
        assertEquals(
            "https://gelbooru.com/index.php?page=account&s=profile&id=179338",
            post.creatorProfile?.profileUrl,
        )
        assertEquals(CreatorRole.UPLOADER, post.creatorProfile?.role)
    }

    @Test
    fun `creator search uses uploader token and leaves regular search unchanged (ADR 0042)`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """
                    {"post":[{"id":"444","preview_url":"https://gelbooru.com/p.jpg","file_url":"https://gelbooru.com/f.jpg","tags":"a b","owner":"ssfl","creator_id":"179338"}]}
                """.trimIndent(),
            )
        }
        val adapter = gelbooru(httpClient)

        val page = (adapter as CreatorPostsSourceAdapter).searchCreatorPosts(
            creator = CreatorProfile(
                source = SourceKey.GELBOORU,
                displayName = "ssfl",
                profileId = "179338",
                profileUrl = "https://gelbooru.com/index.php?page=account&s=profile&id=179338",
                uploadsQuery = "user:ssfl",
            ),
            pageToken = "2",
        )

        assertEquals("user:ssfl", httpClient.lastGet?.query?.get("tags"))
        assertEquals("2", httpClient.lastGet?.query?.get("pid"))
        assertEquals("444", page.items.first().id.sourcePostId)

        adapter.search(sampleQuery(), pageToken = null)
        assertEquals("landscape sort:id:desc", httpClient.lastGet?.query?.get("tags"))

        adapter.search(sampleQuery().withIncludeTermGroups(emptyList()), pageToken = null)
        assertEquals("", httpClient.lastGet?.query?.get("tags"))

        val sketchOnly = Query(QueryMode.Source(SourceKey.GELBOORU), emptyList<String>(), listOf("sketch"), SortMode.NEWEST, null)
        adapter.search(sketchOnly, pageToken = null)
        assertEquals("-sketch sort:id:desc", httpClient.lastGet?.query?.get("tags"))
    }

    @Test
    fun `search without owner yields non browseable creator profile`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """
                    {"post":[{"id":"123","preview_url":"https://gelbooru.com/p.jpg","file_url":"https://gelbooru.com/f.jpg","tags":"a b","creator_id":"179338"}]}
                """.trimIndent(),
            )
        }
        val adapter = gelbooru(httpClient)

        val post = adapter.search(sampleQuery(), pageToken = null).items.first()

        assertEquals("179338", post.creatorProfile?.displayName)
        assertNull(post.creatorProfile?.uploadsQuery)
    }

    @Test
    fun `search maps video mime for gelbooru posts`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """
                    {"post":[{"id":"777","preview_url":"https://gelbooru.com/p.jpg","file_url":"https://gelbooru.com/f.mp4","file_ext":"mp4","duration":"10","tags":"a b"}]}
                """.trimIndent(),
            )
        }
        val adapter = gelbooru(httpClient)

        val post = adapter.search(sampleQuery(), pageToken = null).items.first()

        assertEquals("image/jpeg", post.preview.mime)
        assertEquals("video/mp4", post.full?.mime)
        assertEquals(10_000L, post.durationMs)
    }

    @Test
    fun `search maps gelbooru sample url as progressive viewer candidate`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """
                    {"post":[{"id":"888","preview_url":"https://gelbooru.com/preview.jpg","sample_url":"https://gelbooru.com/sample.jpg","file_url":"https://gelbooru.com/full.jpg","tags":"a b"}]}
                """.trimIndent(),
            )
        }
        val adapter = gelbooru(httpClient)

        val post = adapter.search(sampleQuery(), pageToken = null).items.first()

        assertEquals("https://gelbooru.com/preview.jpg", post.preview.url)
        assertEquals("https://gelbooru.com/full.jpg", post.full?.url)
        assertEquals(listOf("https://gelbooru.com/sample.jpg"), post.full?.progressiveUrls)
    }

    @Test
    fun `search canonicalizes numbered video cdn urls with invalid host certificates (ADR 0048)`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """
                    {"post":[{"id":"889","preview_url":"https://video-cdn4.gelbooru.com/preview.jpg","sample_url":"https://video-cdn4.gelbooru.com/sample.jpg","file_url":"https://video-cdn4.gelbooru.com/videos/file.mp4","file_ext":"mp4","tags":"a b"}]}
                """.trimIndent(),
            )
        }
        val adapter = gelbooru(httpClient)

        val post = adapter.search(sampleQuery(), pageToken = null).items.first()

        assertEquals("https://gelbooru.com/preview.jpg", post.preview.url)
        assertEquals("https://gelbooru.com/videos/file.mp4", post.full?.url)
        assertEquals(listOf("https://gelbooru.com/sample.jpg"), post.full?.progressiveUrls)
    }

    @Test
    fun `fetch tag counts batches names lookup and returns counts`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """
                    {
                      "tag": [
                        {"name":"blue_hair","count":"1200"},
                        {"name":"landscape","count":"560"},
                        {"name":"jojo&#039;s_bizarre_adventure","count":"9"}
                      ]
                    }
                """.trimIndent(),
            )
        }
        val adapter = gelbooru(httpClient)

        val counts = adapter.fetchTagCounts(listOf("blue hair", "landscape", "jojo's bizarre adventure"))

        assertEquals("blue_hair landscape jojo's_bizarre_adventure", httpClient.lastGet?.query?.get("names"))
        assertEquals("3", httpClient.lastGet?.query?.get("limit"))
        assertEquals(9, counts["jojo's_bizarre_adventure"])
        assertEquals(1200, counts["blue_hair"])
        assertEquals(560, counts["landscape"])
        assertNull(counts["missing"])
    }

    @Test
    fun `a count answer carries the type its site gives each tag, and none for a tag with no type (ADR 0326)`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """
                    {"@attributes":{"limit":3,"offset":0,"count":3},"tag":[
                      {"id":50,"name":"touhou","count":822584,"type":3,"ambiguous":0},
                      {"id":61,"name":"blue_hair","count":"1200","type":"0","ambiguous":0},
                      {"id":72,"name":"original","count":90000,"type":3,"ambiguous":0},
                      {"id":83,"name":"landscape","count":560}
                    ]}
                """.trimIndent(),
            )
        }
        var answered = emptyMap<String, TagCount>()

        gelbooru(httpClient).fetchTagCountsWithKinds(listOf("touhou", "blue hair", "original", "landscape")) { answered = it }

        assertEquals(
            mapOf(
                "touhou" to TagCount(822584, kind = TagKind.SERIES),
                "blue_hair" to TagCount(1200, kind = TagKind.GENERAL),
                "original" to TagCount(90000, kind = TagKind.SERIES),
                "landscape" to TagCount(560, kind = null),
            ),
            answered,
        )
    }

    @Test
    fun `rule34 counts a tag from an XML answer (ADR 0042)`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(200, """<?xml version="1.0"?><tags type="array"><tag type="1" count="27" name="wlop" ambiguous="false" id="1"/></tags>""")
        }
        var answered = emptyMap<String, TagCount>()

        rule34(httpClient, rule34Credentials()).fetchTagCountsWithKinds(listOf("wlop")) { answered = it }

        assertEquals(mapOf("wlop" to TagCount(27, TagKind.ARTIST)), answered)
    }

    @Test
    fun `rule34 search attaches credentials and maps canonical post url (ADR 0042)`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """
                    [
                      {
                        "id":"123456",
                        "preview_url":"https://img.rule34.xxx/preview.jpg",
                        "file_url":"https://img.rule34.xxx/full.jpg",
                        "hash":"fedcba9876543210fedcba9876543210",
                        "tags":"genshin_impact lumine"
                      }
                    ]
                """.trimIndent(),
            )
        }
        val adapter = rule34(httpClient, rule34Credentials())

        val page = adapter.search(rule34Query(), pageToken = null)

        assertEquals("https://api.rule34.xxx/index.php", httpClient.lastGet?.url)
        assertEquals("Mozilla/5.0", httpClient.lastGet?.headers?.get("User-Agent"))
        assertEquals("42", httpClient.lastGet?.query?.get("user_id"))
        assertEquals("secret", httpClient.lastGet?.query?.get("api_key"))
        assertEquals(
            "https://rule34.xxx/index.php?page=post&s=view&id=123456",
            page.items.first().pageUrl,
        )
        assertEquals("fedcba9876543210fedcba9876543210", page.items.first().contentHash)
    }

    @Test
    fun `rule34 spells sorts and post lookups its own way`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(statusCode = 200, body = "[]")
        }
        val adapter = rule34(httpClient, rule34Credentials())

        adapter.search(rule34Query().copy(sort = SortMode.TOP), pageToken = null)
        assertEquals("genshin_impact sort:score", httpClient.lastGet?.query?.get("tags"))

        adapter.search(rule34Query().withIncludeTermGroups(listOf(SearchTermGroup.single(SearchTerm("Blue Hair")))), null)
        assertEquals("blue_hair", httpClient.lastGet?.query?.get("tags"))

        adapter.resolvePost(PostId(SourceKey.RULE34XXX, "77"))
        assertEquals("id:77", httpClient.lastGet?.query?.get("tags"))
        assertNull(httpClient.lastGet?.query?.get("id"))
    }

    @Test
    fun `rule34 exposes neither creator nor related posts (ADR 0042)`() {
        val rule34 = rule34(FakeHttpClient())
        val gelbooru = gelbooru(FakeHttpClient())

        assertFalse(rule34 is CreatorPostsSourceAdapter)
        assertFalse(rule34 is RelatedPostsSourceAdapter)
        assertFalse(rule34.capabilities.supportsGroupedIncludeTagsServerSide)
        assertTrue(gelbooru is CreatorPostsSourceAdapter)
        assertTrue(gelbooru is RelatedPostsSourceAdapter)
    }

    @Test
    fun `rule34 autocomplete parses json suggestions`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """
                    [
                      {"label":"genshin_impact (237880)","value":"genshin_impact"},
                      {"label":"genshin (59)","value":"genshin"}
                    ]
                """.trimIndent(),
            )
        }
        val adapter = rule34(httpClient)

        val suggestions = adapter.autocompleteTags("gensh", limit = 10)

        assertEquals("https://api.rule34.xxx/autocomplete.php", httpClient.lastGet?.url)
        assertEquals("genshin_impact", suggestions.first().text)
        assertEquals(237880, suggestions.first().count)
        assertEquals("genshin", suggestions[1].text)
    }

    @Test
    fun `rule34 search without credentials returns auth required`() = runTest {
        val adapter = rule34(FakeHttpClient())

        val failure = runCatching { adapter.search(rule34Query(), pageToken = null) }.exceptionOrNull()

        require(failure is SourceAdapterException)
        assertEquals(SourceFailureReason.AUTH_REQUIRED, failure.reason)
        assertTrue(failure.message?.contains("credentials", ignoreCase = true) == true)
    }

    @Test
    fun `rule34 maps a rejected key in a successful body to auth required`() = runTest {
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = "\"Missing authentication. Go to api.rule34.xxx for more information\"",
            )
        }
        val adapter = rule34(httpClient, rule34Credentials())

        val failure = runCatching { adapter.search(rule34Query(), pageToken = null) }.exceptionOrNull()

        require(failure is SourceAdapterException)
        assertEquals(SourceFailureReason.AUTH_REQUIRED, failure.reason)
    }

    private fun gelbooru(
        httpClient: SourceHttpClient,
        credentials: SourceCredentialsProvider = FakeCredentialsProvider(),
    ): GelbooruFamilySourceAdapter = GelbooruSourceAdapter(GelbooruSite.GELBOORU, httpClient, { credentials.userApiKey(SourceKey.GELBOORU) })

    private fun rule34(
        httpClient: SourceHttpClient,
        credentials: SourceCredentialsProvider = FakeCredentialsProvider(),
    ): GelbooruFamilySourceAdapter = GelbooruSourceAdapter(GelbooruSite.RULE34XXX, httpClient, { credentials.userApiKey(SourceKey.RULE34XXX) })

    private fun rule34Credentials() = FakeCredentialsProvider().apply {
        rule34XxxCredentials = UserApiKey(userId = "42", apiKey = "secret")
    }

    private fun rule34Query(): Query {
        return Query(
            mode = QueryMode.Source(SourceKey.RULE34XXX),
            includeTags = listOf("genshin_impact"),
            excludeTags = emptyList(),
            sort = SortMode.NEWEST,
            dateRange = null,
        )
    }

    private fun sampleQuery(): Query {
        return Query(
            mode = QueryMode.Source(SourceKey.GELBOORU),
            includeTags = listOf("landscape"),
            excludeTags = emptyList(),
            sort = SortMode.NEWEST,
            dateRange = null,
        )
    }

    private fun fullProviderPageWithMalformedPost(enveloped: Boolean = true): String = buildString {
        if (enveloped) append("{\"post\":")
        append("[")
        repeat(40) { index ->
            if (index > 0) append(",")
            if (index == 39) {
                append("""{"id":null,"tags":"malformed"}""")
            } else {
                append("""{"id":"${index + 1}","tags":"tag${index}"}""")
            }
        }
        append("]")
        if (enveloped) append("}")
    }
}
