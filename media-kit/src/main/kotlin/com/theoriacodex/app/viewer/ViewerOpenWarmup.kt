package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.isVideoMediaRef
import com.theoriacodex.app.media.postMediaItems
import com.theoriacodex.app.source.PostResolutionFlights
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.VideoQuality
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

class ViewerOpenWarmup(
    private val resolutions: PostResolutionFlights,
    private val resolve: suspend (PostId) -> Post?,
    private val quality: suspend () -> VideoQuality,
    private val warm: (VideoPlaybackRequest) -> Unit,
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val work = scope + dispatcher

    fun onPress(post: Post) {
        work.launch {
            val known = resolutions.cached(post.id)
            if (known != null || !listsStandInVideo(post)) warmFirstPage(known ?: post)
            if (known != null || !requiresLazyMediaResolution(post)) return@launch
            resolutions.resolveWithin(post.id, PRESS_RESOLUTION_WAIT_MS, work) { resolve(post.id) }?.let { warmFirstPage(it) }
        }
    }

    private suspend fun warmFirstPage(post: Post) {
        val media = postMediaItems(post).firstOrNull()?.takeIf(::isVideoMediaRef) ?: return
        media.viewerPlayback(post.id.source, quality(), metered = false)?.let(warm)
    }
}

private const val PRESS_RESOLUTION_WAIT_MS = 15_000L
