package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.isVideoMediaRef
import com.theoriacodex.app.source.PostResolutionFlights
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.VideoQuality
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

class ViewerOpenWarmup(
    private val resolutions: PostResolutionFlights,
    private val resolve: suspend (PostId) -> Post?,
    private val warm: (VideoPlaybackRequest) -> Unit,
    scope: CoroutineScope,
) {
    private val work = scope + Dispatchers.Default

    fun onPress(post: Post) {
        work.launch {
            val known = resolutions.cached(post.id)
            if (known == null && requiresLazyMediaResolution(post)) resolutions.resolveAhead(post.id, work) { resolve(post.id) }
            warmFirstVideo(known ?: post)
        }
    }

    private fun warmFirstVideo(post: Post) {
        val media = (post.media + listOfNotNull(post.full)).firstOrNull(::isVideoMediaRef) ?: return
        media.viewerPlayback(post.id.source, VideoQuality.AUTO, metered = false)?.let(warm)
    }
}
