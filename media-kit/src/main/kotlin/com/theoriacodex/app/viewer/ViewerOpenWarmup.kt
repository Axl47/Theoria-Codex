package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.isVideoMediaRef
import com.theoriacodex.app.media.postMediaItems
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.VideoQuality
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

class ViewerOpenWarmup(
    private val mediaLookup: () -> MediaLookupSources,
    private val quality: suspend () -> VideoQuality,
    private val capture: () -> ((VideoPlaybackRequest) -> Unit)?,
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val work = scope + dispatcher

    fun onPress(post: Post) {
        if (listsStandInVideo(post, mediaLookup())) return
        val media = postMediaItems(post).firstOrNull()?.takeIf(::isVideoMediaRef) ?: return
        val warm = capture() ?: return
        work.launch { media.viewerPlayback(post.id.source, quality(), metered = false)?.let(warm) }
    }
}
