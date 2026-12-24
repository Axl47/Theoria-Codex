package com.theoriacodex.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.theoriacodex.app.checks.savedSearchChecker
import com.theoriacodex.app.codex.FOLLOWED_CODEX_ID
import com.theoriacodex.app.codex.SAVED_SEARCHES_CODEX_ID
import com.theoriacodex.app.codex.SavedMarks
import com.theoriacodex.app.codex.markSavedSearchPostsSeen
import com.theoriacodex.app.codex.savedNewPosts
import com.theoriacodex.app.codex.savedUnseenPosts
import com.theoriacodex.app.creator.state.CreatorUiState
import com.theoriacodex.app.di.DataDependencies
import com.theoriacodex.app.ui.components.SeenPosts
import com.theoriacodex.app.ui.components.SeenPostsReport
import com.theoriacodex.app.ui.components.codexFeedFabContext
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.data.repository.CardMarks
import com.theoriacodex.data.repository.CreatorFollowsRepository
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.data.repository.markKey
import com.theoriacodex.domain.model.AccountFeed
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.withCopies
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

@Composable
internal fun NewPostsCheckEffect(shell: TheoriaShell) {
    val follows = shell.owners.follows
    val searches = remember(shell) { savedSearchChecker(shell.container) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(follows, searches, lifecycle) {
        withFrameNanos {}
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val now = System.currentTimeMillis()
            launch { searches.checkIfStale(now) }
            try {
                follows.refreshIfStale(now)
                awaitCancellation()
            } finally {
                follows.cancelAutomaticRefresh()
            }
        }
    }
}

internal suspend fun DataDependencies.markFeedPostsSeen(decided: Set<PostId>, copies: Map<PostId, Set<PostId>>, creatorPage: CreatorUiState? = null) {
    val page = creatorPage?.takeIf { it.selectedFeed == AccountFeed.UPLOADS }
    val shownKeys = page?.members.orEmpty().mapTo(mutableSetOf(), CreatorProfile::followKey)
    val followed = if (page == null) emptyList() else settingsRepository.observeSettings().first().followedCreators
        .map { it.creator }.filter { it.followKey() in shownKeys }
    seenPosts.show(decided)
    markPostsSeen(decided.withCopies(copies), followed, page?.suppliers?.takeIf { page.merged })
}

private val newPostCodexIds = setOf(FOLLOWED_CODEX_ID, SAVED_SEARCHES_CODEX_ID)

internal class NewPostsSeen(
    private val seen: SeenPosts,
    private val keys: Set<String>,
    private val members: List<CreatorProfile>,
    private val suppliers: Map<PostId, Set<String>>? = null,
    private val copies: Map<PostId, Set<PostId>> = emptyMap(),
    private val mark: suspend (Set<PostId>, List<CreatorProfile>, Map<PostId, Set<String>>?) -> Unit,
) {
    private val cards = CardMarks(copies, keys)

    val following: Boolean get() = members.isNotEmpty()

    val onSeen = SeenPostsReport(seen) { shown -> mark(shown.withCopies(copies), members, suppliers) }

    fun among(posts: List<Post>, withFollowed: Boolean = true): Set<PostId> {
        val sources = members.mapTo(mutableSetOf(), CreatorProfile::source).takeIf { withFollowed }.orEmpty()
        return posts.mapNotNullTo(mutableSetOf()) { post -> post.id.takeIf { cards.tracked(it) || it.source in sources } }
    }

    fun forCopies(record: Map<PostId, Set<PostId>>): NewPostsSeen =
        if (record == copies) this else NewPostsSeen(seen, keys, members, suppliers, record, mark)

    fun forMembers(shown: List<CreatorProfile>, suppliedBy: Map<PostId, Set<String>>? = null): NewPostsSeen {
        val shownKeys = shown.mapTo(mutableSetOf(), CreatorProfile::followKey)
        val bound = members.filter { it.followKey() in shownKeys }
        return if (bound == members && suppliedBy == suppliers) this else NewPostsSeen(seen, keys, bound, suppliedBy, copies, mark)
    }
}

@Composable
internal fun rememberCollectionNewPostsSeen(data: DataDependencies, codexId: String, copies: Map<PostId, Set<PostId>>): NewPostsSeen? =
    if (codexId in newPostCodexIds) rememberNewPostsSeen(data, copies = copies) else null

@Composable
internal fun rememberNewPostsSeen(
    data: DataDependencies,
    followed: List<CreatorProfile> = emptyList(),
    copies: Map<PostId, Set<PostId>> = emptyMap(),
): NewPostsSeen {
    val keys = rememberSavedMarks(data, emptySet(), ::savedUnseenPosts)
    return remember(data, followed, keys, copies) {
        NewPostsSeen(data.seenPosts, keys, followed, copies = copies) { seen, members, suppliers -> data.markPostsSeen(seen, members, suppliers) }
    }
}

private suspend fun DataDependencies.markPostsSeen(
    seen: Set<PostId>,
    followed: List<CreatorProfile> = emptyList(),
    suppliers: Map<PostId, Set<String>>? = null,
) {
    CreatorFollowsRepository(settingsRepository).markSeen(seen, followed, suppliers)
    uiRestoreRepository.markSavedSearchPostsSeen(seen.mapTo(mutableSetOf(), PostId::markKey))
}

internal suspend fun DataDependencies.markViewedNewPost(post: Post, session: ViewerSession?, feedCopies: Map<PostId, Set<PostId>> = emptyMap()) {
    val opened = seenPosts.open(post.id, session?.context?.queryHash.orEmpty())
    markPostsSeen(opened.withCopies(session?.foldedCopies.orEmpty()).withCopies(feedCopies))
}

private class OpenedNewPosts(val marks: SavedMarks) : ViewModel()

@Composable
internal fun rememberCardMarks(
    data: DataDependencies,
    codexId: String,
    copies: Map<PostId, Set<PostId>>,
    marks: SavedMarks,
    mirrors: Map<PostId, Set<PostId>> = emptyMap(),
    live: Boolean = false,
): CardMarks {
    if (live) return remember(codexId, copies, marks, mirrors) { CardMarks(copies, marks.news[codexId].orEmpty(), marks.seen, mirrors) }
    val opened = viewModel(key = "opened-new-posts:$codexId") { OpenedNewPosts(marks) }.marks
    val viewed = data.seenPosts.opened.collectAsStateWithLifecycle().value[codexFeedFabContext(codexId)].orEmpty()
    return remember(codexId, copies, opened, viewed, mirrors) {
        CardMarks(copies, opened.news[codexId].orEmpty(), opened.seen + viewed.map(PostId::markKey), mirrors)
    }
}

@Composable
internal fun rememberSavedNewPosts(data: DataDependencies): Map<String, Set<String>> =
    rememberSavedMarks(data, emptyMap(), ::savedNewPosts)

@Composable
private fun <T> rememberSavedMarks(data: DataDependencies, none: T, marksOf: (List<FollowedCreator>, Collection<NewPostMarks>) -> T): T =
    remember(data) {
        combine(
            data.settingsRepository.observeSettings(),
            data.savedSearches.observeSavedSearches(),
            data.uiRestoreRepository.observeSavedSearchNewPosts(),
        ) { settings, searches, news ->
            val saved = searches.mapTo(mutableSetOf()) { it.id }
            marksOf(settings.followedCreators, news.marks.filterKeys { it in saved }.values)
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
    }.collectAsStateWithLifecycle(none).value
