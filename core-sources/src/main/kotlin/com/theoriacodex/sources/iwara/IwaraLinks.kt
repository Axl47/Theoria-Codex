package com.theoriacodex.sources.iwara

import com.theoriacodex.domain.encoding.decodePercentEncodedUtf8Strict
import com.theoriacodex.domain.links.PostLink
import com.theoriacodex.domain.links.SourceLinks
import com.theoriacodex.domain.links.WebAddress

internal object IwaraLinks : SourceLinks {
    private const val SITE = "https://www.iwara.tv"
    private val VIDEO_PAGE = Regex("^/video/([^/]+)(?:/[^/]+)?/?$")
    private val PROFILE_PAGE = Regex("^/profile/([^/]+)(?:/.*)?$")

    override fun post(address: WebAddress): PostLink? = address.idUnder(SITE, VIDEO_PAGE)?.let(::PostLink)

    override fun creatorId(address: WebAddress): String? =
        address.idUnder(SITE, PROFILE_PAGE)?.let(::decodePercentEncodedUtf8Strict)?.takeIf(String::isNotBlank)
}
