package com.theoriacodex.app.related

import com.theoriacodex.app.post.FileMirrorIndex
import com.theoriacodex.app.search.TagCountCoordinator
import com.theoriacodex.app.source.PostResolutionFlights
import com.theoriacodex.domain.adapter.MAX_RELATED_POST_CANDIDATES
import com.theoriacodex.domain.adapter.RelatedPostsSourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.model.MediaFilter
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.PictureTags
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

interface RelatedPostsLoading {
    fun supports(source: SourceKey): Boolean
    suspend fun load(seed: Post): List<Post>
    fun within(media: MediaFilter): RelatedPostsLoading = this
}

class RelatedPostsLoader(
    private val registry: SourceAdapterRegistry,
    tagCounts: TagCountCoordinator,
    private val fileMirrors: FileMirrorIndex = FileMirrorIndex(),
    pictures: PictureTags = PictureTags.None,
    resolutions: PostResolutionFlights = PostResolutionFlights(),
) : RelatedPostsLoading {
    private val rareTags = RareTagSearch(registry, tagCounts, pictures, resolutions)

    override fun supports(source: SourceKey): Boolean = registry.adapterFor(source) != null

    override fun within(media: MediaFilter): RelatedPostsLoading = object : RelatedPostsLoading by this {
        override suspend fun load(seed: Post): List<Post> = load(seed, media)
    }

    override suspend fun load(seed: Post): List<Post> = load(seed, MediaFilter.ANY)

    private suspend fun load(seed: Post, media: MediaFilter): List<Post> = withContext(Dispatchers.Default) {
        val adapter = registry.adapterFor(seed.id.source) ?: return@withContext emptyList()
        val candidates = if (adapter is RelatedPostsSourceAdapter) {
            adapter.relatedPosts(seed.id, MAX_RELATED_POST_CANDIDATES)
        } else {
            rareTags.posts(adapter, seed, media)
        }
        candidates
            .asSequence()
            .filter { post -> post.id.source == seed.id.source && post.id != seed.id }
            .distinctBy(Post::id)
            .take(MAX_RELATED_POST_CANDIDATES)
            .toList()
            .also(fileMirrors::learn)
    }
}

object UnsupportedRelatedPostsLoader : RelatedPostsLoading {
    override fun supports(source: SourceKey): Boolean = false
    override suspend fun load(seed: Post): List<Post> = emptyList()
}

val LocalRelatedPostsSupport = staticCompositionLocalOf<(SourceKey) -> Boolean> { { false } }

val LocalLibraryLikenessReady = compositionLocalOf { false }

@Composable
fun similarTrailAvailable(source: SourceKey): Boolean = LocalRelatedPostsSupport.current(source) || LocalLibraryLikenessReady.current
