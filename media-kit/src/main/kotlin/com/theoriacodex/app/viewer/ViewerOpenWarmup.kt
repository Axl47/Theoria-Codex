package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.isVideoMediaRef
import com.theoriacodex.app.media.postMediaItems
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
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
    private val savedPages: suspend (PostId) -> List<Int>,
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val work = scope + dispatcher

    fun onPress(post: Post) {
        if (listsStandInVideo(post, mediaLookup())) return
        val items = postMediaItems(post)
        if (items.none(::isVideoMediaRef)) return
        val warm = capture() ?: return
        work.launch {
            val saved = runCatchingPreservingCancellation { savedPages(post.id) }.getOrDefault(emptyList())
            val videos = (saved + 0).distinct().mapNotNull(items::getOrNull).filter(::isVideoMediaRef)
            if (videos.isEmpty()) return@launch
            val videoQuality = quality()
            videos.forEach { video -> video.viewerPlayback(post.id.source, videoQuality, metered = false)?.let(warm) }
        }
    }
}
