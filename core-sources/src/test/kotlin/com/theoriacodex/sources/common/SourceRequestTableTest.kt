package com.theoriacodex.sources.common

import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.sources.credentials.PixivAuthTokens
import com.theoriacodex.sources.credentials.UserApiKey
import com.theoriacodex.sources.danbooru.DanbooruSite
import com.theoriacodex.sources.danbooru.DanbooruSourceAdapter
import com.theoriacodex.sources.gelbooru.GelbooruSite
import com.theoriacodex.sources.gelbooru.GelbooruSourceAdapter
import com.theoriacodex.sources.http.HostOutageKind
import com.theoriacodex.sources.http.HostUnavailableException
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import com.theoriacodex.sources.iwara.IwaraSourceAdapter
import com.theoriacodex.sources.nhentai.NhentaiSourceAdapter
import com.theoriacodex.sources.pixiv.PixivSourceAdapter
import com.theoriacodex.sources.rule34.KvsVideoSite
import com.theoriacodex.sources.rule34.KvsVideoSourceAdapter
import com.theoriacodex.sources.rule34.Rule34PahealSourceAdapter
import com.theoriacodex.sources.testing.FakeCredentialsProvider
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class SourceRequestTableTest {
    @Test
    fun `each source asks the same addresses and names each failure the same way`() = runBlocking {
        val rows = SOURCES.flatMap { (name, build) ->
            CASES.map { (label, answer) ->
                val client = ScriptedClient(answer)
                val outcome = try {
                    build(client).resolvePost(PostId(client.sourceKey(name), "42"))
                    "ok"
                } catch (error: SourceAdapterException) {
                    "${error.reason} \"${error.message}\""
                }
                "$name $label -> $outcome via ${client.asked.joinToString(" , ")}"
            }
        }
        assertEquals(EXPECTED.trim(), rows.joinToString("\n"))
    }

    private class ScriptedClient(private val answer: (Int) -> SourceHttpResponse) : SourceHttpClient {
        val asked = mutableListOf<String>()

        fun sourceKey(name: String) = SOURCES_KEYS.getValue(name)

        override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse {
            asked += "GET $url $query ${headers.keys.sorted()}"
            return answer(asked.size)
        }

        override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>): SourceHttpResponse {
            asked += "POST $url ${form.keys.sorted()} ${headers.keys.sorted()}"
            return answer(asked.size)
        }

        override suspend fun postJson(url: String, body: String, headers: Map<String, String>): SourceHttpResponse {
            asked += "POSTJSON $url ${headers.keys.sorted()}"
            return answer(asked.size)
        }
    }

    private companion object {
        fun status(code: Int): (Int) -> SourceHttpResponse = { SourceHttpResponse(code, "") }

        fun hold(kind: HostOutageKind): (Int) -> SourceHttpResponse = { throw HostUnavailableException("example.test", kind) }

        val CASES: List<Pair<String, (Int) -> SourceHttpResponse>> = listOf(
            "400" to status(400),
            "401" to status(401),
            "403" to status(403),
            "404" to status(404),
            "429" to status(429),
            "500" to status(500),
            "503" to status(503),
            "rate-hold" to hold(HostOutageKind.RATE_LIMITED),
            "maintenance" to hold(HostOutageKind.MAINTENANCE),
            "challenge" to hold(HostOutageKind.CHALLENGE),
            "challenge-then-404" to { call -> if (call == 1) throw HostUnavailableException("example.test", HostOutageKind.CHALLENGE) else SourceHttpResponse(404, "") },
            "reset" to { throw IOException("reset") },
        )

        val SOURCES_KEYS = mapOf(
            "pixiv" to com.theoriacodex.domain.model.SourceKey.PIXIV,
            "iwara" to com.theoriacodex.domain.model.SourceKey.IWARA,
            "nhentai" to com.theoriacodex.domain.model.SourceKey.NHENTAI,
            "danbooru" to com.theoriacodex.domain.model.SourceKey.DANBOORU,
            "gelbooru" to com.theoriacodex.domain.model.SourceKey.GELBOORU,
            "paheal" to com.theoriacodex.domain.model.SourceKey.RULE34PAHEAL,
            "kvs" to com.theoriacodex.domain.model.SourceKey.RULE34GEN,
        )

        val SOURCES: List<Pair<String, (SourceHttpClient) -> SourceAdapter>> = listOf(
            "pixiv" to { client ->
                PixivSourceAdapter(
                    httpClient = client,
                    credentialsProvider = FakeCredentialsProvider().apply { pixivTokens = PixivAuthTokens("access", "refresh", Long.MAX_VALUE) },
                    minRequestIntervalMs = 0L,
                )
            },
            "iwara" to { client -> IwaraSourceAdapter(client) },
            "nhentai" to { client -> NhentaiSourceAdapter(client, minRequestIntervalMs = 0L, callContext = EmptyCoroutineContext) },
            "danbooru" to { client -> DanbooruSourceAdapter(DanbooruSite.DANBOORU, client) },
            "gelbooru" to { client -> GelbooruSourceAdapter(GelbooruSite.GELBOORU, client, { UserApiKey("user", "key") }) },
            "paheal" to { client -> Rule34PahealSourceAdapter(httpClient = client) },
            "kvs" to { client -> KvsVideoSourceAdapter(KvsVideoSite.RULE34GEN, client, callContext = EmptyCoroutineContext) },
        )

        const val EXPECTED = """
pixiv 400 -> UNKNOWN "Temporary error. Try again." via GET https://app-api.pixiv.net/v1/illust/detail {illust_id=42} [Accept-Language, Authorization]
pixiv 401 -> AUTH_EXPIRED "Pixiv token refresh failed (401)" via GET https://app-api.pixiv.net/v1/illust/detail {illust_id=42} [Accept-Language, Authorization] , POST https://oauth.secure.pixiv.net/auth/token [client_id, client_secret, grant_type, refresh_token] []
pixiv 403 -> AUTH_EXPIRED "Pixiv token refresh failed (403)" via GET https://app-api.pixiv.net/v1/illust/detail {illust_id=42} [Accept-Language, Authorization] , POST https://oauth.secure.pixiv.net/auth/token [client_id, client_secret, grant_type, refresh_token] []
pixiv 404 -> UNKNOWN "Temporary error. Try again." via GET https://app-api.pixiv.net/v1/illust/detail {illust_id=42} [Accept-Language, Authorization]
pixiv 429 -> RATE_LIMITED "Pixiv request failed (429)" via GET https://app-api.pixiv.net/v1/illust/detail {illust_id=42} [Accept-Language, Authorization]
pixiv 500 -> NETWORK "Pixiv request failed (500)" via GET https://app-api.pixiv.net/v1/illust/detail {illust_id=42} [Accept-Language, Authorization]
pixiv 503 -> NETWORK "Pixiv request failed (503)" via GET https://app-api.pixiv.net/v1/illust/detail {illust_id=42} [Accept-Language, Authorization]
pixiv rate-hold -> RATE_LIMITED "Too many requests. Try again later." via GET https://app-api.pixiv.net/v1/illust/detail {illust_id=42} [Accept-Language, Authorization]
pixiv maintenance -> NETWORK "Down for maintenance. Try again later." via GET https://app-api.pixiv.net/v1/illust/detail {illust_id=42} [Accept-Language, Authorization]
pixiv challenge -> NETWORK "Needs browser verification." via GET https://app-api.pixiv.net/v1/illust/detail {illust_id=42} [Accept-Language, Authorization]
pixiv challenge-then-404 -> NETWORK "Needs browser verification." via GET https://app-api.pixiv.net/v1/illust/detail {illust_id=42} [Accept-Language, Authorization]
pixiv reset -> NETWORK "Pixiv network request failed" via GET https://app-api.pixiv.net/v1/illust/detail {illust_id=42} [Accept-Language, Authorization]
iwara 400 -> UNKNOWN "Iwara request failed (400)" via GET https://api.iwara.tv/video/42 {} [Accept, Referer, User-Agent]
iwara 401 -> AUTH_REQUIRED "Iwara request failed (401)" via GET https://api.iwara.tv/video/42 {} [Accept, Referer, User-Agent]
iwara 403 -> AUTH_REQUIRED "Iwara request failed (403)" via GET https://api.iwara.tv/video/42 {} [Accept, Referer, User-Agent]
iwara 404 -> ok via GET https://api.iwara.tv/video/42 {} [Accept, Referer, User-Agent]
iwara 429 -> RATE_LIMITED "Iwara request failed (429)" via GET https://api.iwara.tv/video/42 {} [Accept, Referer, User-Agent]
iwara 500 -> NETWORK "Iwara request failed (500)" via GET https://api.iwara.tv/video/42 {} [Accept, Referer, User-Agent]
iwara 503 -> NETWORK "Iwara request failed (503)" via GET https://api.iwara.tv/video/42 {} [Accept, Referer, User-Agent]
iwara rate-hold -> RATE_LIMITED "Too many requests. Try again later." via GET https://api.iwara.tv/video/42 {} [Accept, Referer, User-Agent]
iwara maintenance -> NETWORK "Down for maintenance. Try again later." via GET https://api.iwara.tv/video/42 {} [Accept, Referer, User-Agent]
iwara challenge -> NETWORK "Needs browser verification." via GET https://api.iwara.tv/video/42 {} [Accept, Referer, User-Agent] , GET https://r.jina.ai/http://https://api.iwara.tv/video/42 {} [Accept, User-Agent]
iwara challenge-then-404 -> PARSE "Iwara mirror returned non-JSON content" via GET https://api.iwara.tv/video/42 {} [Accept, Referer, User-Agent] , GET https://r.jina.ai/http://https://api.iwara.tv/video/42 {} [Accept, User-Agent]
iwara reset -> NETWORK "Iwara request failed" via GET https://api.iwara.tv/video/42 {} [Accept, Referer, User-Agent]
nhentai 400 -> UNKNOWN "NHentai request failed (400)" via GET https://nhentai.net/api/v2/galleries/42 {} [Accept, Referer, User-Agent]
nhentai 401 -> UNKNOWN "NHentai request failed (401)" via GET https://nhentai.net/api/v2/galleries/42 {} [Accept, Referer, User-Agent]
nhentai 403 -> UNKNOWN "NHentai request failed (403)" via GET https://nhentai.net/api/v2/galleries/42 {} [Accept, Referer, User-Agent]
nhentai 404 -> ok via GET https://nhentai.net/api/v2/galleries/42 {} [Accept, Referer, User-Agent]
nhentai 429 -> RATE_LIMITED "NHentai request failed (429)" via GET https://nhentai.net/api/v2/galleries/42 {} [Accept, Referer, User-Agent]
nhentai 500 -> NETWORK "NHentai request failed (500)" via GET https://nhentai.net/api/v2/galleries/42 {} [Accept, Referer, User-Agent]
nhentai 503 -> NETWORK "NHentai request failed (503)" via GET https://nhentai.net/api/v2/galleries/42 {} [Accept, Referer, User-Agent]
nhentai rate-hold -> RATE_LIMITED "Too many requests. Try again later." via GET https://nhentai.net/api/v2/galleries/42 {} [Accept, Referer, User-Agent]
nhentai maintenance -> NETWORK "Down for maintenance. Try again later." via GET https://nhentai.net/api/v2/galleries/42 {} [Accept, Referer, User-Agent]
nhentai challenge -> NETWORK "Needs browser verification." via GET https://nhentai.net/api/v2/galleries/42 {} [Accept, Referer, User-Agent] , GET https://r.jina.ai/http://nhentai.net/g/42/1/ {} [Accept, User-Agent]
nhentai challenge-then-404 -> UNKNOWN "NHentai mirror request failed (404)" via GET https://nhentai.net/api/v2/galleries/42 {} [Accept, Referer, User-Agent] , GET https://r.jina.ai/http://nhentai.net/g/42/1/ {} [Accept, User-Agent]
nhentai reset -> NETWORK "NHentai request failed" via GET https://nhentai.net/api/v2/galleries/42 {} [Accept, Referer, User-Agent]
danbooru 400 -> UNKNOWN "Danbooru request failed (400)" via GET https://danbooru.donmai.us/posts/42.json {} [User-Agent]
danbooru 401 -> AUTH_REQUIRED "Danbooru request failed (401)" via GET https://danbooru.donmai.us/posts/42.json {} [User-Agent]
danbooru 403 -> AUTH_REQUIRED "Danbooru request failed (403)" via GET https://danbooru.donmai.us/posts/42.json {} [User-Agent]
danbooru 404 -> UNKNOWN "Danbooru request failed (404)" via GET https://danbooru.donmai.us/posts/42.json {} [User-Agent]
danbooru 429 -> RATE_LIMITED "Danbooru request failed (429)" via GET https://danbooru.donmai.us/posts/42.json {} [User-Agent]
danbooru 500 -> NETWORK "Danbooru request failed (500)" via GET https://danbooru.donmai.us/posts/42.json {} [User-Agent]
danbooru 503 -> NETWORK "Danbooru request failed (503)" via GET https://danbooru.donmai.us/posts/42.json {} [User-Agent]
danbooru rate-hold -> RATE_LIMITED "Too many requests. Try again later." via GET https://danbooru.donmai.us/posts/42.json {} [User-Agent]
danbooru maintenance -> NETWORK "Down for maintenance. Try again later." via GET https://danbooru.donmai.us/posts/42.json {} [User-Agent]
danbooru challenge -> NETWORK "Needs browser verification." via GET https://danbooru.donmai.us/posts/42.json {} [User-Agent]
danbooru challenge-then-404 -> NETWORK "Needs browser verification." via GET https://danbooru.donmai.us/posts/42.json {} [User-Agent]
danbooru reset -> NETWORK "Danbooru request failed" via GET https://danbooru.donmai.us/posts/42.json {} [User-Agent]
gelbooru 400 -> UNKNOWN "Gelbooru request failed (400)" via GET https://gelbooru.com/index.php {page=dapi, json=1, s=post, q=index, id=42, limit=1, user_id=user, api_key=key} []
gelbooru 401 -> AUTH_REQUIRED "Gelbooru request failed (401)" via GET https://gelbooru.com/index.php {page=dapi, json=1, s=post, q=index, id=42, limit=1, user_id=user, api_key=key} []
gelbooru 403 -> AUTH_REQUIRED "Gelbooru request failed (403)" via GET https://gelbooru.com/index.php {page=dapi, json=1, s=post, q=index, id=42, limit=1, user_id=user, api_key=key} []
gelbooru 404 -> UNKNOWN "Gelbooru request failed (404)" via GET https://gelbooru.com/index.php {page=dapi, json=1, s=post, q=index, id=42, limit=1, user_id=user, api_key=key} []
gelbooru 429 -> RATE_LIMITED "Gelbooru request failed (429)" via GET https://gelbooru.com/index.php {page=dapi, json=1, s=post, q=index, id=42, limit=1, user_id=user, api_key=key} []
gelbooru 500 -> NETWORK "Gelbooru request failed (500)" via GET https://gelbooru.com/index.php {page=dapi, json=1, s=post, q=index, id=42, limit=1, user_id=user, api_key=key} []
gelbooru 503 -> NETWORK "Gelbooru request failed (503)" via GET https://gelbooru.com/index.php {page=dapi, json=1, s=post, q=index, id=42, limit=1, user_id=user, api_key=key} []
gelbooru rate-hold -> RATE_LIMITED "Too many requests. Try again later." via GET https://gelbooru.com/index.php {page=dapi, json=1, s=post, q=index, id=42, limit=1, user_id=user, api_key=key} []
gelbooru maintenance -> NETWORK "Down for maintenance. Try again later." via GET https://gelbooru.com/index.php {page=dapi, json=1, s=post, q=index, id=42, limit=1, user_id=user, api_key=key} []
gelbooru challenge -> NETWORK "Needs browser verification." via GET https://gelbooru.com/index.php {page=dapi, json=1, s=post, q=index, id=42, limit=1, user_id=user, api_key=key} []
gelbooru challenge-then-404 -> NETWORK "Needs browser verification." via GET https://gelbooru.com/index.php {page=dapi, json=1, s=post, q=index, id=42, limit=1, user_id=user, api_key=key} []
gelbooru reset -> NETWORK "Gelbooru request failed" via GET https://gelbooru.com/index.php {page=dapi, json=1, s=post, q=index, id=42, limit=1, user_id=user, api_key=key} []
paheal 400 -> UNKNOWN "rule34.paheal.net request failed (400)" via GET https://rule34.paheal.net/post/view/42 {} [Referer, User-Agent]
paheal 401 -> AUTH_REQUIRED "rule34.paheal.net request failed (401)" via GET https://rule34.paheal.net/post/view/42 {} [Referer, User-Agent]
paheal 403 -> AUTH_REQUIRED "rule34.paheal.net request failed (403)" via GET https://rule34.paheal.net/post/view/42 {} [Referer, User-Agent]
paheal 404 -> ok via GET https://rule34.paheal.net/post/view/42 {} [Referer, User-Agent]
paheal 429 -> RATE_LIMITED "rule34.paheal.net request failed (429)" via GET https://rule34.paheal.net/post/view/42 {} [Referer, User-Agent]
paheal 500 -> NETWORK "rule34.paheal.net request failed (500)" via GET https://rule34.paheal.net/post/view/42 {} [Referer, User-Agent]
paheal 503 -> NETWORK "rule34.paheal.net request failed (503)" via GET https://rule34.paheal.net/post/view/42 {} [Referer, User-Agent]
paheal rate-hold -> RATE_LIMITED "Too many requests. Try again later." via GET https://rule34.paheal.net/post/view/42 {} [Referer, User-Agent]
paheal maintenance -> NETWORK "Down for maintenance. Try again later." via GET https://rule34.paheal.net/post/view/42 {} [Referer, User-Agent]
paheal challenge -> NETWORK "Needs browser verification." via GET https://rule34.paheal.net/post/view/42 {} [Referer, User-Agent]
paheal challenge-then-404 -> NETWORK "Needs browser verification." via GET https://rule34.paheal.net/post/view/42 {} [Referer, User-Agent]
paheal reset -> NETWORK "rule34.paheal.net request failed" via GET https://rule34.paheal.net/post/view/42 {} [Referer, User-Agent]
kvs 400 -> UNKNOWN "https://rule34gen.com request failed (400)" via GET https://rule34gen.com/video/42/x/ {} [Referer, User-Agent]
kvs 401 -> AUTH_REQUIRED "https://rule34gen.com request failed (401)" via GET https://rule34gen.com/video/42/x/ {} [Referer, User-Agent]
kvs 403 -> AUTH_REQUIRED "https://rule34gen.com request failed (403)" via GET https://rule34gen.com/video/42/x/ {} [Referer, User-Agent]
kvs 404 -> ok via GET https://rule34gen.com/video/42/x/ {} [Referer, User-Agent]
kvs 429 -> RATE_LIMITED "https://rule34gen.com request failed (429)" via GET https://rule34gen.com/video/42/x/ {} [Referer, User-Agent]
kvs 500 -> NETWORK "https://rule34gen.com request failed (500)" via GET https://rule34gen.com/video/42/x/ {} [Referer, User-Agent]
kvs 503 -> NETWORK "https://rule34gen.com request failed (503)" via GET https://rule34gen.com/video/42/x/ {} [Referer, User-Agent]
kvs rate-hold -> RATE_LIMITED "Too many requests. Try again later." via GET https://rule34gen.com/video/42/x/ {} [Referer, User-Agent]
kvs maintenance -> NETWORK "Down for maintenance. Try again later." via GET https://rule34gen.com/video/42/x/ {} [Referer, User-Agent]
kvs challenge -> NETWORK "Needs browser verification." via GET https://rule34gen.com/video/42/x/ {} [Referer, User-Agent]
kvs challenge-then-404 -> NETWORK "Needs browser verification." via GET https://rule34gen.com/video/42/x/ {} [Referer, User-Agent]
kvs reset -> NETWORK "https://rule34gen.com request failed" via GET https://rule34gen.com/video/42/x/ {} [Referer, User-Agent]
"""
    }
}
