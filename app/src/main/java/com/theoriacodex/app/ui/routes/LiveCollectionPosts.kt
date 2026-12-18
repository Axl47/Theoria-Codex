package com.theoriacodex.app.ui.routes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.theoriacodex.app.codex.CodexUsage
import com.theoriacodex.app.codex.LiveCodexFeedOwner
import com.theoriacodex.app.codex.rememberCodexPostDurations
import com.theoriacodex.app.codex.rememberCodexPostUsage
import com.theoriacodex.app.codex.rememberNewPostsReload
import com.theoriacodex.app.codex.rememberSortedCodexPosts
import com.theoriacodex.app.di.DataDependencies
import com.theoriacodex.app.media.MediaDurationStates
import com.theoriacodex.app.ui.rememberNewPostMarkers
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId

internal class LiveCollectionPosts(val posts: List<Post>, val newPostIds: Set<PostId>, val loading: Boolean)

@Composable
internal fun rememberLiveCollectionPosts(
    data: DataDependencies,
    codexId: String,
    profileId: String,
    owner: LiveCodexFeedOwner,
    marks: Collection<NewPostMarks>,
    sort: CodexSortMode,
    durationStates: MediaDurationStates,
    followNewMarks: Boolean,
    newOnOpen: () -> Set<String>,
    feedInputs: List<Any?>,
    synchronize: (usage: Map<String, CodexUsage>, durations: Map<PostId, Long>) -> Unit,
): LiveCollectionPosts {
    val usage = rememberCodexPostUsage(data.statisticsRepository, profileId, codexId, sort)
    val feed = owner.state.collectAsStateWithLifecycle().value
    val reloading = rememberNewPostsReload(owner, feed, marks, followNewMarks)
    val durations = rememberCodexPostDurations(feed.posts, sort, durationStates, codexId)
    LaunchedEffect(profileId, feedInputs, sort, usage, durations) {
        if (usage != null) synchronize(usage, durations)
    }
    val posts = rememberSortedCodexPosts(codexId, feed.posts, sort, usage, durations, profileId).orEmpty()
    val newPostIds = rememberNewPostMarkers(data, codexId, posts, live = followNewMarks, newOnOpen = newOnOpen)
    return LiveCollectionPosts(posts, newPostIds, loading = feed.loading || reloading)
}
