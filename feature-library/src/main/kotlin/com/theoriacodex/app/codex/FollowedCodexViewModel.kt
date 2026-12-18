package com.theoriacodex.app.codex

import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.model.PostId
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.theoriacodex.app.post.FileMirrorIndex
import com.theoriacodex.app.related.RelatedPostsLoader
import com.theoriacodex.app.related.RelatedPostsLoading
import com.theoriacodex.app.related.UnsupportedRelatedPostsLoader
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.CacheRepository
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.domain.adapter.CreatorPostsSourceAdapter
import com.theoriacodex.domain.adapter.SourceAdapterRegistry
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class FollowedCodexViewModel(
    private val registry: SourceAdapterRegistry,
    private val cacheRepository: CacheRepository,
    relatedPostsLoader: RelatedPostsLoading = UnsupportedRelatedPostsLoader,
    private val fileMirrors: FileMirrorIndex = FileMirrorIndex(),
    private val providerContext: CoroutineContext = Dispatchers.Default,
    keptPage: KeptShelfPage = KeptShelfPage.None,
) : ViewModel(), LiveCodexFeedOwner {
    private val feed = LiveCodexFeedController<CreatorBranch>(viewModelScope,
        fetch = { branch, _ -> fetch(branch) },
        cacheCover = { post -> cacheRepository.cacheNamedThumbnail(FOLLOWED_CODEX_ID, post) },
        relatedPostsLoader = relatedPostsLoader,
        keptPage = keptPage,
        learnKept = fileMirrors::learn,
    )
    override val state = feed.state
    override val relatedState = feed.relatedState
    override val related = feed.related
    private var follows: List<FollowedCreator> = emptyList()
    private var availableSources: Set<SourceKey>? = null
    private var profileId: String? = null

    fun synchronize(
        selected: List<FollowedCreator>,
        available: Set<SourceKey>,
        sort: CodexSortMode = CodexSortMode.NEWEST_SAVED,
        usage: Map<String, CodexUsage> = emptyMap(),
        durations: Map<PostId, Long> = emptyMap(),
        profileId: String? = null,
    ) {
        feed.updateSort(sort, usage, durations)
        val identity = selected.map { it.membershipId to it.creator }
        if (identity == follows.map { it.membershipId to it.creator } && available == availableSources && profileId == this.profileId) return
        follows = selected
        availableSources = available
        this.profileId = profileId
        val key = profileId?.let { KeptShelfKey(it, selected.map { follow -> "${follow.membershipId}\t${follow.creator.followKey()}" }.sorted().joinToString("\n")) }
        feed.reset(follows.map(::CreatorBranch), key) { it.id.source in available }
    }

    override fun keptScrolled() = feed.keptScrolled()

    override fun refresh() = feed.reload(follows.map(::CreatorBranch))
    override fun loadMore() = feed.loadMore()
    override fun retry() = feed.retry(follows.map(::CreatorBranch))

    private suspend fun fetch(branch: CreatorBranch): CreatorBranch {
        return runCatchingExceptionsPreservingCancellation {
            val creator = branch.follow.creator
            check(creator.source in availableSources.orEmpty()) { "Source unavailable" }
            val adapter = registry.adapterFor(creator.source) as? CreatorPostsSourceAdapter
                ?: error("Creator browsing unavailable")
            val page = withTimeoutOrNull(15_000L) {
                withContext(providerContext) { adapter.searchCreatorPosts(creator, branch.nextPageToken) }
            }
                ?: error("Source timed out")
            fileMirrors.learn(page.items)
            branch.copy(
                posts = (branch.posts + page.items.filter { it.id.source == creator.source }).distinctBy(Post::id),
                nextPageToken = page.nextPageToken,
                exhausted = page.nextPageToken.isNullOrBlank(),
                error = null,
            )
        }.getOrElse { error ->
            branch.copy(error = error.message ?: "Could not load posts")
        }
    }

    private data class CreatorBranch(
        val follow: FollowedCreator,
        override val posts: List<Post> = emptyList(),
        val nextPageToken: String? = null,
        val exhausted: Boolean = false,
        override val error: String? = null,
    ) : LiveCodexBranch {
        override val id get() = follow.membershipId
        override val canLoadMore get() = !exhausted && error == null
    }

    companion object {
        fun factory(registry: SourceAdapterRegistry, cacheRepository: CacheRepository, fileMirrors: FileMirrorIndex, keptPage: KeptShelfPage) =
            viewModelFactory {
                initializer {
                    FollowedCodexViewModel(registry, cacheRepository, RelatedPostsLoader(registry, fileMirrors), fileMirrors, keptPage = keptPage)
                }
            }
    }
}
