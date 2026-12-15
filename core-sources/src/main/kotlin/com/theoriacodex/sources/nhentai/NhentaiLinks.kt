package com.theoriacodex.sources.nhentai

import com.theoriacodex.domain.encoding.decodePercentEncodedUtf8Strict
import com.theoriacodex.domain.links.PostLink
import com.theoriacodex.domain.links.SourceLinks
import com.theoriacodex.domain.links.WebAddress

internal object NhentaiLinks : SourceLinks {
    private const val SITE = "https://nhentai.net"
    private val GALLERY_PAGE = Regex("^/g/(\\d+)(?:/(\\d+))?/?$")
    private val ARTIST_PAGE = Regex("^/artist/([^/]+)(?:/.*)?$")

    override fun post(address: WebAddress): PostLink? {
        val match = address.pathUnder(SITE)?.let(GALLERY_PAGE::matchEntire) ?: return null
        val page = match.groups[2]?.value ?: return PostLink(match.groupValues[1])
        return page.toIntOrNull()?.takeIf { it > 0 }?.let { number -> PostLink(match.groupValues[1], mediaIndex = number - 1) }
    }

    override fun creatorId(address: WebAddress): String? =
        address.idUnder(SITE, ARTIST_PAGE)?.let(::decodePercentEncodedUtf8Strict)?.takeIf(String::isNotBlank)
}
