package com.theoriacodex.sources.pixiv

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.sources.common.classifyHttpFailure
import com.theoriacodex.sources.common.isSuccessful
import com.theoriacodex.sources.common.longValue
import com.theoriacodex.sources.common.parseJsonObject
import com.theoriacodex.sources.common.parseJsonOrNull
import com.theoriacodex.sources.common.sourceCall
import com.theoriacodex.sources.common.sourceRequest
import com.theoriacodex.sources.credentials.PixivAuthTokens
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class PixivAuthApi(
    private val httpClient: SourceHttpClient,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    fun buildAuthorizationUrl(
        codeChallenge: String,
        state: String? = null,
        redirectUri: String? = null,
    ): String {
        val query = linkedMapOf(
            "code_challenge" to codeChallenge,
            "code_challenge_method" to "S256",
            "client" to "pixiv-android",
        )
        if (!state.isNullOrBlank()) {
            query["state"] = state
        }
        if (!redirectUri.isNullOrBlank()) {
            query["redirect_uri"] = redirectUri
        }
        return buildUrl(AUTHORIZE_URL, query)
    }

    suspend fun exchangeAuthorizationCode(
        code: String,
        codeVerifier: String,
        redirectUri: String,
    ): PixivAuthTokens = sourceCall {
        requestTokens(
            step = "exchange",
            grant = mapOf(
                "grant_type" to "authorization_code",
                "code" to code,
                "code_verifier" to codeVerifier,
                "redirect_uri" to redirectUri,
            ),
        )
    }

    internal suspend fun refresh(refreshToken: String): PixivAuthTokens = sourceCall {
        requestTokens(step = "refresh", grant = mapOf("grant_type" to "refresh_token", "refresh_token" to refreshToken))
    }

    private suspend fun requestTokens(step: String, grant: Map<String, String>): PixivAuthTokens {
        val response = sourceRequest("Pixiv token $step") {
            httpClient.postForm(
                url = TOKEN_URL,
                form = mapOf("client_id" to PIXIV_CLIENT_ID, "client_secret" to PIXIV_CLIENT_SECRET) + grant,
            )
        }
        if (!response.isSuccessful()) {
            throw SourceAdapterException(
                reason = response.tokenFailure(),
                message = "Pixiv token $step failed (${response.statusCode})",
            )
        }
        return parseTokenResponse(response.body)
    }

    private fun parseTokenResponse(body: String): PixivAuthTokens {
        val root = parseJsonObject(body, "Pixiv token response")

        val accessToken = root.tokenValue("access_token")
        val refreshToken = root.tokenValue("refresh_token")
        val expiresIn = root.longValue("expires_in")

        if (accessToken == null || refreshToken == null || expiresIn == null) {
            throw SourceAdapterException(
                reason = SourceFailureReason.PARSE,
                message = "Pixiv token response missing required fields",
            )
        }

        return PixivAuthTokens(
            accessToken = accessToken,
            refreshToken = refreshToken,
            expiresAtEpochMs = clock() + (expiresIn * 1000L),
        )
    }
}

private fun SourceHttpResponse.tokenFailure(): SourceFailureReason = when {
    statusCode in 400..499 && (parseJsonOrNull(body) as? JsonObject)?.tokenValue("error") == REFUSED_GRANT -> SourceFailureReason.AUTH_EXPIRED
    else -> classifyHttpFailure(
        statusCode = statusCode,
        badRequestReason = SourceFailureReason.BLOCKED,
        unauthorizedReason = SourceFailureReason.BLOCKED,
        forbiddenReason = SourceFailureReason.BLOCKED,
    )
}

private fun JsonObject.tokenValue(name: String): String? =
    (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(String::isNotBlank)

private fun buildUrl(base: String, query: Map<String, String>): String {
    if (query.isEmpty()) return base
    val separator = if ("?" in base) "&" else "?"
    return base + separator + query.entries.joinToString("&") { (key, value) ->
        "${key.urlEncode()}=${value.urlEncode()}"
    }
}

private fun String.urlEncode(): String {
    return java.net.URLEncoder.encode(this, Charsets.UTF_8.name())
}

const val PIXIV_CLIENT_ID: String = "MOBrBDS8blbauoSck0ZfDbtuzpyT"
const val PIXIV_CLIENT_SECRET: String = "lsACyCD94FhDUtGTXi3QzcFE2uU1hqtDaKeqrdwj"
const val DEFAULT_PIXIV_REDIRECT_URI: String = "https://app-api.pixiv.net/web/v1/users/auth/pixiv/callback"
private const val AUTHORIZE_URL: String = "https://app-api.pixiv.net/web/v1/login"
private const val REFUSED_GRANT: String = "invalid_grant"
private const val TOKEN_URL: String = "https://oauth.secure.pixiv.net/auth/token"
