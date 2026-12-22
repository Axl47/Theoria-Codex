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
import com.theoriacodex.app.creator.state.CreatorUiState
import com.theoriacodex.app.di.DataDependencies
import com.theoriacodex.app.statistics.statisticsCodexId
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.data.repository.CardMarks
import com.theoriacodex.data.repository.CreatorFollowsRepository
import com.theoriacodex.data.repository.markShownMembers
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.data.repository.markKey
import com.theoriacodex.domain.model.AccountFeed
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.withCopies
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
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

internal fun newPostsDecisionHandler(data: DataDependencies, codexId: String, copies: Map<PostId, Set<PostId>>): (suspend (Set<PostId>) -> Unit)? =
    if (codexId !in newPostCodexIds) null else { decided -> data.markPostsSeen(decided.withCopies(copies)) }

internal suspend fun DataDependencies.markFeedPostsSeen(decided: Set<PostId>, copies: Map<PostId, Set<PostId>>, creatorPage: CreatorUiState?) {
    val page = creatorPage?.takeIf { it.selectedFeed == AccountFeed.UPLOADS }
    val shownKeys = page?.members.orEmpty().mapTo(mutableSetOf(), CreatorProfile::followKey)
    val followed = if (page == null) emptyList() else settingsRepository.observeSettings().first().followedCreators
        .map { it.creator }.filter { it.followKey() in shownKeys }
    markPostsSeen(decided.withCopies(copies), followed, page?.suppliers?.takeIf { page.merged })
}

private val newPostCodexIds = setOf(FOLLOWED_CODEX_ID, SAVED_SEARCHES_CODEX_ID)

internal class NewPostsSeen(
    private val keys: Set<String>,
    private val members: List<CreatorProfile>,
    private val suppliers: Map<PostId, Set<String>>? = null,
    private val copies: Map<PostId, Set<PostId>> = emptyMap(),
    private val mark: suspend (Set<PostId>, List<CreatorProfile>, Map<PostId, Set<String>>?) -> Unit,
) {
    private val cards = CardMarks(copies, keys)

    val following: Boolean get() = members.isNotEmpty()

    val onSeen: suspend (Set<PostId>) -> Unit = { seen -> mark(seen.withCopies(copies), members, suppliers) }

    fun among(posts: List<Post>, withFollowed: Boolean = true): Set<PostId> {
        val sources = members.mapTo(mutableSetOf(), CreatorProfile::source).takeIf { withFollowed }.orEmpty()
        return posts.mapNotNullTo(mutableSetOf()) { post -> post.id.takeIf { cards.tracked(it) || it.source in sources } }
    }

    fun forCopies(record: Map<PostId, Set<PostId>>): NewPostsSeen =
        if (record == copies) this else NewPostsSeen(keys, members, suppliers, record, mark)

    fun forMembers(shown: List<CreatorProfile>, suppliedBy: Map<PostId, Set<String>>? = null): NewPostsSeen {
        val shownKeys = shown.mapTo(mutableSetOf(), CreatorProfile::followKey)
        val bound = members.filter { it.followKey() in shownKeys }
        return if (bound == members && suppliedBy == suppliers) this else NewPostsSeen(keys, bound, suppliedBy, copies, mark)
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
    val keys = rememberSavedNewPosts(data).values.flatMapTo(mutableSetOf()) { it }
    return remember(data, followed, keys, copies) {
        NewPostsSeen(keys, followed, copies = copies) { seen, members, suppliers -> data.markPostsSeen(seen, members, suppliers) }
    }
}

private suspend fun DataDependencies.markPostsSeen(
    seen: Set<PostId>,
    followed: List<CreatorProfile> = emptyList(),
    suppliers: Map<PostId, Set<String>>? = null,
) {
    if (followed.isNotEmpty()) CreatorFollowsRepository(settingsRepository).markShownMembers(followed, seen, suppliers)
    markKeysSeen(seen.mapTo(mutableSetOf()) { it.markKey() })
}

private suspend fun DataDependencies.markKeysSeen(keys: Set<String>) {
    CreatorFollowsRepository(settingsRepository).markSeen(keys)
    uiRestoreRepository.markSavedSearchPostsSeen(keys)
}

internal suspend fun DataDependencies.markViewedNewPost(post: Post, session: ViewerSession?, feedCopies: Map<PostId, Set<PostId>> = emptyMap()) {
    val keys = setOf(post.id).withCopies(session?.foldedCopies.orEmpty()).withCopies(feedCopies).mapTo(mutableSetOf(), PostId::markKey)
    newPostsCollection(session?.context)?.let { collection ->
        viewedNewPosts.update { viewed -> viewed + (collection to viewed[collection].orEmpty() + keys) }
    }
    markKeysSeen(keys)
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
    val viewed = data.viewedNewPosts.collectAsStateWithLifecycle().value[codexId].orEmpty()
    return remember(codexId, copies, opened, viewed, mirrors) {
        CardMarks(copies, opened.news[codexId].orEmpty(), opened.seen + viewed, mirrors)
    }
}

internal fun newPostsCollection(context: ViewerLaunchContext?): String? = statisticsCodexId(context)?.takeIf { it in newPostCodexIds }

@Composable
internal fun rememberSavedNewPosts(data: DataDependencies): Map<String, Set<String>> =
    remember(data) {
        combine(
            data.settingsRepository.observeSettings(),
            data.savedSearches.observeSavedSearches(),
            data.uiRestoreRepository.observeSavedSearchNewPosts(),
        ) { settings, searches, news ->
            val saved = searches.mapTo(mutableSetOf()) { it.id }
            savedNewPosts(settings.followedCreators, news.marks.filterKeys { it in saved }.values)
        }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(emptyMap()).value
