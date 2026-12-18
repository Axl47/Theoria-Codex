package com.theoriacodex.sources.custom

import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.source.ProbeFailure
import com.theoriacodex.domain.source.ProtocolFamily
import com.theoriacodex.domain.source.SiteAddress
import com.theoriacodex.domain.source.SiteAddressParse
import com.theoriacodex.domain.source.SiteCredentials
import com.theoriacodex.domain.source.SiteHeaders
import com.theoriacodex.domain.source.SiteProbeResult
import com.theoriacodex.domain.source.SiteProfile
import com.theoriacodex.sources.common.parseHtml
import com.theoriacodex.sources.common.sourceCall
import com.theoriacodex.sources.danbooru.DanbooruSite
import com.theoriacodex.sources.http.HostUnavailableException
import com.theoriacodex.sources.gelbooru.GelbooruSite
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import com.theoriacodex.sources.http.header
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.withTimeoutOrNull
import org.jsoup.nodes.Document

class SiteProber(
    private val registry: SiteFamilyRegistry,
    private val http: SourceHttpClient,
    private val builtInHosts: Map<String, String> = BUILT_IN_SITE_HOSTS,
    private val deadlineMs: Long = DEADLINE_MS,
    private val maxRequests: Int = MAX_REQUESTS,
) {
    suspend fun probe(
        input: String,
        credentials: SiteCredentials? = null,
        headers: SiteHeaders = SiteHeaders(),
        knownFamily: ProtocolFamily? = null,
    ): SiteProbeResult = sourceCall {
        val address = when (val parsed = SiteAddress.parse(input)) {
            is SiteAddressParse.Invalid -> return@sourceCall SiteProbeResult.InvalidAddress(parsed.error)
            is SiteAddressParse.Valid -> parsed.address
        }
        builtInHosts[address.host.removePrefix("www.")]?.let { return@sourceCall SiteProbeResult.AlreadyBuiltIn(it) }
        val anonymous = SiteRequestContext(http = BudgetedHttpClient(http, maxRequests), headers = headers)
        withTimeoutOrNull(deadlineMs) {
            if (credentials != null) {
                probeWithKeys(address, anonymous, credentials, knownFamily)
            } else {
                probeAnonymously(address, anonymous)
            }
        } ?: SiteProbeResult.Unreachable(address, ProbeFailure.TIMEOUT)
    }

    private suspend fun probeAnonymously(address: SiteAddress, anonymous: SiteRequestContext): SiteProbeResult {
        var refused: SiteProbeResult.CredentialsRequired? = null
        var failure: ProbeFailure? = null
        for (family in registry.families) {
            when (val result = family.probe(address, anonymous)) {
                is FamilyProbe.Match -> return supported(address, anonymous, family.family, result, keyed = false)
                FamilyProbe.NoMatch -> Unit
                is FamilyProbe.Failed -> {
                    if (result.isRateLimited) return rateLimited(address)
                    failure = failure ?: result.reason
                }
                FamilyProbe.NeedsCredentials ->
                    refused = refused ?: SiteProbeResult.CredentialsRequired(address, family.family, rejected = false)
            }
        }
        return unclaimedResult(address, anonymous, refused, failure)
    }

    private suspend fun probeWithKeys(
        address: SiteAddress,
        anonymous: SiteRequestContext,
        credentials: SiteCredentials,
        knownFamily: ProtocolFamily?,
    ): SiteProbeResult {
        val keyed = anonymous.copy(credentials = credentials)
        var refused: SiteProbeResult.CredentialsRequired? = null
        var failure: ProbeFailure? = null
        for (family in registry.families.sortedBy { it.family != knownFamily }) {
            when (val result = family.probe(address, keyed)) {
                is FamilyProbe.Match -> {
                    val withoutKeys = if (knownFamily == null) family.probe(address, anonymous) else null
                    if (withoutKeys?.isRateLimited == true) return rateLimited(address)
                    val match = withoutKeys as? FamilyProbe.Match ?: result
                    return supported(address, anonymous, family.family, match, keyed = withoutKeys?.refusesAnonymousUse() == true)
                }
                FamilyProbe.NoMatch -> Unit
                is FamilyProbe.Failed -> {
                    if (result.isRateLimited) return rateLimited(address)
                    failure = failure ?: result.reason
                }
                FamilyProbe.NeedsCredentials ->
                    refused = refused ?: SiteProbeResult.CredentialsRequired(address, family.family, rejected = true)
            }
        }
        return unclaimedResult(address, anonymous, refused, failure)
    }

    private fun FamilyProbe.refusesAnonymousUse(): Boolean =
        this == FamilyProbe.NeedsCredentials || this == FamilyProbe.Failed(ProbeFailure.BLOCKED)

    private val FamilyProbe.isRateLimited: Boolean
        get() = this == FamilyProbe.Failed(ProbeFailure.RATE_LIMITED)

    private fun rateLimited(address: SiteAddress) = SiteProbeResult.Unreachable(address, ProbeFailure.RATE_LIMITED)

    private suspend fun unclaimedResult(
        address: SiteAddress,
        anonymous: SiteRequestContext,
        refused: SiteProbeResult.CredentialsRequired?,
        failure: ProbeFailure?,
    ): SiteProbeResult {
        val unsupported = try {
            registry.unsupported.firstOrNull { it.matches(address, anonymous) }
        } catch (held: HostUnavailableException) {
            return SiteProbeResult.Unreachable(address, probeFailureOf(held))
        }
        unsupported?.let { return SiteProbeResult.UnsupportedFamily(address, it.displayName) }
        return refused
            ?: failure?.let { SiteProbeResult.Unreachable(address, it) }
            ?: SiteProbeResult.NotABooru(address)
    }

    private suspend fun supported(
        address: SiteAddress,
        context: SiteRequestContext,
        family: ProtocolFamily,
        match: FamilyProbe.Match,
        keyed: Boolean,
    ): SiteProbeResult.Supported {
        val home = homePage(address, context)
        return SiteProbeResult.Supported(
            address = address,
            family = family,
            suggestedLabel = match.suggestedLabel ?: home?.name ?: defaultLabel(address),
            searchTermLimit = match.searchTermLimit,
            credentialsRequired = keyed,
            iconUrl = home?.iconUrl,
        )
    }

    companion object {
        const val DEADLINE_MS = 30_000L

        const val MAX_REQUESTS = 8

        val BUILT_IN_SITE_HOSTS: Map<String, String> = buildMap {
            listOf(DanbooruSite.DANBOORU, DanbooruSite.AIBOORU).forEach { put(hostOf(it.baseUrl), it.source.id) }
            listOf(GelbooruSite.GELBOORU, GelbooruSite.RULE34XXX).forEach { site ->
                put(hostOf(site.siteUrl), site.source.id)
                put(hostOf(site.apiUrl), site.source.id)
            }
        }

        fun defaultLabel(address: SiteAddress): String =
            address.host.removePrefix("www.").take(SiteProfile.MAX_LABEL_LENGTH).trimEnd('.', '-')

        private fun hostOf(url: String): String =
            (SiteAddress.parse(url) as SiteAddressParse.Valid).address.host.removePrefix("www.")
    }
}

