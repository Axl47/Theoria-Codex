package com.theoriacodex.app.viewer.state

import com.theoriacodex.app.viewer.viewerStream
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream

internal fun ViewerPageState.receivesLateStreams(replacement: ViewerPageState, recovered: Boolean): Boolean =
    !recovered && resolution.status == ViewerResolutionStatus.RESOLVED && media.any { it.ref.streams.isNotEmpty() } &&
        replacement.media.any { it.ref.streams.isNotEmpty() }

internal fun ViewerUiState.withLateStreams(pageIndex: Int, previous: ViewerPageState, replacement: ViewerPageState): ViewerUiState {
    val page = replacement.copy(
        media = replacement.media.map { media ->
            previous.media.firstOrNull { it.key == media.key }
                ?.let { media.copy(ref = media.ref.keepingLabelsOf(it.ref), loadGeneration = it.loadGeneration, ready = it.ready, showsPreviewFallback = it.showsPreviewFallback, failure = it.failure) } ?: media
        },
        resolution = previous.resolution,
    )
    val pages = pages.toMutableList().also { it[pageIndex] = page }
    val key = previous.selectedMedia?.key
    if (pageIndex != currentPageIndex || key == null) return copy(pages = pages)
    val episode = controls.episode
    val before = previous.selectedMedia?.ref
    val after = page.selectedMedia?.ref
    val playing = before?.viewerStream(episode.streamLabelFor(key)) ?: return copy(pages = pages)
    val pickedByHand = episode.episodeStreams[key]?.pickedByHand == true
    val failed = mediaError != null && mediaError.mediaKey.let { it == null || it == key }
    val joined = after?.streams?.firstOrNull { stream -> before.streams.none { it.label == stream.label } }
    if (failed && !pickedByHand && joined != null) {
        return copy(pages = pages, mediaError = null).withoutCurrentFailure().copy(
            controls = controls.copy(
                episode = episode.copy(episodeStreams = episode.episodeStreams + (key to ViewerEpisodeStream(joined.label, pickedByHand = false))),
                playback = controls.playback.copy(playing = controls.playback.available),
            ),
        )
    }
    if (after?.viewerStream(episode.streamLabelFor(key))?.label == playing.label) return copy(pages = pages)
    val pinned = ViewerEpisodeStream(playing.label, pickedByHand = pickedByHand)
    return copy(pages = pages, controls = controls.copy(episode = episode.copy(episodeStreams = episode.episodeStreams + (key to pinned))))
}

private fun ImageRef.keepingLabelsOf(previous: ImageRef): ImageRef {
    val unclaimed = previous.streams.toMutableList()
    val kept = streams.map { stream -> unclaimed.firstOrNull { it.copy(label = stream.label) == stream }?.also(unclaimed::remove)?.label }
    val taken = kept.filterNotNullTo(HashSet())
    val labels = streams.mapIndexed { index, stream ->
        kept[index] ?: generateSequence(1) { it + 1 }.map { count -> if (count == 1) stream.label else "${stream.label} ($count)" }.first(taken::add)
    }
    return copy(streams = streams.zip(labels) { stream: MediaStream, label -> stream.copy(label = label) })
}
