package com.theoriacodex.domain.links

data class PostLink(val postId: String, val mediaIndex: Int = 0)

interface SourceLinks {
    fun post(address: WebAddress): PostLink?

    fun creatorId(address: WebAddress): String? = null
}
