package com.theoriacodex.domain.links

import com.theoriacodex.domain.encoding.cleanDisplayText
import com.theoriacodex.domain.encoding.decodePercentEncodedUtf8Strict
import com.theoriacodex.domain.encoding.percentEncode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.hasUrlScheme
import com.theoriacodex.domain.series.isExtensionSource
import com.theoriacodex.domain.series.seriesKind
import com.theoriacodex.domain.series.storedRepoAddress
import com.theoriacodex.domain.source.SiteAddress
import com.theoriacodex.domain.source.SiteAddressParse
import java.math.BigDecimal
import java.net.URI
import java.util.Locale

const val THEORIA_SHARE_LINK_HOST = "theoria.axor.dev"
const val THEORIA_SHARE_LINK_SCHEME = "theoriacodex"
const val THEORIA_SHARE_LINK_PATH = "/open"
const val THEORIA_SHARE_LINK_VERSION = 1

sealed interface TheoriaShareLink {
    data class Series(
        val source: SourceKey,
        val address: String,
        val title: String,
        val entryAddress: String? = null,
        val entryNumber: Float? = null,
        val page: Int? = null,
        val positionSeconds: Long? = null,
        val webUrl: String? = null,
    ) : TheoriaShareLink

    data class ExtensionRepo(val url: String) : TheoriaShareLink

    data class CustomSite(val address: SiteAddress) : TheoriaShareLink
}

sealed interface TheoriaShareLinkParse {
    data class Matched(val link: TheoriaShareLink) : TheoriaShareLinkParse

    data object UnsupportedVersion : TheoriaShareLinkParse

    data object Invalid : TheoriaShareLinkParse

    data object NotAShareLink : TheoriaShareLinkParse
}

object TheoriaShareLinks {
    private const val MAX_ADDRESS_LENGTH = 2048
    private const val MAX_TITLE_LENGTH = 512
    private const val MAX_URL_LENGTH = 2048
    private const val MAX_PAGE = 100_000
    private const val MAX_POSITION_SECONDS = 86_400L
    private const val MAX_NUMBER_LENGTH = 32
    private const val MAX_SOURCE_LENGTH = 96
    private const val FALLBACK_TITLE = "Series"
    private const val SERIES_TYPE = "series"
    private const val REPO_TYPE = "repo"
    private const val SITE_TYPE = "site"
    private const val ENTRY_KEY = "entry"
    private val DECIMAL = Regex("[0-9]+(\\.[0-9]+)?")
    private val WEB_SCHEMES = setOf("http", "https")
    private val REPO_SCHEMES = setOf("https")
    private val KNOWN_KEYS = setOf("v", "t", "src", "addr", "title", ENTRY_KEY, "num", "page", "at", "web", "url")

    fun encode(link: TheoriaShareLink): String {
        val params = buildList {
            add("v" to THEORIA_SHARE_LINK_VERSION.toString())
            when (link) {
                is TheoriaShareLink.Series -> addSeries(link)
                is TheoriaShareLink.ExtensionRepo -> addRepo(link)
                is TheoriaShareLink.CustomSite -> {
                    add("t" to SITE_TYPE)
                    add("url" to link.address.baseUrl)
                }
            }
        }
        val fragment = params.joinToString("&") { (key, value) -> "$key=${value.percentEncode()}" }
        return "https://$THEORIA_SHARE_LINK_HOST$THEORIA_SHARE_LINK_PATH/#$fragment"
    }

    fun customSiteShareUrl(baseUrl: String): String? = siteAddressOrNull(baseUrl)?.let { encode(TheoriaShareLink.CustomSite(it)) }

    fun normalizeSeriesForShare(link: TheoriaShareLink.Series): TheoriaShareLink.Series = link.copy(
        title = shareTitle(link.title),
        entryAddress = link.entryAddress?.takeIf(::isEntryAddress),
        webUrl = link.webUrl?.let(::webUrlOrNull),
    )

    private fun shareTitle(title: String): String = cleanDisplayText(title, MAX_TITLE_LENGTH).ifEmpty { FALLBACK_TITLE }

    fun parse(rawUri: String): TheoriaShareLinkParse {
        val raw = matchedParams(rawUri.trim()) ?: return TheoriaShareLinkParse.NotAShareLink
        return try {
            parseParams(decodeParams(raw))
        } catch (_: InvalidShareLink) {
            TheoriaShareLinkParse.Invalid
        }
    }

