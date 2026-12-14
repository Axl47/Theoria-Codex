package com.theoriacodex.app.viewer

import com.theoriacodex.app.media.feedPreviewMedia
import com.theoriacodex.app.media.isPixivUgoiraPost
import com.theoriacodex.app.media.playbackLocation
import com.theoriacodex.app.media.postPlaybackMediaCandidate
import com.theoriacodex.app.media.withVideoQuality
import com.theoriacodex.app.source.requestHeaders
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.MediaTrack
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.VideoQuality

data class VideoPlaybackRequest(
    val location: String,
    val headers: Map<String, String>,
    val mime: String? = null,
    val subtitles: List<MediaTrack> = emptyList(),
    val audioTracks: List<MediaTrack> = emptyList(),
    val cache: Boolean = true,
)

fun ImageRef.viewerPlayback(
    source: SourceKey,
    quality: VideoQuality,
    metered: Boolean,
    height: Int? = null,
    streamLabel: String? = null,
): VideoPlaybackRequest? {
    val stream = viewerStream(streamLabel)
    if (localPath.isNullOrBlank() && stream != null) {
        return VideoPlaybackRequest(
            location = stream.url,
            headers = stream.headers,
            mime = stream.mime,
            subtitles = stream.subtitles,
            audioTracks = stream.audioTracks,
            cache = false,
        )
    }
    val selected = withVideoQuality(quality, metered, height)
    val location = selected.playbackLocation() ?: return null
    return VideoPlaybackRequest(location, source.requestHeaders(), mime = selected.mime)
}

fun ImageRef.feedPreviewPlayback(
    source: SourceKey,
    metered: Boolean,
): VideoPlaybackRequest? {
    val selected = feedPreviewMedia(metered)
    val location = selected.playbackLocation() ?: return null
    return VideoPlaybackRequest(location, source.requestHeaders(), mime = feedPreviewMime(location, selected.mime))
}

fun Post.feedPreviewPlayback(metered: Boolean): VideoPlaybackRequest? {
    if (isPixivUgoiraPost(this)) return null
    return postPlaybackMediaCandidate(this)?.ref?.feedPreviewPlayback(id.source, metered)
}

fun ImageRef.viewerStream(streamLabel: String?): MediaStream? =
    streams.firstOrNull { it.label == streamLabel } ?: streams.firstOrNull()
