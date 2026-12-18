@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.StreamKey
import androidx.media3.common.Timeline
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.source.CompositeSequenceableLoader
import androidx.media3.exoplayer.source.CompositeSequenceableLoaderFactory
import androidx.media3.exoplayer.source.DefaultCompositeSequenceableLoaderFactory
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.SequenceableLoader
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator

internal class SubtitleDelayClock {
    var delayUs = 0L
}

internal class InStreamSubtitleDelaySource(
    source: MediaSource,
    private val clock: SubtitleDelayClock,
) : WrappingMediaSource(source) {
    private var discontinuityStartsUs: List<Long>? = null

    override fun onChildSourceInfoRefreshed(newTimeline: Timeline) {
        discontinuityStartsUs = (newTimeline.getWindow(0, Timeline.Window()).manifest as? HlsManifest)?.mediaPlaylist
            ?.takeIf { it.hasEndTag }
            ?.segments
            ?.zipWithNext()
            ?.filter { (before, after) -> before.relativeDiscontinuitySequence != after.relativeDiscontinuitySequence }
            ?.map { (_, after) -> after.relativeStartTimeUs }
        super.onChildSourceInfoRefreshed(newTimeline)
    }

    override fun createPeriod(id: MediaSource.MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
        InStreamSubtitleDelayPeriod(super.createPeriod(id, allocator, startPositionUs)) { positionUs ->
            subtitleStartUs(positionUs, clock.delayUs, discontinuityStartsUs)
        }

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        super.releasePeriod((mediaPeriod as InStreamSubtitleDelayPeriod).inner)
    }
}

internal fun subtitleStartUs(positionUs: Long, delayUs: Long, discontinuityStartsUs: List<Long>?): Long {
    val startUs = maxOf(0L, subtitleClockUs(positionUs, delayUs))
    val boundaries = discontinuityStartsUs ?: return positionUs
    return if (boundaries.count { it <= startUs } == boundaries.count { it <= positionUs }) startUs else positionUs
}

internal class InStreamSubtitleDelayPeriod(
    val inner: MediaPeriod,
    private val subtitleStartUs: (Long) -> Long,
) : MediaPeriod, MediaPeriod.Callback {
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
        val unwrapped = Array(streams.size) { (streams[it] as? TextStream)?.delegate ?: streams[it] }
        val text = chosen.indices.firstOrNull { chosen[it]?.loadsApartFromVideo() == true && (unwrapped[it] == null || !mayRetainStreamFlags[it]) }
        select(chosen, mayRetainStreamFlags, unwrapped, streamResetFlags, positionUs, text)
        val previous = textStreams.takeIf { it.size == chosen.size } ?: arrayOfNulls(chosen.size)
        textStreams = Array(chosen.size) { i ->
            unwrapped[i]?.takeIf { chosen[i]?.loadsApartFromVideo() == true }?.let { stream ->
                previous[i]?.takeIf { it.delegate === stream } ?: TextStream(stream)
            }
        }
        unwrapped.indices.forEach { i -> streams[i] = textStreams[i] ?: unwrapped[i] }
        this.selections = chosen
        innerStreams = unwrapped
        return positionUs
    }

    override fun seekToUs(positionUs: Long): Long {
        val seekedUs = inner.seekToUs(positionUs)
        val text = textStreams.indices.firstOrNull { textStreams[it] != null } ?: return seekedUs
        if (subtitleStartUs(seekedUs) == seekedUs) return seekedUs
        val retainOthers = BooleanArray(selections.size) { it != text }
        select(selections, retainOthers, innerStreams, BooleanArray(selections.size), seekedUs, text)
        checkNotNull(textStreams[text]).delegate = checkNotNull(innerStreams[text])
        return seekedUs
    }

    private fun select(
        selections: Array<ExoTrackSelection?>,
        mayRetainStreamFlags: BooleanArray,
        streams: Array<SampleStream?>,
        streamResetFlags: BooleanArray,
        positionUs: Long,
        text: Int?,
    ) {
        val textStartUs = text?.let { subtitleStartUs(positionUs) } ?: positionUs
        if (text == null || textStartUs == positionUs) {
            inner.selectTracks(selections, mayRetainStreamFlags, streams, streamResetFlags, positionUs)
            return
        }
        val withoutText = Array(selections.size) { if (it == text) null else selections[it] }
        val dropText = mayRetainStreamFlags.copyOf().also { it[text] = false }
        inner.selectTracks(withoutText, dropText, streams, streamResetFlags, positionUs)
        inner.selectTracks(selections, BooleanArray(selections.size) { it != text }, streams, streamResetFlags, textStartUs)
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

    override fun maybeThrowPrepareError() = inner.maybeThrowPrepareError()
    override fun getTrackGroups(): TrackGroupArray = inner.trackGroups
    override fun getStreamKeys(trackSelections: List<ExoTrackSelection>): List<StreamKey> = inner.getStreamKeys(trackSelections)
    override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) = inner.discardBuffer(positionUs, toKeyframe)
    override fun setUsesStreamPrerollFlags() = inner.setUsesStreamPrerollFlags()
    override fun readDiscontinuity(): Long = inner.readDiscontinuity()
    override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long =
        inner.getAdjustedSeekPositionUs(positionUs, seekParameters)
    override fun getBufferedPositionUs(): Long = inner.bufferedPositionUs
    override fun getNextLoadPositionUs(): Long = inner.nextLoadPositionUs
    override fun continueLoading(loadingInfo: LoadingInfo): Boolean = inner.continueLoading(loadingInfo)
    override fun isLoading(): Boolean = inner.isLoading
    override fun reevaluateBuffer(positionUs: Long) = inner.reevaluateBuffer(positionUs)
    override fun setEndPositionUs(endPositionUs: Long): Long = inner.setEndPositionUs(endPositionUs)
}

