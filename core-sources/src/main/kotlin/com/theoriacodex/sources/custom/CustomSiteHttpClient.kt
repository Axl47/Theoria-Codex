package com.theoriacodex.sources.custom

import com.theoriacodex.domain.source.ProbeFailure
import com.theoriacodex.sources.http.CONNECT_TIMEOUT_MS
import com.theoriacodex.sources.http.DEFAULT_MAX_SOURCE_TEXT_BODY_BYTES
import com.theoriacodex.sources.http.HostOutageKind
import com.theoriacodex.sources.http.HostOutageTracker
import com.theoriacodex.sources.http.HostUnavailableException
import com.theoriacodex.sources.http.HttpRequestSpec
import com.theoriacodex.sources.http.SourceByteRange
import com.theoriacodex.sources.http.SourceByteResponse
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import com.theoriacodex.sources.http.SourceRetryPolicy
import com.theoriacodex.sources.http.buildUrl
import com.theoriacodex.sources.http.defaultSourceOkHttpClient
import com.theoriacodex.sources.http.executeWithRetry
import com.theoriacodex.sources.http.header
import com.theoriacodex.sources.http.httpTransport
import com.theoriacodex.sources.http.toTextResponse
import com.theoriacodex.sources.http.withByteRange
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

class CustomSiteHttpClient internal constructor(
    private val maxRedirects: Int,
    private val outages: HostOutageTracker? = null,
    private val retry: SourceRetryPolicy? = null,
    private val transport: suspend (HttpRequestSpec) -> SourceByteResponse,
) : SourceHttpClient {
    constructor(
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
        outages: HostOutageTracker? = null,
        okHttpClient: OkHttpClient = defaultSourceOkHttpClient,
    ) : this(
        MAX_REDIRECTS,
        outages,
        retry = outages?.let { SourceRetryPolicy() },
        transport = httpTransport(okHttpClient, connectTimeoutMs, readTimeoutMs, followRedirects = false),
    )

    override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
        getBytes(url, query, headers, range = null, maxBodyBytes = DEFAULT_MAX_SOURCE_TEXT_BODY_BYTES).toTextResponse()

    override suspend fun getBytes(
        url: String,
        query: Map<String, String>,
        headers: Map<String, String>,
        range: SourceByteRange?,
        maxBodyBytes: Int,
    ): SourceByteResponse {
        require(maxBodyBytes > 0) { "maxBodyBytes must be positive" }
        var current = parseUri(buildUrl(url, query))
        require(current.scheme.equals("https", ignoreCase = true)) { "Custom sites are requested over HTTPS only" }
        outages?.ensureAvailable(current.toASCIIString())
        val requestHeaders = headers.withByteRange(range)
        repeat(maxRedirects + 1) {
            val response = sendTracked(current.toASCIIString()) {
                transport(
                    HttpRequestSpec(
                        method = "GET",
                        url = current.toASCIIString(),
                        headers = requestHeaders,
                        body = null,
                        maxBodyBytes = maxBodyBytes,
                    ),
                )
            }
            val location = response.redirectLocation() ?: return response
            current = vetRedirect(from = current, to = redirectTarget(current, location))
        }
        throw IOException("Too many redirects")
    }

    override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
        throw UnsupportedOperationException("Custom sites are read-only")

    private suspend fun sendTracked(url: String, send: suspend () -> SourceByteResponse): SourceByteResponse {
        if (retry == null && outages == null) return send()
        return executeWithRetry(
            requestUrl = url,
            policy = retry ?: SourceRetryPolicy(maxRetries = 0),
            outages = outages,
            idempotent = true,
            extraOutage = { response ->
                HostOutageKind.CHALLENGE.takeIf { response.toTextResponse().isVerificationChallenge() }
            },
            block = send,
        )
    }

    private companion object {
        const val DEFAULT_READ_TIMEOUT_MS = 10_000
        const val MAX_REDIRECTS = 3
    }
}

class CustomSiteRedirectException(val failure: ProbeFailure, message: String) : IOException(message)

internal fun vetRedirect(from: URI, to: URI): URI {
    if (!to.scheme.equals("https", ignoreCase = true)) {
        throw CustomSiteRedirectException(ProbeFailure.INSECURE_REDIRECT, "Refused a redirect away from HTTPS")
    }
    if (siteHost(from) != siteHost(to) || effectivePort(from) != effectivePort(to)) {
        throw CustomSiteRedirectException(ProbeFailure.CROSS_HOST_REDIRECT, "Refused a redirect to another host")
    }
    return to
}

private fun SourceByteResponse.redirectLocation(): String? =
    takeIf { statusCode in REDIRECT_STATUSES }?.headers?.header("Location")?.takeIf(String::isNotBlank)

private fun redirectTarget(from: URI, location: String): URI =
    from.toASCIIString().toHttpUrlOrNull()?.resolve(location)?.toUri() ?: from.resolve(parseUri(location))

private fun siteHost(uri: URI): String? = uri.host?.let(HostOutageTracker::normalizeHost)

private fun effectivePort(uri: URI): Int = if (uri.port == -1) HTTPS_PORT else uri.port

private fun parseUri(value: String): URI = try {
    URI(value)
} catch (error: URISyntaxException) {
    throw IOException("Malformed URL", error)
}

private const val HTTPS_PORT = 443
private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
