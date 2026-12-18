@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class)

package com.theoriacodex.app.viewer

import androidx.media3.common.C
import androidx.media3.common.StreamKey
import androidx.media3.common.Timeline
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.dash.manifest.DashManifest
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.source.CompositeSequenceableLoader
import androidx.media3.exoplayer.source.CompositeSequenceableLoaderFactory
import androidx.media3.exoplayer.source.DefaultCompositeSequenceableLoaderFactory
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.SequenceableLoader
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator

internal class InStreamSubtitleDelaySource(
    source: MediaSource,
    private val clock: SubtitleDelayClock,
) : WrappingMediaSource(source) {
    private var playlist: VodSegments? = null

    override fun onChildSourceInfoRefreshed(newTimeline: Timeline) {
        playlist = when (val manifest = newTimeline.getWindow(0, Timeline.Window()).manifest) {
            is HlsManifest -> manifest.mediaPlaylist.takeIf { it.hasEndTag }?.let { media ->
                VodSegments(
                    segmentUs = media.targetDurationUs,
                    discontinuityStartsUs = media.segments
                        .zipWithNext()
                        .filter { (before, after) -> before.relativeDiscontinuitySequence != after.relativeDiscontinuitySequence }
                        .map { (_, after) -> after.relativeStartTimeUs },
                )
            }
            is DashManifest -> manifest.takeUnless { it.dynamic }?.let { VodSegments(it.firstVideoSegmentUs(), emptyList()) }
            else -> null
        }
        super.onChildSourceInfoRefreshed(newTimeline)
    }

    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
        InStreamSubtitleDelayPeriod(super.createPeriod(id, allocator, startPositionUs)) { positionUs ->
            subtitleStartUs(positionUs, clock.delayUs, playlist)
        }

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        super.releasePeriod((mediaPeriod as InStreamSubtitleDelayPeriod).inner)
    }
}

internal class VodSegments(val segmentUs: Long, val discontinuityStartsUs: List<Long>)

private fun DashManifest.firstVideoSegmentUs(): Long {
    val index = getPeriod(0).adaptationSets.firstOrNull { it.type == C.TRACK_TYPE_VIDEO }?.representations?.firstOrNull()?.index ?: return 0L
    return index.getDurationUs(index.firstSegmentNum, getPeriodDurationUs(0)).coerceAtLeast(0L)
}

internal fun subtitleStartUs(positionUs: Long, delayUs: Long, playlist: VodSegments?): Long {
    if (playlist == null) return positionUs
    val shiftedUs = subtitleClockUs(positionUs, delayUs)
    val boundaries = playlist.discontinuityStartsUs
    return listOf(shiftedUs - playlist.segmentUs, shiftedUs, positionUs - playlist.segmentUs)
        .map { maxOf(0L, it) }
        .firstOrNull { startUs -> boundaries.count { it <= startUs - playlist.segmentUs } == boundaries.count { it <= positionUs } }
        ?: positionUs
}

