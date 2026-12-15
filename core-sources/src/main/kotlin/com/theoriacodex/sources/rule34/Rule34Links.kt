package com.theoriacodex.sources.rule34

import com.theoriacodex.domain.links.PostLink
import com.theoriacodex.domain.links.SourceLinks
import com.theoriacodex.domain.links.WebAddress

internal class Rule34Links(private val baseUrl: String, private val postPage: Regex) : SourceLinks {
    override fun post(address: WebAddress): PostLink? = address.idUnder(baseUrl, postPage)?.let(::PostLink)

    companion object {
        val KVS_VIDEO_PAGE = Regex("^/video/(\\d+)(?:/[^/]+)?/?$")
        val PAHEAL_POST_PAGE = Regex("^/post/view/(\\d+)/?$")
    }
}