private class TextStream(var delegate: SampleStream) : SampleStream {
    override fun isReady(): Boolean = delegate.isReady
    override fun maybeThrowError() = delegate.maybeThrowError()
    override fun readData(formatHolder: FormatHolder, buffer: DecoderInputBuffer, readFlags: Int): Int =
        delegate.readData(formatHolder, buffer, readFlags)
    override fun skipData(positionUs: Long): Int = delegate.skipData(positionUs)
}

internal class SubtitleLeadingLoaders(private val clock: SubtitleDelayClock) : CompositeSequenceableLoaderFactory {
    private val defaults = DefaultCompositeSequenceableLoaderFactory()

    override fun empty(): SequenceableLoader = defaults.empty()

    @Deprecated("Media3 deprecates this overload")
    override fun createCompositeSequenceableLoader(vararg loaders: SequenceableLoader): SequenceableLoader =
        defaults.createCompositeSequenceableLoader(*loaders)

    override fun create(loaders: List<SequenceableLoader>, loaderTrackTypes: List<List<Int>>): SequenceableLoader {
        val composite = CompositeSequenceableLoader(loaders, loaderTrackTypes)
        val text = loaders.filterIndexed { i, _ -> loaderTrackTypes[i].isNotEmpty() && loaderTrackTypes[i].all { it == C.TRACK_TYPE_TEXT } }
        if (text.isEmpty()) return composite
        return object : SequenceableLoader by composite {
            override fun continueLoading(loadingInfo: LoadingInfo): Boolean {
                var progress = composite.continueLoading(loadingInfo)
                if (clock.delayUs >= 0L) return progress
                val neededUs = subtitleClockUs(loadingInfo.playbackPositionUs, clock.delayUs) + SUBTITLE_LEAD_US
                text.filter { it.nextLoadPositionUs != C.TIME_END_OF_SOURCE && it.nextLoadPositionUs <= neededUs }
                    .forEach { progress = it.continueLoading(loadingInfo) || progress }
                return progress
            }
        }
    }
}

private fun ExoTrackSelection.loadsApartFromVideo(): Boolean =
    trackGroup.type == C.TRACK_TYPE_TEXT && (0 until trackGroup.length).none { trackGroup.getFormat(it).sampleMimeType in VIDEO_CAPTIONS }

internal val VIDEO_CAPTIONS = setOf(MimeTypes.APPLICATION_CEA608, MimeTypes.APPLICATION_MP4CEA608, MimeTypes.APPLICATION_CEA708)

private const val SUBTITLE_LEAD_US = 2_000_000L
