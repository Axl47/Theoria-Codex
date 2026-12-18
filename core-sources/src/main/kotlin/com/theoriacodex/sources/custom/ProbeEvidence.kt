package com.theoriacodex.sources.custom

import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.theoriacodex.domain.diagnostics.OffMainLabel
import com.theoriacodex.domain.diagnostics.OffMainWork
import com.theoriacodex.domain.source.ProbeFailure
import com.theoriacodex.sources.gelbooru.looksLikeGelbooruAuthFailure
import com.theoriacodex.sources.http.HostOutageKind
import com.theoriacodex.sources.http.HostUnavailableException
import com.theoriacodex.sources.http.SourceHttpResponse
import com.theoriacodex.sources.http.header
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal fun SourceHttpResponse.isDanbooruCounts(): Boolean =
    statusCode == HTTP_OK && jsonBody()?.takeIf(JsonElement::isJsonObject)?.asJsonObject
        ?.get("counts")?.takeIf(JsonElement::isJsonObject)?.asJsonObject?.has("posts") == true

internal fun SourceHttpResponse.isDanbooruAuthRefusal(): Boolean {
    if (statusCode != HTTP_UNAUTHORIZED && statusCode != HTTP_FORBIDDEN) return false
    val envelope = jsonBody()?.takeIf(JsonElement::isJsonObject)?.asJsonObject ?: return false
    val success = envelope.get("success")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }
    return success?.asBoolean == false && envelope.get("error")?.isJsonPrimitive == true
}

internal fun SourceHttpResponse.danbooruTagQueryLimit(): Int? =
    takeIf { statusCode == HTTP_OK }?.jsonBody()?.takeIf(JsonElement::isJsonObject)?.asJsonObject
        ?.get("tag_query_limit")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
        ?.asInt?.takeIf { it > 0 }

internal fun SourceHttpResponse.isGelbooruPostsEnvelope(): Boolean =
    statusCode == HTTP_OK && GELBOORU_POSTS_ENVELOPE.containsMatchIn(body.take(ENVELOPE_SCAN_CHARS))

internal fun SourceHttpResponse.isGelbooruAuthRefusal(): Boolean = when {
    statusCode == HTTP_UNAUTHORIZED && body.isBlank() -> headers.header("WWW-Authenticate") == null
    statusCode !in GELBOORU_AUTH_STATUSES || looksLikeHtml() -> false
    else -> looksLikeGelbooruAuthFailure(body)
}

internal fun SourceHttpResponse.isMoebooruPostList(): Boolean {
    if (statusCode != HTTP_OK) return false
    val first = jsonBody()?.takeIf(JsonElement::isJsonArray)?.asJsonArray?.firstOrNull() ?: return false
    return first.isJsonObject && first.asJsonObject.has("md5") && first.asJsonObject.has("file_url")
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
    statusCode == HTTP_TOO_MANY_REQUESTS -> FamilyProbe.Failed(ProbeFailure.RATE_LIMITED)
    statusCode >= HTTP_SERVER_ERROR -> FamilyProbe.Failed(ProbeFailure.HTTP_ERROR)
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

private fun SourceHttpResponse.jsonBody(): JsonElement? = body.takeIf(String::isNotBlank)?.let {
    OffMainWork.note(OffMainLabel.SOURCE_PARSE)
    runCatching { JsonParser.parseString(it) }.getOrNull()
}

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
