package com.theoriacodex.app.source

import com.theoriacodex.domain.adapter.CreatorPostsSourceAdapter
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.adapter.SourceAdapter
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Test
import com.theoriacodex.domain.testing.FakeRegistry
import com.theoriacodex.domain.testing.FakeSourceAdapter

class SourceOperationalCapabilitiesTest {
    @Test
    fun `creator browsing comes from available adapter interfaces`() {
        val pixiv = CreatorAdapter(SourceKey.PIXIV)
        val gelbooru = FakeSourceAdapter(SourceKey.GELBOORU)
        val hiddenCreator = CreatorAdapter(SourceKey.IWARA)
        val registry = FakeRegistry(
            listOf(pixiv, gelbooru, hiddenCreator),
            sources = setOf(SourceKey.PIXIV, SourceKey.GELBOORU),
        )

        val browsing = registry.creatorBrowsing(setOf(SourceKey.PIXIV, SourceKey.GELBOORU, SourceKey.IWARA))

        assertEquals(
            listOf(true, false, false),
            listOf(SourceKey.PIXIV, SourceKey.GELBOORU, SourceKey.IWARA).map { it in browsing },
        )
        assertEquals(false, SourceKey.PIXIV in registry.creatorBrowsing(setOf(SourceKey.GELBOORU)))
    }
}

private class CreatorAdapter(sourceKey: SourceKey) :
    SourceAdapter by FakeSourceAdapter(sourceKey),
    CreatorPostsSourceAdapter {
    override suspend fun searchCreatorPosts(
        creator: CreatorProfile,
        pageToken: String?,
    ): Page<Post> = Page(emptyList(), null)
}
