package com.theoriacodex.sources.gelbooru

import com.theoriacodex.domain.links.PostLink
import com.theoriacodex.domain.links.SourceLinks
import com.theoriacodex.domain.links.WebAddress

internal class GelbooruLinks(private val siteUrl: String, private val browsesCreators: Boolean = false) : SourceLinks {
    override fun post(address: WebAddress): PostLink? = pageId(address, page = "post", section = "view")?.let(::PostLink)

    override fun creatorId(address: WebAddress): String? =
        if (browsesCreators) pageId(address, page = "account", section = "profile") else null

    private fun pageId(address: WebAddress, page: String, section: String): String? = address.query["id"]?.takeIf { id ->
        address.pathUnder(siteUrl)?.lowercase() in ENTRY_PATHS &&
            address.query["page"].equals(page, ignoreCase = true) &&
            address.query["s"].equals(section, ignoreCase = true) &&
            id.isNotEmpty() && id.all(Char::isDigit)
    }

    private companion object {
        val ENTRY_PATHS = setOf("", "/", "/index.php")
    }
}