    private fun MutableList<Pair<String, String>>.addSeries(link: TheoriaShareLink.Series) {
        require(link.source.isExtensionSource()) { "Only extension sources can be shared" }
        require(isSeriesAddress(link.address)) { "Series address must be a bounded relative path or web address" }
        require(isBoundedText(link.title, MAX_TITLE_LENGTH)) { "Series title must be non-blank and bounded" }
        add("t" to SERIES_TYPE)
        add("src" to link.source.id)
        add("addr" to link.address)
        add("title" to link.title)
        link.entryAddress?.let {
            require(isEntryAddress(it)) { "Entry address must be non-blank and bounded" }
            add(ENTRY_KEY to it)
        }
        link.entryNumber?.takeIf { it.isFinite() && it >= 0f }?.let { add("num" to formatNumber(it)) }
        val kind = link.source.seriesKind
        link.page?.takeIf { kind == SeriesKind.MANGA && it in 1..MAX_PAGE }?.let { add("page" to it.toString()) }
        link.positionSeconds?.takeIf { kind == SeriesKind.ANIME && it in 0..MAX_POSITION_SECONDS }
            ?.let { add("at" to it.toString()) }
        link.webUrl?.let(::webUrlOrNull)?.let { add("web" to it) }
    }

    private fun MutableList<Pair<String, String>>.addRepo(link: TheoriaShareLink.ExtensionRepo) {
        val url = repoUrlOrNull(link.url)
        requireNotNull(url) { "Extension repo URL must be an https address" }
        add("t" to REPO_TYPE)
        add("url" to url)
    }

    private fun formatNumber(value: Float): String =
        BigDecimal(value.toString()).stripTrailingZeros().toPlainString()

    private fun matchedParams(uri: String): String? {
        val schemeEnd = uri.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = uri.substring(0, schemeEnd).lowercase(Locale.ROOT)
        val rest = uri.substring(schemeEnd + "://".length)
        val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
        val authority = rest.substring(0, authorityEnd).lowercase(Locale.ROOT)
        val afterAuthority = rest.substring(authorityEnd)
        val pathEnd = afterAuthority.indexOfFirst { it == '?' || it == '#' }.let { if (it < 0) afterAuthority.length else it }
        val path = afterAuthority.substring(0, pathEnd)
        val matches = when (scheme) {
            "https" -> authority == THEORIA_SHARE_LINK_HOST && path.removeSuffix("/") == THEORIA_SHARE_LINK_PATH
            THEORIA_SHARE_LINK_SCHEME -> authority == THEORIA_SHARE_LINK_PATH.removePrefix("/") && path in setOf("", "/")
            else -> false
        }
        return if (matches) paramsOf(afterAuthority.substring(pathEnd)) else null
    }

    private fun paramsOf(queryAndFragment: String): String {
        val fragmentStart = queryAndFragment.indexOf('#')
        val fragment = if (fragmentStart < 0) "" else queryAndFragment.substring(fragmentStart + 1)
        if (fragment.isNotEmpty()) return fragment
        val query = if (fragmentStart < 0) queryAndFragment else queryAndFragment.substring(0, fragmentStart)
        return query.removePrefix("?")
    }

    private fun decodeParams(raw: String): Map<String, String> {
        val params = mutableMapOf<String, String>()
        raw.split('&').filter { it.isNotEmpty() }.forEach { pair ->
            val separator = pair.indexOf('=')
            val key = decodePercentEncodedUtf8Strict(if (separator < 0) pair else pair.substring(0, separator))
            if (key !in KNOWN_KEYS) return@forEach
            val value = decode(if (separator < 0) "" else pair.substring(separator + 1), allowLineFeed = key == ENTRY_KEY)
            if (params.put(checkNotNull(key), value) != null) throw InvalidShareLink()
        }
        return params
    }

    private fun decode(value: String, allowLineFeed: Boolean): String {
        val decoded = decodePercentEncodedUtf8Strict(value.replace('+', ' ')) ?: throw InvalidShareLink()
        if (decoded.any { isControl(it) && !(allowLineFeed && it == '\n') }) throw InvalidShareLink()
        return decoded
    }

