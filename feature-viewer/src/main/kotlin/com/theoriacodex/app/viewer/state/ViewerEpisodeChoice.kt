package com.theoriacodex.app.viewer.state

import com.theoriacodex.app.viewer.viewerStream
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream

data class ViewerEpisodeChoice(
    val streamLabel: String? = null,
    val subtitle: ViewerSubtitleChoice? = null,
    val audioLabel: String? = null,
    val subtitleDelayMs: Long = 0L,
    val episodeStreams: Map<ViewerMediaKey, ViewerEpisodeStream> = emptyMap(),
) {
    fun streamLabelFor(media: ViewerMediaKey?): String? = episodeStreams[media]?.label ?: streamLabel

    fun streamFor(media: ViewerMediaKey, ref: ImageRef): MediaStream? = ref.viewerStream(streamLabelFor(media))

    fun pickedStream(media: ViewerMediaKey?): String? = episodeStreams[media]?.takeIf { it.pickedByHand }?.label
}

data class ViewerEpisodeStream(val label: String, val pickedByHand: Boolean)

sealed interface ViewerSubtitleChoice {
    data object Off : ViewerSubtitleChoice
    data class Track(val label: String) : ViewerSubtitleChoice
}
