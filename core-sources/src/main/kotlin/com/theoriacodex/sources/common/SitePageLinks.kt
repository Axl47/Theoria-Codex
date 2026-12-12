package com.theoriacodex.sources.common

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.sources.http.HostOutageTracker
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl

internal fun sitePageLink(link: String?, siteUrl: String): String? {
    val raw = link?.trim()?.takeIf(String::isNotBlank) ?: return null
    val site = siteUrl.toHttpUrl()
    val resolved = site.resolve(raw) ?: return null
    if (resolved.port != HttpUrl.defaultPort(resolved.scheme)) return null
    if (!HostOutageTracker.hostBelongsToSite(resolved.host, site.host)) return null
    return resolved.newBuilder().scheme("https").fragment(null).build().toString()
}

internal fun requireSitePageLink(token: String, siteUrl: String, siteLabel: String): String =
    sitePageLink(token, siteUrl) ?: throw SourceAdapterException(
        reason = SourceFailureReason.PARSE,
        message = "$siteLabel page token points away from the site",
    )