internal data class HomePage(val name: String?, val iconUrl: String?, val iconSize: Int = 0)

private suspend fun homePage(address: SiteAddress, context: SiteRequestContext): HomePage? {
    val home = runCatchingPreservingCancellation {
        val response = context.get(address, "/")
        response.body.takeIf { response.statusCode == 200 }?.let { parseHomePage(it, "${address.baseUrl}/") }
    }.getOrNull()
    if (home != null && home.iconSize >= LARGE_ICON_PX) return home
    val touchIcon = runCatchingPreservingCancellation {
        val response = context.get(address, APPLE_TOUCH_ICON_PATH)
        val type = response.headers.header("Content-Type")
        "${address.baseUrl}$APPLE_TOUCH_ICON_PATH".takeIf { response.statusCode == 200 && type?.startsWith("image/") == true }
    }.getOrNull()
    return when {
        touchIcon != null -> (home ?: HomePage(null, null)).copy(iconUrl = touchIcon, iconSize = APPLE_TOUCH_ICON_PX)
        else -> home
    }
}

internal fun parseHomePage(html: String, pageUrl: String): HomePage {
    val document = parseHtml(html, pageUrl)
    val icon = siteIcon(document)
    return HomePage(siteName(document), icon?.first, icon?.second ?: 0)
}

private const val APPLE_TOUCH_ICON_PATH = "/apple-touch-icon.png"
private const val APPLE_TOUCH_ICON_PX = 180
private const val LARGE_ICON_PX = 64

private fun siteIcon(document: Document): Pair<String, Int>? =
    document.select("link[rel~=(?i)^(icon|shortcut icon|apple-touch-icon|apple-touch-icon-precomposed)$][href]")
        .mapNotNull { link ->
            val url = link.absUrl("href").takeIf { it.startsWith("https://") } ?: return@mapNotNull null
            if (url.substringBefore('?').endsWith(".svg", ignoreCase = true) || link.attr("type").contains("svg")) {
                return@mapNotNull null
            }
            val declared = link.attr("sizes").split(' ').mapNotNull { it.lowercase().substringBefore('x').toIntOrNull() }.maxOrNull()
            val size = declared ?: if (link.attr("rel").contains("apple", ignoreCase = true)) 180 else 16
            url to size
        }
        .maxByOrNull { it.second }

internal fun siteNameFromHtml(html: String): String? = siteName(parseHtml(html))

private fun siteName(document: Document): String? {
    val ogName = document.selectFirst("meta[property=og:site_name]")?.attr("content")
    val title = document.title().split(" | ", " - ", " – ", " — ", " :: ").first()
    return listOf(ogName, title).firstNotNullOfOrNull { candidate ->
        candidate?.trim()?.take(SiteProfile.MAX_LABEL_LENGTH)?.trim()?.takeIf(String::isNotEmpty)
    }
}

private class BudgetedHttpClient(private val delegate: SourceHttpClient, private val maxRequests: Int) : SourceHttpClient {
    private val sent = AtomicInteger()

    override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse {
        if (sent.incrementAndGet() > maxRequests) throw IOException("Probe request budget exhausted")
        return delegate.get(url, query, headers)
    }

    override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
        throw UnsupportedOperationException("Probes never write")
}
