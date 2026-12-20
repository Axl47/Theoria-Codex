@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackGroup
import androidx.media3.exoplayer.ExoPlayer
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.MediaTrack
import com.theoriacodex.domain.model.SubtitleTuning
import com.theoriacodex.domain.model.uniqueLabels
import com.theoriacodex.domain.model.playable

data class PlaybackTrack(
    val id: String,
    val label: String,
    val selected: Boolean,
    val sideloadIndex: Int? = null,
)

data class PlaybackTracks(val subtitles: List<PlaybackTrack> = emptyList(), val audio: List<PlaybackTrack> = emptyList())

data class EpisodeClipTracks(
    val subtitles: Boolean = false,
    val subtitleIndex: Int? = null,
    val audioIndex: Int? = null,
    val streamAudioLabel: String? = null,
    val subtitleTuning: SubtitleTuning = SubtitleTuning(),
)

fun EpisodeClipTracks.movedTo(from: MediaStream, to: MediaStream): EpisodeClipTracks = copy(
    subtitleIndex = subtitleIndex?.let { sameTrackIndex(from.subtitles, to.subtitles, it) },
    audioIndex = audioIndex?.let { sameTrackIndex(from.audioTracks, to.audioTracks, it) },
)

private fun sameTrackIndex(from: List<MediaTrack>, to: List<MediaTrack>, index: Int): Int? {
    val source = from.playable()
    val track = source.getOrNull(index) ?: return null
    val before = source.indices.filter { source[it].label == track.label }
    val after = to.playable().withIndex().filter { it.value.label == track.label }.map { it.index }
    return if (before.size == after.size) after[before.indexOf(index)] else null
}

fun PlaybackTracks.clipTracks(subtitleTuning: SubtitleTuning): EpisodeClipTracks {
    val subtitle = subtitles.firstOrNull { it.selected }
    val audio = audio.firstOrNull { it.selected }
    return EpisodeClipTracks(
        subtitles = subtitle != null,
        subtitleIndex = subtitle?.sideloadIndex,
        audioIndex = audio?.sideloadIndex,
        streamAudioLabel = audio?.takeIf { it.sideloadIndex == null }?.label,
        subtitleTuning = subtitleTuning,
    )
}

fun Player.playbackTracks(): PlaybackTracks =
    PlaybackTracks(subtitles = tracksOf(C.TRACK_TYPE_TEXT), audio = tracksOf(C.TRACK_TYPE_AUDIO))

fun Player.selectSubtitle(id: String?) {
    val parameters = trackSelectionParameters.buildUpon()
    if (id == null) {
        trackSelectionParameters = parameters.clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        return
    }
    val override = overrideFor(C.TRACK_TYPE_TEXT, id) ?: return
    trackSelectionParameters = parameters.setOverrideForType(override).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
}

fun Player.selectAudio(id: String) {
    val override = overrideFor(C.TRACK_TYPE_AUDIO, id) ?: return
    trackSelectionParameters = trackSelectionParameters.buildUpon().setOverrideForType(override).build()
}

internal fun ExoPlayer.clearTrackChoices() {
    chooseTracks(null)
    trackSelectionParameters = trackSelectionParameters.buildUpon().clearOverrides().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
}

private const val TRACK_ID_SEPARATOR = '/'

private fun Player.tracksOf(type: Int): List<PlaybackTrack> {
    val separate = separateAudioLabels()?.labels
    val tracks = currentTracks.groups.filter { it.type == type }.flatMap { group ->
        val trackGroup = group.mediaTrackGroup
        val sideloadIndex = separateAudioIndex(trackGroup, separate) ?: sideloadedSubtitleIndex(trackGroup, separate)
        (0 until group.length).filter(group::isTrackSupported).map { track ->
            PlaybackTrack(
                id = "${trackGroup.id}$TRACK_ID_SEPARATOR$track",
                label = trackLabel(trackGroup, track, separate),
                selected = group.isTrackSelected(track),
                sideloadIndex = sideloadIndex,
            )
        }
    }
    return tracks.zip(uniqueTrackLabels(tracks.map { it.label })) { track, label -> track.copy(label = label) }
}

internal fun trackLabel(group: TrackGroup, track: Int, separateAudio: List<String>?): String =
    separateAudioIndex(group, separateAudio)?.let { separateAudio?.getOrNull(it) }
        ?: group.getFormat(track).let { it.label ?: it.language } ?: ""

internal fun uniqueTrackLabels(labels: List<String>): List<String> = uniqueLabels(labels) { "Track $it" }

private fun Player.overrideFor(type: Int, id: String): TrackSelectionOverride? {
    if (TRACK_ID_SEPARATOR !in id) return null
    val groupId = id.substringBeforeLast(TRACK_ID_SEPARATOR)
    val track = id.substringAfterLast(TRACK_ID_SEPARATOR).toIntOrNull() ?: return null
    val group = currentTracks.groups.firstOrNull { it.type == type && it.mediaTrackGroup.id == groupId } ?: return null
    return if (track in 0 until group.length) TrackSelectionOverride(group.mediaTrackGroup, track) else null
}

private fun Player.separateAudioLabels(): SeparateAudioLabels? = currentMediaItem?.localConfiguration?.tag as? SeparateAudioLabels

private fun sideloadedSubtitleIndex(group: TrackGroup, separateAudio: List<String>?): Int? {
    if (group.type != C.TRACK_TYPE_TEXT) return null
    val child = mergedChildIndex(group) ?: return null
    return (child - 1 - (separateAudio?.size ?: 0)).takeIf { it >= 0 }
}

private fun mergedChildIndex(group: TrackGroup): Int? = group.id.substringBefore(':', "").toIntOrNull()

internal fun separateAudioIndex(group: TrackGroup, separateAudio: List<String>?): Int? {
    if (group.type != C.TRACK_TYPE_AUDIO) return null
    val count = separateAudio?.size ?: return null
    val child = mergedChildIndex(group) ?: return null
    return (child - 1).takeIf { it in 0 until count }
}