    private fun parseParams(params: Map<String, String>): TheoriaShareLinkParse {
        val version = params["v"] ?: throw InvalidShareLink()
        if (version.isEmpty() || !version.all { it in '0'..'9' }) throw InvalidShareLink()
        when (version.trimStart('0')) {
            "" -> throw InvalidShareLink()
            THEORIA_SHARE_LINK_VERSION.toString() -> Unit
            else -> return TheoriaShareLinkParse.UnsupportedVersion
        }
        val link = when (params["t"]?.takeIf { it.isNotBlank() } ?: throw InvalidShareLink()) {
            SERIES_TYPE -> parseSeries(params)
            REPO_TYPE -> TheoriaShareLink.ExtensionRepo(repoUrlOrNull(params["url"]) ?: throw InvalidShareLink())
            SITE_TYPE -> TheoriaShareLink.CustomSite(siteAddressOrNull(params["url"]) ?: throw InvalidShareLink())
            else -> return TheoriaShareLinkParse.UnsupportedVersion
        }
        return TheoriaShareLinkParse.Matched(link)
    }

    private fun parseSeries(params: Map<String, String>): TheoriaShareLink.Series {
        val source = params["src"]?.takeIf { it.length <= MAX_SOURCE_LENGTH }?.let(SourceKey::parse)?.takeIf { it.isExtensionSource() }
            ?: throw InvalidShareLink()
        val kind = source.seriesKind
        return TheoriaShareLink.Series(
            source = source,
            address = params["addr"]?.takeIf(::isSeriesAddress) ?: throw InvalidShareLink(),
            title = boundedText(params["title"], MAX_TITLE_LENGTH),
            entryAddress = params[ENTRY_KEY]?.let { it.takeIf(::isEntryAddress) ?: throw InvalidShareLink() },
            entryNumber = params["num"]?.let(::parseNumber),
            page = params["page"]?.takeIf { kind == SeriesKind.MANGA }?.let { boundedWhole(it, 1, MAX_PAGE.toLong()).toInt() },
            positionSeconds = params["at"]?.takeIf { kind == SeriesKind.ANIME }?.let { boundedWhole(it, 0, MAX_POSITION_SECONDS) },
            webUrl = params["web"]?.let(::webUrlOrNull),
        )
    }

    private fun boundedText(value: String?, maxLength: Int): String =
        value?.takeIf { isBoundedText(it, maxLength) } ?: throw InvalidShareLink()

    private fun isBoundedText(value: String, maxLength: Int): Boolean =
        value.isNotBlank() && value.length <= maxLength && value.none(::isControl)

    private fun parseNumber(value: String): Float {
        if (value.length > MAX_NUMBER_LENGTH || !DECIMAL.matches(value)) throw InvalidShareLink()
        return value.toFloat().takeIf { it.isFinite() } ?: throw InvalidShareLink()
    }

    private fun boundedWhole(value: String, min: Long, max: Long): Long {
        if (value.isEmpty() || value.length > MAX_NUMBER_LENGTH || !value.all { it in '0'..'9' }) throw InvalidShareLink()
        return value.trimStart('0').ifEmpty { "0" }.toLongOrNull()?.takeIf { it in min..max } ?: throw InvalidShareLink()
    }

    private fun isEntryAddress(value: String): Boolean = isBoundedText(value.replace('\n', ' '), MAX_ADDRESS_LENGTH)

    private fun isSeriesAddress(value: String): Boolean {
        if (!isBoundedText(value, MAX_ADDRESS_LENGTH)) return false
        if (value.startsWith("//") || value.startsWith("@") || '\\' in value) return false
        return !hasUrlScheme(value) || webUrlOrNull(value) != null
    }

    private fun siteAddressOrNull(value: String?): SiteAddress? {
        if (value == null || !value.startsWith("https://", ignoreCase = true) || value.any(Char::isISOControl)) return null
        return (SiteAddress.parse(value) as? SiteAddressParse.Valid)?.address
    }

    private fun repoUrlOrNull(value: String?): String? =
        value?.trim()?.let { webUrlOrNull(it, REPO_SCHEMES) }?.let { "https://" + it.substringAfter("://") }
            ?.let(::storedRepoAddress)?.let { webUrlOrNull(it, REPO_SCHEMES) }

    private fun webUrlOrNull(value: String, schemes: Set<String> = WEB_SCHEMES): String? {
        if (value.length > MAX_URL_LENGTH || value.any(::isControl)) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        val valid = uri.scheme?.lowercase(Locale.ROOT) in schemes &&
            !uri.host.isNullOrBlank() &&
            uri.rawUserInfo == null
        return if (valid) value else null
    }

    private fun isControl(character: Char): Boolean = character < ' ' || character == '\u007F'

    private class InvalidShareLink : RuntimeException()
}
