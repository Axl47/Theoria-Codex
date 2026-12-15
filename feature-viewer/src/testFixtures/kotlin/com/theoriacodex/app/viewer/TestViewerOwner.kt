package com.theoriacodex.app.viewer

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.theoriacodex.app.comments.CommentsLoading
import com.theoriacodex.app.comments.UnsupportedCommentsLoader
import com.theoriacodex.app.media.admission.MediaAdmission
import com.theoriacodex.app.viewer.state.ViewerPrefetchOutcome
import com.theoriacodex.app.viewer.state.ViewerPrefetchResult
import com.theoriacodex.domain.model.ViewerPlaybackMode
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlin.coroutines.ContinuationInterceptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.flow

fun testViewerOwner(
    savedStateHandle: SavedStateHandle = SavedStateHandle(),
    postResolver: ViewerPostResolver = singlePostResolver { _, _ -> null },
    mediaPrefetcher: ViewerMediaPrefetcher = ViewerMediaPrefetcher { _, _, _, _, _ ->
        ViewerPrefetchResult(ViewerPrefetchOutcome.SKIPPED)
    },
    scopeOverride: CoroutineScope? = null,
    playbackModeProvider: () -> ViewerPlaybackMode = { ViewerPlaybackMode.LOOP },
    commentsLoader: CommentsLoading = UnsupportedCommentsLoader,
    admission: MediaAdmission = MediaAdmission(),
    queue: ViewerQueue = ViewerQueue(),
): ViewerViewModel = ViewerViewModel(
    savedStateHandle = savedStateHandle,
    postResolver = postResolver,
    mediaPrefetcher = mediaPrefetcher,
    playbackModeProvider = playbackModeProvider,
    scopeOverride = scopeOverride,
    commentsLoader = commentsLoader,
    admission = admission,
    queue = queue,
).also { owner ->
    check(scopeOverride != null || owner.viewModelScope.coroutineContext[ContinuationInterceptor] != null) {
        "Without a main dispatcher the Viewer's lookups run on background threads and race the test: pass scopeOverride"
    }
}

fun singlePostResolver(resolve: suspend (session: ViewerSessionIdentity, postId: PostId) -> Post?) =
    ViewerPostResolver { session, postId -> flow { emit(resolve(session, postId)) } }
