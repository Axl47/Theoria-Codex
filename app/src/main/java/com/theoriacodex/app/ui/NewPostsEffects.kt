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
import com.theoriacodex.app.codex.absorbSavedSearchPosts
import com.theoriacodex.app.codex.markSavedSearchPostsSeen
import com.theoriacodex.app.codex.savedNewPosts
import com.theoriacodex.app.di.DataDependencies
import com.theoriacodex.app.statistics.statisticsCodexId
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.data.repository.CreatorFollowsRepository
import com.theoriacodex.data.repository.markShownMembers
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.data.repository.markKey
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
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

internal fun newPostsSeenHandler(data: DataDependencies, codexId: String, everywhere: Boolean = false): (suspend (Set<PostId>) -> Unit)? =
    if (codexId !in newPostCodexIds) null else { seen ->
        val keys = seen.mapTo(mutableSetOf()) { it.markKey() }
        if (everywhere) data.markKeysSeen(keys) else data.markNewPostsSeen(codexId, keys)
    }

internal fun newPostsDecisionHandler(data: DataDependencies, codexId: String): (suspend (Set<PostId>) -> Unit)? =
    newPostsSeenHandler(data, codexId, everywhere = true)

private val newPostCodexIds = setOf(FOLLOWED_CODEX_ID, SAVED_SEARCHES_CODEX_ID)

internal class NewPostsSeen(
    private val keys: Set<String>,
    private val members: List<CreatorProfile>,
    private val mark: suspend (Set<PostId>, List<CreatorProfile>) -> Unit,
) {
    val following: Boolean get() = members.isNotEmpty()

    val onSeen: suspend (Set<PostId>) -> Unit = { seen -> mark(seen, members) }

    fun among(posts: List<Post>, withFollowed: Boolean = true): Set<PostId> {
        val sources = members.mapTo(mutableSetOf(), CreatorProfile::source).takeIf { withFollowed }.orEmpty()
        return posts.mapNotNullTo(mutableSetOf()) { post -> post.id.takeIf { it.markKey() in keys || it.source in sources } }
    }

    fun forMembers(shown: List<CreatorProfile>): NewPostsSeen {
        val shownKeys = shown.mapTo(mutableSetOf(), CreatorProfile::followKey)
        val bound = members.filter { it.followKey() in shownKeys }
        return if (bound == members) this else NewPostsSeen(keys, bound, mark)
    }
}

@Composable
internal fun rememberNewPostsSeen(data: DataDependencies, followed: List<CreatorProfile> = emptyList()): NewPostsSeen {
    val keys = rememberSavedNewPosts(data).values.flatMapTo(mutableSetOf()) { it }
    return remember(data, followed, keys) { NewPostsSeen(keys, followed) { seen, members -> data.markPostsSeen(seen, members) } }
}

private suspend fun DataDependencies.markPostsSeen(seen: Set<PostId>, followed: List<CreatorProfile>) {
    if (followed.isNotEmpty()) CreatorFollowsRepository(settingsRepository).markShownMembers(followed, seen)
    markKeysSeen(seen.mapTo(mutableSetOf()) { it.markKey() })
}

private suspend fun DataDependencies.markKeysSeen(keys: Set<String>) = newPostCodexIds.forEach { markNewPostsSeen(it, keys) }

private suspend fun DataDependencies.markNewPostsSeen(codexId: String, shown: Set<String>) {
    when (codexId) {
        FOLLOWED_CODEX_ID -> CreatorFollowsRepository(settingsRepository).markSeen(shown)
        SAVED_SEARCHES_CODEX_ID -> uiRestoreRepository.markSavedSearchPostsSeen(shown)
    }
}

internal suspend fun DataDependencies.markViewedNewPost(post: Post, session: ViewerSession?) {
    val key = post.id.markKey()
    newPostsCollection(session?.context)?.let { collection ->
        viewedNewPosts.update { viewed -> viewed + (collection to viewed[collection].orEmpty() + key) }
    }
    markKeysSeen(setOf(key))
}

@Composable
internal fun AbsorbedMarksEffect(data: DataDependencies, codexId: String, absorbed: Map<PostId, Post>) {
    val unread = rememberSavedNewPosts(data)[codexId].orEmpty()
    val pending = remember(absorbed, unread) { absorbed.keys.any { it.markKey() in unread } }
    LaunchedEffect(absorbed, pending) {
        if (!pending) return@LaunchedEffect
        when (codexId) {
            FOLLOWED_CODEX_ID -> CreatorFollowsRepository(data.settingsRepository).absorb(absorbed)
            SAVED_SEARCHES_CODEX_ID -> data.uiRestoreRepository.absorbSavedSearchPosts(absorbed)
        }
    }
}

private class OpenedNewPosts(val markKeys: Set<String>) : ViewModel()

@Composable
internal fun rememberNewPostMarkers(
    data: DataDependencies,
    codexId: String,
    posts: List<Post>,
    live: Boolean = false,
    newOnOpen: () -> Set<String>,
): Set<PostId> {
    if (live) {
        val current = newOnOpen()
        return remember(posts, current) { posts.markedBy(current, emptySet()) }
    }
    val opened = viewModel(key = "opened-new-posts:$codexId") { OpenedNewPosts(newOnOpen()) }.markKeys
    val viewed = data.viewedNewPosts.collectAsStateWithLifecycle().value[codexId].orEmpty()
    return remember(posts, opened, viewed) { posts.markedBy(opened, viewed) }
}

private fun List<Post>.markedBy(marked: Set<String>, viewed: Set<String>): Set<PostId> =
    if (marked.isEmpty()) emptySet()
    else mapNotNullTo(mutableSetOf()) { post -> post.id.takeIf { id -> id.markKey().let { it in marked && it !in viewed } } }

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
