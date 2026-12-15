package com.theoriacodex.app.creator

import com.theoriacodex.domain.adapter.CreatorBrowsing
import com.theoriacodex.domain.adapter.CreatorPostsSourceAdapter
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey

fun creatorBrowsingOf(source: SourceKey): CreatorBrowsing = CreatorBrowsing(mapOf(source to EmptyCreatorPosts))

private object EmptyCreatorPosts : CreatorPostsSourceAdapter {
    override fun supportsCreator(creator: CreatorProfile): Boolean =
        !creator.profileId.isNullOrBlank() || !creator.uploadsQuery.isNullOrBlank()

    override suspend fun searchCreatorPosts(creator: CreatorProfile, pageToken: String?): Page<Post> =
        Page(emptyList(), null)
}
