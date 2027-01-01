package com.theoriacodex.sources.pixiv

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.sources.credentials.PixivAuthTokens
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import com.theoriacodex.sources.testing.FakeCredentialsProvider
import com.theoriacodex.sources.testing.FakeHttpClient
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PixivSourceAdapterTest {
    @Test
    fun `related posts use bounded first response and preserve unique provider order`() = runTest {
        val credentials = FakeCredentialsProvider().apply {
            pixivTokens = PixivAuthTokens(
                accessToken = "access",
                refreshToken = "refresh",
                expiresAtEpochMs = Long.MAX_VALUE,
            )
        }
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """
                    {
                      "illusts": [
                        ${pixivIllustJson(10)},
                        ${pixivIllustJson(20)},
                        ${pixivIllustJson(20)},
                        ${pixivIllustJson(30)},
                        ${pixivIllustJson(40)}
                      ],
                      "next_url": "https://app-api.pixiv.net/v2/illust/related?viewed%5B0%5D=20"
                    }
                """.trimIndent(),
            )
        }
        val adapter = PixivSourceAdapter(
            httpClient = httpClient,
            credentialsProvider = credentials,
            minRequestIntervalMs = 0L,
        )

        val posts = adapter.relatedPosts(PostId(SourceKey.PIXIV, "10"), limit = 2)

        assertEquals(listOf("20", "30"), posts.map { post -> post.id.sourcePostId })
        assertEquals("https://app-api.pixiv.net/v2/illust/related", httpClient.lastGet?.url)
        assertEquals("10", httpClient.lastGet?.query?.get("illust_id"))
        assertEquals("for_android", httpClient.lastGet?.query?.get("filter"))
    }

    @Test
    fun `related candidates are not truncated to the six visible shelf slots`() = runTest {
        val credentials = FakeCredentialsProvider().apply {
            pixivTokens = PixivAuthTokens("access", "refresh", Long.MAX_VALUE)
        }
        val http = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(200,
                "{\"illusts\":[" + (20..39).joinToString(",") { pixivIllustJson(it) } + "]}")
        }
        val adapter = PixivSourceAdapter(httpClient = http, credentialsProvider = credentials, minRequestIntervalMs = 0L)
        assertEquals(20, adapter.relatedPosts(PostId(SourceKey.PIXIV, "10"), 30).size)
    }

    @Test
    fun `search requires credentials`() = runTest {
        val adapter = PixivSourceAdapter(
            httpClient = FakeHttpClient(),
            credentialsProvider = FakeCredentialsProvider(),
        )

        val failure = runCatching { adapter.search(sampleQuery(), pageToken = null) }.exceptionOrNull()

        require(failure is SourceAdapterException)
        assertEquals(SourceFailureReason.AUTH_REQUIRED, failure.reason)
    }

    @Test
    fun `an authorization refusal refreshes once and retries once, and a second refusal is reported (ADR 0046)`() = runTest {
        class Attempt(val result: Result<Int>, val authorizations: List<String?>, val refreshes: Int, val credentials: FakeCredentialsProvider)

        suspend fun search(vararg statuses: Int): Attempt {
            val credentials = FakeCredentialsProvider().apply {
                pixivTokens = PixivAuthTokens(accessToken = "expired-access", refreshToken = "refresh-token", expiresAtEpochMs = Long.MAX_VALUE)
            }
            val authorizations = mutableListOf<String?>()
            var refreshes = 0
            val httpClient = object : SourceHttpClient {
                override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse {
                    authorizations += headers["Authorization"]
                    val status = statuses.getOrElse(authorizations.size - 1) { 200 }
                    return SourceHttpResponse(statusCode = status, body = if (status == 200) """{"illusts":[]}""" else "{}")
                }

                override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>): SourceHttpResponse {
                    refreshes += 1
                    assertEquals("refresh-token", form["refresh_token"])
                    return SourceHttpResponse(200, """{"access_token":"fresh-access","refresh_token":"fresh-refresh","expires_in":3600}""")
                }
            }
            val adapter = PixivSourceAdapter(httpClient = httpClient, credentialsProvider = credentials, minRequestIntervalMs = 0L)
            return Attempt(runCatching { adapter.search(sampleQuery(), pageToken = null).items.size }, authorizations, refreshes, credentials)
        }

        for (refusal in listOf(401, 403)) {
            val recovered = search(refusal, 200)
            assertEquals("$refusal", 0, recovered.result.getOrThrow())
            assertEquals("$refusal", listOf("Bearer expired-access", "Bearer fresh-access"), recovered.authorizations)
            assertEquals("$refusal", 1, recovered.refreshes)
            assertEquals("$refusal", "fresh-access", recovered.credentials.pixivTokens?.accessToken)

            val refusedTwice = search(refusal, refusal, 200, 200)
            assertTrue("$refusal", refusedTwice.result.exceptionOrNull() is SourceAdapterException)
            assertEquals("$refusal", listOf("Bearer expired-access", "Bearer fresh-access"), refusedTwice.authorizations)
            assertEquals("$refusal", 1, refusedTwice.refreshes)
        }
        val badRequest = search(400, 200)
        assertTrue(badRequest.result.exceptionOrNull() is SourceAdapterException)
        assertEquals(listOf("Bearer expired-access"), badRequest.authorizations)
        assertEquals(0, badRequest.refreshes)
    }

    @Test
    fun `a rate limit sent as 403 is a rate limit and leaves the login alone`() = runTest {
        val tokens = PixivAuthTokens(accessToken = "access", refreshToken = "refresh", expiresAtEpochMs = Long.MAX_VALUE)
        val credentials = FakeCredentialsProvider().apply { pixivTokens = tokens }
        val http = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(403, """{"error":{"user_message":"","message":"Rate Limit","reason":""}}""")
        }
        val adapter = PixivSourceAdapter(httpClient = http, credentialsProvider = credentials, minRequestIntervalMs = 0L)

        val failure = runCatching { adapter.search(sampleQuery(), pageToken = null) }.exceptionOrNull()

        assertEquals(SourceFailureReason.RATE_LIMITED, (failure as? SourceAdapterException)?.reason)
        assertEquals(null, http.lastPost)
        assertEquals(tokens, credentials.pixivTokens)
    }

    @Test
    fun `a failure of unknown reason says to try again and other failures keep their status`() = runTest {
        suspend fun failure(status: Int): Pair<SourceFailureReason, String?> {
            val adapter = PixivSourceAdapter(
                httpClient = FakeHttpClient().apply { nextGetResponse = SourceHttpResponse(statusCode = status, body = "{}") },
                credentialsProvider = FakeCredentialsProvider().apply {
                    pixivTokens = PixivAuthTokens(accessToken = "access", refreshToken = "refresh", expiresAtEpochMs = Long.MAX_VALUE)
                },
                minRequestIntervalMs = 0L,
            )
            val error = runCatching { adapter.search(sampleQuery(), pageToken = null) }.exceptionOrNull()
            require(error is SourceAdapterException)
            return error.reason to error.message
        }

        assertEquals(SourceFailureReason.UNKNOWN to "Temporary error. Try again.", failure(400))
        assertEquals(SourceFailureReason.UNKNOWN to "Pixiv request failed (404)", failure(404))
        assertEquals(SourceFailureReason.NETWORK to "Pixiv request failed (503)", failure(503))
    }

    @Test
    fun `search maps response and next offset`() = runTest {
        val credentials = FakeCredentialsProvider().apply {
            pixivTokens = PixivAuthTokens(
                accessToken = "access",
                refreshToken = "refresh",
                expiresAtEpochMs = Long.MAX_VALUE,
            )
        }
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """
                    {
                      "illusts": [
                        {
                          "id": 12345,
                          "width": 1000,
                          "height": 800,
                          "create_date": "2024-03-01T00:00:00+00:00",
                          "image_urls": {
                            "square_medium": "https://i.pximg.net/sq.jpg",
                            "large": "https://i.pximg.net/lg.jpg"
                          },
                          "tags": [{"name": "landscape"}],
                          "user": {"id": 77, "name": "artist"}
                        }
                      ],
                      "next_url": "https://app-api.pixiv.net/v1/search/illust?offset=30"
                    }
                """.trimIndent(),
            )
        }
        val adapter = PixivSourceAdapter(
            httpClient = httpClient,
            credentialsProvider = credentials,
        )

        val page = adapter.search(sampleQuery(), pageToken = null)

        assertEquals(1, page.items.size)
        assertEquals("30", page.nextPageToken)
        assertEquals(SourceKey.PIXIV, page.items.first().id.source)
        assertEquals("artist", page.items.first().creatorProfile?.displayName)
        assertEquals("https://www.pixiv.net/en/users/77", page.items.first().creatorProfile?.profileUrl)
        assertEquals("77", page.items.first().creatorProfile?.profileId)
        assertEquals("77", page.items.first().creatorProfile?.uploadsQuery)
        assertTrue(httpClient.lastGet?.headers?.containsKey("Authorization") == true)
    }

    @Test
    fun `search tolerates explicit nulls in optional pixiv fields`() = runTest {
        val credentials = FakeCredentialsProvider().apply {
            pixivTokens = PixivAuthTokens(
                accessToken = "access",
                refreshToken = "refresh",
                expiresAtEpochMs = Long.MAX_VALUE,
            )
        }
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """
                    {
                      "illusts": [
                        null,
                        {
                          "id": 12345,
                          "title": null,
                          "width": null,
                          "height": null,
                          "create_date": null,
                          "image_urls": {
                            "square_medium": null,
                            "medium": "https://i.pximg.net/medium.jpg",
                            "large": null
                          },
                          "meta_single_page": null,
                          "meta_pages": [null],
                          "tags": [null, {"name": "Hsin", "translated_name": null}],
                          "user": {"id": null, "name": null}
                        }
                      ],
                      "next_url": null
                    }
                """.trimIndent(),
            )
        }
        val adapter = PixivSourceAdapter(
            httpClient = httpClient,
            credentialsProvider = credentials,
        )

        val page = adapter.search(sampleQuery(), pageToken = null)

        assertEquals(1, page.items.size)
        assertEquals("12345", page.items.first().id.sourcePostId)
        assertEquals("https://i.pximg.net/medium.jpg", page.items.first().preview.url)
        assertEquals(listOf("Hsin"), page.items.first().canonicalTags)
        assertEquals(null, page.items.first().title)
        assertEquals(null, page.nextPageToken)
    }

    @Test
    fun `resolve ugoira sums metadata frame delays`() = runTest {
        val credentials = FakeCredentialsProvider().apply {
            pixivTokens = PixivAuthTokens(
                accessToken = "access",
                refreshToken = "refresh",
                expiresAtEpochMs = Long.MAX_VALUE,
            )
        }
        val httpClient = QueueHttpClient(
            SourceHttpResponse(
                statusCode = 200,
                body = """
                    {
                      "illust": {
                        "id": 12345,
                        "type": "ugoira",
                        "image_urls": {
                          "square_medium": "https://i.pximg.net/sq.jpg",
                          "large": "https://i.pximg.net/lg.jpg"
                        },
                        "meta_single_page": {
                          "original_image_url": "https://i.pximg.net/ugoira.zip"
                        },
                        "tags": [{"name": "animation"}],
                        "user": {"id": 77, "name": "artist"}
                      }
                    }
                """.trimIndent(),
            ),
            SourceHttpResponse(
                statusCode = 200,
                body = """
                    {
                      "ugoira_metadata": {
                        "frames": [
                          {"file": "000000.jpg", "delay": 80},
                          {"file": "000001.jpg", "delay": 120}
                        ]
                      }
                    }
                """.trimIndent(),
            ),
        )
        val adapter = PixivSourceAdapter(
            httpClient = httpClient,
            credentialsProvider = credentials,
        )

        val post = adapter.resolvePost(com.theoriacodex.domain.model.PostId(SourceKey.PIXIV, "12345"))

        assertEquals(200L, post?.durationMs)
        assertEquals("https://app-api.pixiv.net/v1/ugoira/metadata", httpClient.requests.last().url)
    }

    @Test
    fun `duration metadata reads ugoira frames and never asks about other posts`() = runTest {
        val credentials = FakeCredentialsProvider().apply {
            pixivTokens = PixivAuthTokens(
                accessToken = "access",
                refreshToken = "refresh",
                expiresAtEpochMs = Long.MAX_VALUE,
            )
        }
        val httpClient = QueueHttpClient(
            SourceHttpResponse(
                statusCode = 200,
                body = """{"ugoira_metadata":{"frames":[{"delay":80},{"delay":120}]}}""",
            ),
        )
        val adapter = PixivSourceAdapter(httpClient = httpClient, credentialsProvider = credentials)
        fun post(mime: String) = com.theoriacodex.domain.model.Post(
            id = com.theoriacodex.domain.model.PostId(SourceKey.PIXIV, "12345"),
            preview = com.theoriacodex.domain.model.ImageRef(url = "https://i.pximg.net/p.jpg", localPath = null, mime = null),
            full = com.theoriacodex.domain.model.ImageRef(url = "https://i.pximg.net/f", localPath = null, mime = mime),
            pageUrl = null,
            width = null,
            height = null,
            canonicalTags = emptyList(),
            rawTags = emptyList(),
            authorName = null,
            createdAtEpochMs = null,
        )

        assertEquals(
            com.theoriacodex.domain.adapter.DurationMetadataSourceResult.Unsupported,
            adapter.resolveDurationMetadata(post("image/gif")),
        )
        assertEquals(0, httpClient.requests.size)
        assertEquals(
            com.theoriacodex.domain.adapter.DurationMetadataSourceResult.Known(200L),
            adapter.resolveDurationMetadata(post(PIXIV_UGOIRA_MIME)),
        )
        assertEquals("https://app-api.pixiv.net/v1/ugoira/metadata", httpClient.requests.single().url)
    }



    @Test
    fun `creator search uses user illustrations endpoint and preserves pagination (ADR 0046)`() = runTest {
        val credentials = FakeCredentialsProvider().apply {
            pixivTokens = PixivAuthTokens(
                accessToken = "access",
                refreshToken = "refresh",
                expiresAtEpochMs = Long.MAX_VALUE,
            )
        }
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """
                    {
                      "illusts": [
                        {
                          "id": 999,
                          "image_urls": {
                            "square_medium": "https://i.pximg.net/sq.jpg",
                            "large": "https://i.pximg.net/lg.jpg"
                          },
                          "user": {"id": 201823, "name": "creator_name"},
                          "tags": [{"name": "portrait"}]
                        }
                      ],
                      "next_url": "https://app-api.pixiv.net/v1/user/illusts?offset=30"
                    }
                """.trimIndent(),
            )
        }
        val adapter = PixivSourceAdapter(
            httpClient = httpClient,
            credentialsProvider = credentials,
        )

        val page = adapter.searchCreatorPosts(
            creator = CreatorProfile(
                source = SourceKey.PIXIV,
                displayName = "creator_name",
                profileId = "201823",
                profileUrl = "https://www.pixiv.net/en/users/201823",
                uploadsQuery = "201823",
            ),
            pageToken = "60",
        )

        assertEquals("https://app-api.pixiv.net/v1/user/illusts", httpClient.lastGet?.url)
        assertEquals("201823", httpClient.lastGet?.query?.get("user_id"))
        assertEquals("60", httpClient.lastGet?.query?.get("offset"))
        assertEquals("30", page.nextPageToken)
        assertEquals("999", page.items.first().id.sourcePostId)
    }

    @Test
    fun `search maps single page pixiv progressive urls`() = runTest {
        val credentials = FakeCredentialsProvider().apply {
            pixivTokens = PixivAuthTokens(
                accessToken = "access",
                refreshToken = "refresh",
                expiresAtEpochMs = Long.MAX_VALUE,
            )
        }
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = """
                    {
                      "illusts": [
                        {
                          "id": 12345,
                          "image_urls": {
                            "square_medium": "https://i.pximg.net/square.jpg",
                            "medium": "https://i.pximg.net/medium.jpg",
                            "large": "https://i.pximg.net/large.jpg"
                          },
                          "meta_single_page": {
                            "original_image_url": "https://i.pximg.net/original.jpg"
                          },
                          "tags": [{"name": "landscape"}],
                          "user": {"id": 77, "name": "artist"}
                        }
                      ]
                    }
                """.trimIndent(),
            )
        }
        val adapter = PixivSourceAdapter(
            httpClient = httpClient,
            credentialsProvider = credentials,
        )

        val post = adapter.search(sampleQuery(), pageToken = null).items.first()
        val media = post.media.first()

        assertEquals("https://i.pximg.net/medium.jpg", post.preview.url)
        assertEquals("https://i.pximg.net/original.jpg", post.full?.url)
        assertEquals(
            listOf(
                "https://i.pximg.net/medium.jpg",
                "https://i.pximg.net/large.jpg",
            ),
            media.progressiveUrls,
        )
    }

    @Test
    fun `search maps multipage pixiv progressive urls per page`() = runTest {
        val credentials = FakeCredentialsProvider().apply {
            pixivTokens = PixivAuthTokens(
                accessToken = "access",
                refreshToken = "refresh",
                expiresAtEpochMs = Long.MAX_VALUE,
            )
        }
        val httpClient = FakeHttpClient().apply {
            nextGetResponse = SourceHttpResponse(
                statusCode = 200,
                body = multipageIllustResponse(),
            )
        }
        val adapter = PixivSourceAdapter(
            httpClient = httpClient,
            credentialsProvider = credentials,
        )

        val post = adapter.search(sampleQuery(), pageToken = null).items.first()

        assertEquals(2, post.media.size)
        assertEquals("https://i.pximg.net/page1_original.jpg", post.media[0].url)
        assertEquals(
            listOf(
                "https://i.pximg.net/page1_medium.jpg",
                "https://i.pximg.net/page1_large.jpg",
            ),
            post.media[0].progressiveUrls,
        )
        assertEquals("https://i.pximg.net/page2_original.jpg", post.media[1].url)
        assertEquals(
            listOf(
                "https://i.pximg.net/page2_medium.jpg",
                "https://i.pximg.net/page2_large.jpg",
            ),
            post.media[1].progressiveUrls,
        )
    }

    private fun multipageIllustResponse(): String = """
        {
          "illusts": [
            {
              "id": 67890,
              "image_urls": {
                "square_medium": "https://i.pximg.net/cover_square.jpg",
                "medium": "https://i.pximg.net/cover_medium.jpg",
                "large": "https://i.pximg.net/cover_large.jpg"
              },
              "meta_pages": [
                {
                  "image_urls": {
                    "medium": "https://i.pximg.net/page1_medium.jpg",
                    "large": "https://i.pximg.net/page1_large.jpg",
                    "original": "https://i.pximg.net/page1_original.jpg"
                  }
                },
                {
                  "image_urls": {
                    "medium": "https://i.pximg.net/page2_medium.jpg",
                    "large": "https://i.pximg.net/page2_large.jpg",
                    "original": "https://i.pximg.net/page2_original.jpg"
                  }
                }
              ],
              "tags": [{"name": "landscape"}],
              "user": {"id": 77, "name": "artist"}
            }
          ]
        }
    """.trimIndent()

    private fun sampleQuery(): Query {
        return Query(
            mode = QueryMode.Source(SourceKey.PIXIV),
            includeTags = listOf("landscape"),
            excludeTags = listOf("nsfw"),
            sort = SortMode.NEWEST,
            dateRange = null,
        )
    }

    private fun pixivIllustJson(id: Int): String = """
        {
          "id": $id,
          "image_urls": {
            "medium": "https://i.pximg.net/$id-medium.jpg",
            "large": "https://i.pximg.net/$id-large.jpg"
          },
          "meta_single_page": {
            "original_image_url": "https://i.pximg.net/$id-original.jpg"
          },
          "tags": [{"name": "landscape"}],
          "user": {"id": 77, "name": "artist"}
        }
    """.trimIndent()
}

internal class QueueHttpClient(
    vararg responses: SourceHttpResponse,
) : SourceHttpClient {
    private val queue = ArrayDeque(responses.toList())
    val requests = mutableListOf<RecordedPixivRequest>()

    override suspend fun get(
        url: String,
        query: Map<String, String>,
        headers: Map<String, String>,
    ): SourceHttpResponse {
        requests += RecordedPixivRequest(url = url, query = query)
        return queue.removeFirst()
    }

    override suspend fun postForm(
        url: String,
        form: Map<String, String>,
        headers: Map<String, String>,
    ): SourceHttpResponse {
        error("unused")
    }
}

internal data class RecordedPixivRequest(
    val url: String,
    val query: Map<String, String>,
)
