package com.theoriacodex.sources.danbooru

import com.theoriacodex.domain.encoding.percentEncode
import com.theoriacodex.domain.links.PostLink
import com.theoriacodex.domain.links.SourceLinks
import com.theoriacodex.domain.links.WebAddress

internal class DanbooruLinks(private val baseUrl: String) : SourceLinks {
    override fun post(address: WebAddress): PostLink? = address.idUnder(baseUrl, POST_PAGE)?.let(::PostLink)

    override fun creatorId(address: WebAddress): String? = address.query["tags"]?.trim()
        ?.takeIf { tag -> address.pathUnder(baseUrl)?.trimEnd('/') == POSTS_PAGE && SINGLE_TAG.matches(tag) }

    fun artistUrl(tag: String): String = "$baseUrl$POSTS_PAGE?tags=${tag.percentEncode()}"

    private companion object {
        const val POSTS_PAGE = "/posts"
        val POST_PAGE = Regex("^/posts/(\\d+)/?$")
        val SINGLE_TAG = Regex("^[^\\s*~-][^\\s*]*$")
    }
}
