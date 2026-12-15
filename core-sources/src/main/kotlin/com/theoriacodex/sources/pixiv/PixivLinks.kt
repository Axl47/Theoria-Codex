package com.theoriacodex.sources.pixiv

import com.theoriacodex.domain.links.PostLink
import com.theoriacodex.domain.links.SourceLinks
import com.theoriacodex.domain.links.WebAddress

internal object PixivLinks : SourceLinks {
    private val SITES = listOf("https://www.pixiv.net", "https://www.pixiv.com")
    private val POST_PAGE = Regex("^/(?:[A-Za-z]{2}/)?artworks/(\\d+)/?$")
    private val USER_PAGE = Regex("^/(?:[A-Za-z]{2}/)?users/(\\d+)(?:/.*)?$")

    override fun post(address: WebAddress): PostLink? = id(address, POST_PAGE)?.let(::PostLink)

    override fun creatorId(address: WebAddress): String? = id(address, USER_PAGE)

    private fun id(address: WebAddress, page: Regex): String? = SITES.firstNotNullOfOrNull { site -> address.idUnder(site, page) }
}
