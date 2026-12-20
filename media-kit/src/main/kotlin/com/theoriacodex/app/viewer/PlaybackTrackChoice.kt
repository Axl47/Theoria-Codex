@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.content.Context
import android.util.Pair
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.trackselection.MappingTrackSelector.MappedTrackInfo
import androidx.media3.exoplayer.trackselection.TrackSelector
import androidx.media3.exoplayer.trackselection.TrackSelectorResult
import androidx.media3.exoplayer.upstream.BandwidthMeter
import java.util.Locale

data class PlaybackTrackChoice(
    val subtitle: Subtitle = Subtitle.Default,
    val audioLabel: String? = null,
    val locale: Locale = Locale.getDefault(),
) {
    sealed interface Subtitle {
        data object Default : Subtitle
        data object Off : Subtitle
        data class Labelled(val label: String) : Subtitle
    }
}

fun ExoPlayer.chooseTracks(choice: PlaybackTrackChoice?) {
    checkNotNull(trackSelector as? PlaybackTrackSelector).choice = choice
}

internal fun PlaybackTrackChoice.subtitleIndex(labels: List<String>, mediaPick: Int?): Int? {
    val labelled = when (subtitle) {
        PlaybackTrackChoice.Subtitle.Off -> return null
        PlaybackTrackChoice.Subtitle.Default -> null
        is PlaybackTrackChoice.Subtitle.Labelled -> labels.indexOf(subtitle.label).takeIf { it >= 0 }
    }
    return labelled ?: mediaPick ?: defaultSubtitleIndex(labels, locale)
}

internal fun PlaybackTrackChoice?.audioIndex(labels: List<String>, firstSeparate: Int?): Int? =
    this?.audioLabel?.let(labels::indexOf)?.takeIf { it >= 0 } ?: firstSeparate

