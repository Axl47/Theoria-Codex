package com.theoriacodex.sources.custom

import com.theoriacodex.domain.source.ProbeFailure
import com.theoriacodex.sources.common.asBooleanOrNull
import com.theoriacodex.sources.common.asIntOrNull
import com.theoriacodex.sources.common.optionalJsonObject
import com.theoriacodex.sources.common.parseJsonOrNull
import com.theoriacodex.sources.common.stringValue
import com.theoriacodex.sources.gelbooru.looksLikeGelbooruAuthFailure
import com.theoriacodex.sources.http.HostOutageKind
import com.theoriacodex.sources.http.HostUnavailableException
import com.theoriacodex.sources.http.SourceHttpResponse
import com.theoriacodex.sources.http.header
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun SourceHttpResponse.isDanbooruCounts(): Boolean =
    statusCode == HTTP_OK && jsonObjectBody()?.optionalJsonObject("counts")?.containsKey("posts") == true

internal fun SourceHttpResponse.isDanbooruAuthRefusal(): Boolean {
    if (statusCode != HTTP_UNAUTHORIZED && statusCode != HTTP_FORBIDDEN) return false
    val envelope = jsonObjectBody() ?: return false
    return envelope.unquoted("success").asBooleanOrNull() == false && envelope.stringValue("error") != null
}

internal fun SourceHttpResponse.danbooruTagQueryLimit(): Int? =
    takeIf { statusCode == HTTP_OK }?.jsonObjectBody()?.unquoted("tag_query_limit").asIntOrNull()?.takeIf { it > 0 }

internal fun SourceHttpResponse.isGelbooruPostsEnvelope(): Boolean =
    statusCode == HTTP_OK && GELBOORU_POSTS_ENVELOPE.containsMatchIn(body.take(ENVELOPE_SCAN_CHARS))

internal fun SourceHttpResponse.isGelbooruAuthRefusal(): Boolean = when {
    statusCode == HTTP_UNAUTHORIZED && body.isBlank() -> headers.header("WWW-Authenticate") == null
    statusCode !in GELBOORU_AUTH_STATUSES || looksLikeHtml() -> false
    else -> looksLikeGelbooruAuthFailure(body)
}

internal fun SourceHttpResponse.isMoebooruPostList(): Boolean {
    if (statusCode != HTTP_OK) return false
    val first = (jsonBody() as? JsonArray)?.firstOrNull() as? JsonObject ?: return false
    return "md5" in first && "file_url" in first
}

internal fun SourceHttpResponse.isVerificationChallenge(): Boolean {
    if (!looksLikeHtml()) return false
    val scan = body.take(CHALLENGE_SCAN_CHARS).lowercase()
    return "challenge" in scan && VERIFICATION_CHALLENGE_CORROBORATION.any { it in scan }
}

internal fun SourceHttpResponse.unclaimed(): FamilyProbe = when {
    isVerificationChallenge() -> FamilyProbe.Failed(ProbeFailure.BLOCKED)
    (statusCode == HTTP_FORBIDDEN || statusCode == HTTP_UNAVAILABLE) && looksLikeHtml() ->
        FamilyProbe.Failed(ProbeFailure.BLOCKED)
    statusCode >= HTTP_SERVER_ERROR || statusCode == HTTP_TOO_MANY_REQUESTS -> FamilyProbe.Failed(ProbeFailure.HTTP_ERROR)
    else -> FamilyProbe.NoMatch
}

internal fun probeFailureOf(error: IOException): ProbeFailure = when (error) {
    is CustomSiteRedirectException -> error.failure
    is HostUnavailableException -> if (error.kind == HostOutageKind.RATE_LIMITED) ProbeFailure.RATE_LIMITED else ProbeFailure.HTTP_ERROR
    is UnknownHostException -> ProbeFailure.DNS
    is SSLException -> ProbeFailure.TLS
    is SocketTimeoutException -> ProbeFailure.TIMEOUT
    else -> ProbeFailure.HTTP_ERROR
}

private fun SourceHttpResponse.jsonBody(): JsonElement? = body.takeIf(String::isNotBlank)?.let(::parseJsonOrNull)

private fun SourceHttpResponse.jsonObjectBody(): JsonObject? = jsonBody() as? JsonObject

private fun JsonObject.unquoted(name: String): JsonPrimitive? = (get(name) as? JsonPrimitive)?.takeUnless { it.isString }

private fun SourceHttpResponse.looksLikeHtml(): Boolean {
    val start = body.trimStart().take(HTML_SNIFF_CHARS).lowercase()
    return start.startsWith("<!doctype html") || start.startsWith("<html")
}

private const val CHALLENGE_SCAN_CHARS = 8192
private val VERIFICATION_CHALLENGE_CORROBORATION = listOf(
    "not a robot",
    "challenge-platform",
    "x-verification-challenge",
    "ddos",
    "just a moment",
    "checking your browser",
    "enable javascript",
    "javascript is disabled",
)

private const val HTTP_OK = 200
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_FORBIDDEN = 403
private const val HTTP_TOO_MANY_REQUESTS = 429
private const val HTTP_SERVER_ERROR = 500
private const val HTTP_UNAVAILABLE = 503
private const val ENVELOPE_SCAN_CHARS = 512
private const val HTML_SNIFF_CHARS = 32
private val GELBOORU_AUTH_STATUSES = setOf(HTTP_OK, HTTP_UNAUTHORIZED, HTTP_FORBIDDEN)
private val GELBOORU_POSTS_ENVELOPE = Regex("""^\s*(<\?xml[^>]*\?>\s*)?<posts\b[^>]*\bcount="\d+"""")
