package com.theoriacodex.app.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import com.theoriacodex.domain.model.ImageRef

internal data class ViewerNextEpisode(val media: ImageRef, val streamLabel: String?)

internal fun ViewerFrame.nextEpisodeAfter(postPage: Int): ViewerNextEpisode? {
    if (!watching || uiState.controls.playback.completed) return null
    val media = navigation.pages.getOrNull(postPage + 1)?.media?.singleOrNull()?.takeIf { it.ref.streams.isNotEmpty() } ?: return null
    return ViewerNextEpisode(media.ref, uiState.controls.episode.streamLabelFor(media.key))
}

@Composable
internal fun ViewerQueuedEpisode(state: ViewerVideoState, next: VideoPlaybackRequest?) {
    val pool = LocalContext.current.videoPlaybackInfrastructure().viewerVideoPlayerPool
    LaunchedEffect(state.player, next) {
        state.lease?.let { pool.queueNext(it, next) }
    }
}