internal fun defaultSubtitleIndex(labels: List<String>, locale: Locale): Int? {
    if (labels.isEmpty()) return null
    val names = listOf(locale.getDisplayLanguage(Locale.ENGLISH), locale.getDisplayLanguage(locale), locale.language).filter(String::isNotBlank)
    val language = Regex(names.joinToString("|", "(?<!\\p{L})(?:", ")(?!\\p{L})") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
    return labels.indexOfFirst { language.containsMatchIn(it) }.takeIf { it >= 0 } ?: 0
}

internal class PlaybackTrackSelector(context: Context) : TrackSelector() {
    private val choosing = ChoosingTrackSelector(context)

    @Volatile var choice: PlaybackTrackChoice? = null
        set(value) {
            if (field == value) return
            field = value
            invalidate(null)
        }

    fun reloadText() = choosing.reloadText()

    override fun init(listener: InvalidationListener, bandwidthMeter: BandwidthMeter) {
        super.init(listener, bandwidthMeter)
        choosing.init(listener, bandwidthMeter)
    }

    override fun selectTracks(
        rendererCapabilities: Array<RendererCapabilities>,
        trackGroups: TrackGroupArray,
        periodId: MediaSource.MediaPeriodId,
        timeline: Timeline,
    ): TrackSelectorResult {
        choosing.selecting = Selecting(choice, timeline.separateAudioLabels(periodId))
        return choosing.selectTracks(rendererCapabilities, trackGroups, periodId, timeline)
    }

    override fun onSelectionActivated(info: Any?) = choosing.onSelectionActivated(info)

    override fun onParametersActivated(parameters: TrackSelectionParameters?) = choosing.onParametersActivated(parameters)

    override fun getParameters(): TrackSelectionParameters = choosing.parameters

    override fun setParameters(parameters: TrackSelectionParameters) = choosing.setParameters(parameters)

    override fun isSetParametersSupported(): Boolean = true

    override fun setAudioAttributes(audioAttributes: AudioAttributes) = choosing.setAudioAttributes(audioAttributes)

    override fun getRendererCapabilitiesListener(): RendererCapabilities.Listener? = choosing.rendererCapabilitiesListener

    override fun release() {
        choosing.release()
        super.release()
    }
}

private data class Selecting(val choice: PlaybackTrackChoice?, val separateAudio: List<String>?)

private class ChoosingTrackSelector(context: Context) : SubtitleReloadingTrackSelector(context) {
    var selecting = Selecting(null, null)

    override fun selectAudioTrack(
        mappedTrackInfo: MappedTrackInfo,
        rendererFormatSupports: Array<Array<IntArray>>,
        rendererMixedMimeTypeAdaptationSupports: IntArray,
        params: DefaultTrackSelector.Parameters,
    ): Pair<ExoTrackSelection.Definition, Int>? {
        val media = super.selectAudioTrack(mappedTrackInfo, rendererFormatSupports, rendererMixedMimeTypeAdaptationSupports, params)
        val (choice, separate) = selecting
        if (choice?.audioLabel == null && separate == null) return media
        val candidates = mappedTrackInfo.candidates(C.TRACK_TYPE_AUDIO, rendererFormatSupports)
        val firstSeparate = candidates.indexOfFirst { separateAudioIndex(it.group, separate) == 0 }.takeIf { it >= 0 }
        val index = choice.audioIndex(candidates.labels(separate), firstSeparate) ?: return media
        return candidates[index].selection(media)
    }

    override fun selectTextTrack(
        mappedTrackInfo: MappedTrackInfo,
        rendererFormatSupports: Array<Array<IntArray>>,
        params: DefaultTrackSelector.Parameters,
        selectedAudioLanguage: String?,
    ): Pair<ExoTrackSelection.Definition, Int>? {
        val media = super.selectTextTrack(mappedTrackInfo, rendererFormatSupports, params, selectedAudioLanguage)
        val (choice, separate) = selecting
        if (choice == null) return media
        if (choice.subtitle == PlaybackTrackChoice.Subtitle.Off) return null
        val candidates = mappedTrackInfo.candidates(C.TRACK_TYPE_TEXT, rendererFormatSupports)
        if (candidates.isEmpty()) return media
        val mediaPick = media?.let { picked -> candidates.indexOfFirst { it.isIn(picked) }.takeIf { it >= 0 } }
        val index = choice.subtitleIndex(candidates.labels(separate), mediaPick) ?: return media
        return candidates[index].selection(media)
    }
}

private class Candidate(val renderer: Int, val group: TrackGroup, val track: Int) {
    fun isIn(picked: Pair<ExoTrackSelection.Definition, Int>) =
        picked.second == renderer && picked.first.group == group && track in picked.first.tracks

    fun selection(media: Pair<ExoTrackSelection.Definition, Int>?): Pair<ExoTrackSelection.Definition, Int> =
        media?.takeIf(::isIn) ?: Pair(ExoTrackSelection.Definition(group, track), renderer)
}

private fun MappedTrackInfo.candidates(type: Int, supports: Array<Array<IntArray>>): List<Candidate> =
    (0 until rendererCount).flatMap { renderer ->
        val groups = getTrackGroups(renderer)
        (0 until groups.length).filter { groups[it].type == type }.flatMap { index ->
            val group = groups[index]
            (0 until group.length)
                .filter { RendererCapabilities.getFormatSupport(supports[renderer][index][it]) == C.FORMAT_HANDLED }
                .map { Candidate(renderer, group, it) }
        }
    }

private fun List<Candidate>.labels(separateAudio: List<String>?): List<String> =
    uniqueTrackLabels(map { trackLabel(it.group, it.track, separateAudio) })

private fun Timeline.separateAudioLabels(periodId: MediaSource.MediaPeriodId): List<String>? {
    val index = getIndexOfPeriod(periodId.periodUid).takeIf { it != C.INDEX_UNSET } ?: return null
    val window = getWindow(getPeriod(index, Timeline.Period()).windowIndex, Timeline.Window())
    return (window.mediaItem.localConfiguration?.tag as? SeparateAudioLabels)?.labels
}
