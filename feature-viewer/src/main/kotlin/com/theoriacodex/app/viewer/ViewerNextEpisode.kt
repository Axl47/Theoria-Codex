package com.theoriacodex.app.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import com.theoriacodex.app.viewer.state.ViewerMediaKey
import com.theoriacodex.app.viewer.state.ViewerSubtitleChoice
import com.theoriacodex.app.viewer.state.ViewerUiState
import com.theoriacodex.app.viewer.state.completionTarget
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.playable

internal data class ViewerNextEpisode(val key: ViewerMediaKey, val media: ImageRef, val streamLabel: String?, val rollsOn: Boolean)

internal fun ViewerFrame.nextEpisodeAfter(postPage: Int): ViewerNextEpisode? {
    if (!watching || uiState.controls.playback.completed) return null
    val media = navigation.pages.getOrNull(postPage + 1)?.media?.singleOrNull()?.takeIf { it.ref.streams.isNotEmpty() } ?: return null
    val stream = uiState.controls.episode.streamFor(media.key, media.ref)
    return ViewerNextEpisode(media.key, media.ref, stream?.label, uiState.rollsOn(into = media.key, stream))
}

internal fun ViewerUiState.rollsOn(into: ViewerMediaKey, stream: MediaStream?): Boolean =
    controls.episode.audioLabel == null && controls.episode.subtitle !is ViewerSubtitleChoice.Track &&
        stream?.audioTracks.orEmpty().playable().isEmpty() && completionTarget() == into

@Composable
internal fun ViewerQueuedEpisode(state: ViewerVideoState, next: VideoPlaybackRequest?, rollsOn: Boolean) {
    val pool = LocalContext.current.videoPlaybackInfrastructure().viewerVideoPlayerPool
    LaunchedEffect(state.lease, next, rollsOn) {
        state.lease?.let { pool.queueNext(it, next, rollsOn) }
    }
}