internal class InStreamSubtitleDelayPeriod(
    val inner: MediaPeriod,
    private val subtitleStartUs: (Long) -> Long,
) : MediaPeriod by inner, MediaPeriod.Callback {
    private var callback: MediaPeriod.Callback? = null
    private var selections: Array<ExoTrackSelection?> = emptyArray()
    private var innerStreams: Array<SampleStream?> = emptyArray()
    private var textStreams: Array<TextStream?> = emptyArray()

    override fun selectTracks(
        selections: Array<out ExoTrackSelection?>,
        mayRetainStreamFlags: BooleanArray,
        streams: Array<SampleStream?>,
        streamResetFlags: BooleanArray,
        positionUs: Long,
    ): Long {
        val chosen = Array(selections.size) { selections[it] }
        val incoming = Array(streams.size) { streams[it] as? TextStream }
        val unwrapped = Array(streams.size) { incoming[it]?.delegate ?: streams[it] }
        val selectedUs = inner.selectTracks(chosen, mayRetainStreamFlags, unwrapped, streamResetFlags, positionUs)
        val kept = BooleanArray(chosen.size) { i -> incoming[i]?.let { it.delegate === unwrapped[i] } == true }
        this.selections = chosen
        innerStreams = unwrapped
        textSlot()?.takeIf { streamResetFlags[it] }?.let { restartText(it, selectedUs) }
        textStreams = Array(chosen.size) { i ->
            innerStreams[i]?.takeIf { chosen[i]?.loadsApartFromVideo() == true }?.let { stream ->
                if (kept[i]) checkNotNull(incoming[i]).also { it.delegate = stream } else TextStream(stream)
            }
        }
        innerStreams.indices.forEach { i -> streams[i] = textStreams[i] ?: innerStreams[i] }
        return selectedUs
    }

    override fun seekToUs(positionUs: Long): Long {
        val seekedUs = inner.seekToUs(positionUs)
        textSlot()?.let { text ->
            restartText(text, seekedUs)
            checkNotNull(textStreams[text]).delegate = checkNotNull(innerStreams[text])
        }
        return seekedUs
    }

    private fun textSlot(): Int? = selections.indices.firstOrNull { selections[it]?.loadsApartFromVideo() == true && innerStreams[it] != null }

    private fun restartText(text: Int, positionUs: Long) {
        val textStartUs = subtitleStartUs(positionUs)
        if (textStartUs == positionUs) return
        val othersKept = BooleanArray(selections.size) { it != text }
        val withoutText = Array(selections.size) { if (it == text) null else selections[it] }
        inner.selectTracks(withoutText, othersKept, innerStreams, BooleanArray(selections.size), positionUs)
        inner.selectTracks(selections, othersKept, innerStreams, BooleanArray(selections.size), textStartUs)
    }

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        this.callback = callback
        inner.prepare(this, positionUs)
    }

    override fun onPrepared(mediaPeriod: MediaPeriod) {
        callback?.onPrepared(this)
    }

    override fun onContinueLoadingRequested(source: MediaPeriod) {
        callback?.onContinueLoadingRequested(this)
    }

    override fun getStreamKeys(trackSelections: List<ExoTrackSelection>): List<StreamKey> = inner.getStreamKeys(trackSelections)
    override fun setUsesStreamPrerollFlags() = inner.setUsesStreamPrerollFlags()
    override fun setEndPositionUs(endPositionUs: Long): Long = inner.setEndPositionUs(endPositionUs)
}

private class TextStream(var delegate: SampleStream) : SampleStream {
    override fun isReady(): Boolean = delegate.isReady
    override fun maybeThrowError() = delegate.maybeThrowError()
    override fun readData(formatHolder: FormatHolder, buffer: DecoderInputBuffer, readFlags: Int): Int =
        delegate.readData(formatHolder, buffer, readFlags)
    override fun skipData(positionUs: Long): Int = delegate.skipData(positionUs)
    override fun getFlags(): Int = delegate.flags
}

internal class SubtitleTimeLoaders(private val clock: SubtitleDelayClock) : CompositeSequenceableLoaderFactory {
    private val defaults = DefaultCompositeSequenceableLoaderFactory()

    override fun empty(): SequenceableLoader = defaults.empty()

    @Deprecated("Media3 deprecates this overload")
    override fun createCompositeSequenceableLoader(vararg loaders: SequenceableLoader): SequenceableLoader =
        defaults.createCompositeSequenceableLoader(*loaders)

    override fun create(loaders: List<SequenceableLoader>, loaderTrackTypes: List<List<Int>>): SequenceableLoader =
        CompositeSequenceableLoader(
            loaders.mapIndexed { i, loader ->
                if (loaderTrackTypes[i].isNotEmpty() && loaderTrackTypes[i].all { it == C.TRACK_TYPE_TEXT }) SubtitleTimeLoader(loader, clock) else loader
            },
            loaderTrackTypes,
        )
}

private class SubtitleTimeLoader(private val loader: SequenceableLoader, private val clock: SubtitleDelayClock) : SequenceableLoader by loader {
    override fun getNextLoadPositionUs(): Long {
        val subtitleUs = loader.nextLoadPositionUs
        if (subtitleUs == C.TIME_END_OF_SOURCE || loader.isLoading) return subtitleUs
        return minOf(subtitleUs, clock.playbackUs(subtitleUs))
    }
}

private fun ExoTrackSelection.loadsApartFromVideo(): Boolean =
    trackGroup.type == C.TRACK_TYPE_TEXT && (0 until trackGroup.length).all { trackGroup.getFormat(it).primaryTrackGroupId == null }
