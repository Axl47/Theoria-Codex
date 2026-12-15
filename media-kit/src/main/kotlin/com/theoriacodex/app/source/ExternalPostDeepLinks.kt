package com.theoriacodex.app.source

import com.theoriacodex.app.customsites.CustomSiteSummary
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.links.SourceLinks
import com.theoriacodex.domain.links.WebAddress
import com.theoriacodex.domain.model.CommentTarget
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.parseCommentTarget
import com.theoriacodex.sources.builtInSourceLinks
import com.theoriacodex.sources.custom.SiteFamilyRegistry
import com.theoriacodex.sources.http.HostOutageKind
import com.theoriacodex.sources.http.HostUnavailableException

data class ExternalPostDeepLink(
    val source: SourceKey,
    val sourceLabel: String,
    val postId: String,
    val initialMediaIndex: Int = 0,
    val comment: CommentTarget? = null,
)

data class ExternalCreatorDeepLink(val source: SourceKey, val sourceLabel: String, val creatorId: String)

fun parseExternalPostDeepLink(rawUrl: String, sites: List<CustomSiteSummary> = emptyList()): ExternalPostDeepLink? {
    val address = WebAddress.parse(rawUrl) ?: return null
    return recognise(sites) { source, label, links ->
        links.post(address)?.let { ExternalPostDeepLink(source, label, it.postId, it.mediaIndex, parseCommentTarget(address.fragment)) }
    }
}

fun parseExternalCreatorDeepLink(rawUrl: String, sites: List<CustomSiteSummary> = emptyList()): ExternalCreatorDeepLink? {
    val address = WebAddress.parse(rawUrl) ?: return null
    return recognise(sites) { source, label, links -> links.creatorId(address)?.let { ExternalCreatorDeepLink(source, label, it) } }
}

fun unaddedBooruPostHost(rawUrl: String, sites: List<CustomSiteSummary>): String? {
    val address = WebAddress.parse(rawUrl)?.takeIf { it.scheme == "https" } ?: return null
    if (sites.any { WebAddress.parse(it.baseUrl)?.site == address.site }) return null
    return address.host.takeIf { host -> siteFamilies.families.any { it.links("https://$host").post(address) != null } }
}

private fun <T : Any> recognise(sites: List<CustomSiteSummary>, read: (SourceKey, String, SourceLinks) -> T?): T? =
    builtInSourceLinks.firstNotNullOfOrNull { (source, links) -> read(source, source.displayName(), links) }
        ?: sites.firstNotNullOfOrNull { site ->
            val source = SourceKey.parse(site.sourceId)
            val links = site.family?.let(siteFamilies::familyFor)?.links(site.baseUrl)
            if (source == null || links == null) null else read(source, site.label, links)
        }

private val siteFamilies = SiteFamilyRegistry.default()

enum class SharedPostFix { ADD_KEY, OPEN_SITES, VERIFY }

fun sharedPostFix(source: SourceKey, error: Throwable): SharedPostFix? {
    val failure = error as? SourceAdapterException ?: return null
    return when {
        failure.reason == SourceFailureReason.AUTH_REQUIRED || failure.reason == SourceFailureReason.AUTH_EXPIRED ->
            if (source.isCustomSite) SharedPostFix.ADD_KEY else SharedPostFix.OPEN_SITES
        (failure.cause as? HostUnavailableException)?.kind == HostOutageKind.CHALLENGE -> SharedPostFix.VERIFY
        else -> null
    }
}
