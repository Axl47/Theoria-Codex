package com.theoriacodex.app.viewer.state

import com.theoriacodex.app.viewer.viewerStream
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream

internal fun ViewerPageState.receivesLateStreams(replacement: ViewerPageState, recovered: Boolean): Boolean =
    !recovered && resolution.status == ViewerResolutionStatus.RESOLVED && media.any { it.ref.streams.isNotEmpty() } &&
        replacement.media.any { it.ref.streams.isNotEmpty() }

internal fun ViewerUiState.withLateStreams(pageIndex: Int, previous: ViewerPageState, replacement: ViewerPageState): ViewerUiState {
    val page = replacement.copy(
        media = replacement.media.map { media -> previous.media.firstOrNull { it.key == media.key }?.let { media.copy(loadGeneration = it.loadGeneration, ready = it.ready) } ?: media },
        resolution = previous.resolution,
    )
    val pages = pages.toMutableList().also { it[pageIndex] = page }
    if (pageIndex != currentPageIndex) return copy(pages = pages)
    val key = previous.selectedMedia?.key ?: return copy(pages = pages)
    val episode = controls.episode
    val playing = previous.selectedMedia?.ref?.viewerStream(episode.streamLabelFor(key))
    val kept = page.selectedMedia?.ref?.sameStreamAs(playing)
    if (kept == null || page.selectedMedia?.ref?.viewerStream(episode.streamLabelFor(key)) == kept) return copy(pages = pages)
    val pinned = ViewerEpisodeStream(kept.label, pickedByHand = episode.episodeStreams[key]?.pickedByHand == true)
    return copy(pages = pages, controls = controls.copy(episode = episode.copy(episodeStreams = episode.episodeStreams + (key to pinned))))
}

private fun ImageRef.sameStreamAs(stream: MediaStream?) =
    stream?.let { playing -> streams.firstOrNull { it.copy(label = playing.label) == playing } }
