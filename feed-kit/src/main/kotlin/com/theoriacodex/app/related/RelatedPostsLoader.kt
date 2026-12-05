package com.theoriacodex.app.related

import com.theoriacodex.app.post.FileMirrorIndex
import com.theoriacodex.domain.adapter.MAX_RELATED_POST_CANDIDATES
import com.theoriacodex.domain.adapter.RelatedPostsSourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

interface RelatedPostsLoading {
    fun supports(source: SourceKey): Boolean
    suspend fun load(seed: PostId): List<Post>
}

class RelatedPostsLoader(
    private val registry: SourceAdapterRegistry,
    private val fileMirrors: FileMirrorIndex = FileMirrorIndex(),
) : RelatedPostsLoading {
    override fun supports(source: SourceKey): Boolean {
        return registry.adapterFor(source) is RelatedPostsSourceAdapter
    }

    override suspend fun load(seed: PostId): List<Post> = withContext(Dispatchers.Default) {
        val adapter = registry.adapterFor(seed.source) as? RelatedPostsSourceAdapter ?: return@withContext emptyList()
        adapter.relatedPosts(seed, MAX_RELATED_POST_CANDIDATES)
            .asSequence()
            .filter { post -> post.id.source == seed.source && post.id != seed }
            .distinctBy(Post::id)
            .take(MAX_RELATED_POST_CANDIDATES)
            .toList()
            .also(fileMirrors::learn)
    }
}

object UnsupportedRelatedPostsLoader : RelatedPostsLoading {
    override fun supports(source: SourceKey): Boolean = false
    override suspend fun load(seed: PostId): List<Post> = emptyList()
}

val LocalRelatedPostsSupport = staticCompositionLocalOf<(SourceKey) -> Boolean> { { false } }

val LocalLibraryLikenessReady = compositionLocalOf { false }

@Composable
fun similarTrailAvailable(source: SourceKey): Boolean = LocalRelatedPostsSupport.current(source) || LocalLibraryLikenessReady.current
