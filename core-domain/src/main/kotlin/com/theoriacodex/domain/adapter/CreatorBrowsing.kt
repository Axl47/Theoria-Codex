package com.theoriacodex.domain.adapter

import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey

data class CreatorBrowsing(private val adapters: Map<SourceKey, CreatorPostsSourceAdapter>) {
    operator fun contains(source: SourceKey): Boolean = source in adapters

    suspend fun fromLink(source: SourceKey, linkedId: String): CreatorProfile? =
        adapters[source]?.creatorFromLink(linkedId)?.takeIf(::supports)

    fun supports(profile: CreatorProfile): Boolean = adapters[profile.source]?.supportsCreator(profile) == true

    companion object {
        val Empty = CreatorBrowsing(emptyMap())
    }
}
