package com.theoriacodex.app.viewer

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.SequenceableLoader
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.trackselection.FixedTrackSelection
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class InStreamSubtitleDelayTest {
    @Test
    fun `subtitles start a segment before the delay behind or ahead of playback but never across an HLS discontinuity (ADR 0224)`() {
        assertEquals(7_000_000L, subtitleStartUs(10_000_000L, 3_000_000L, VodPlaylist(0L, emptyList())))
        assertEquals(16_000_000L, subtitleStartUs(10_000_000L, -6_000_000L, VodPlaylist(0L, emptyList())))
        assertEquals(0L, subtitleStartUs(1_000_000L, 3_000_000L, VodPlaylist(0L, emptyList())))
        assertEquals(5_000_000L, subtitleStartUs(10_000_000L, 3_000_000L, VodPlaylist(2_000_000L, emptyList())))
        assertEquals(8_000_000L, subtitleStartUs(10_000_000L, 0L, VodPlaylist(2_000_000L, emptyList())))
        assertEquals(11_000_000L, subtitleStartUs(11_000_000L, 3_000_000L, VodPlaylist(2_000_000L, listOf(10_000_000L))))
        assertEquals(13_000_000L, subtitleStartUs(13_000_000L, 3_000_000L, VodPlaylist(2_000_000L, listOf(10_000_000L))))
        assertEquals(12_000_000L, subtitleStartUs(15_000_000L, 3_000_000L, VodPlaylist(2_000_000L, listOf(10_000_000L))))
        assertEquals(13_000_000L, subtitleStartUs(15_000_000L, 4_000_000L, VodPlaylist(2_000_000L, listOf(10_000_000L))))
        assertEquals(11_000_000L, subtitleStartUs(11_000_000L, 0L, VodPlaylist(2_000_000L, listOf(10_000_000L))))
        assertEquals(9_000_000L, subtitleStartUs(8_000_000L, -3_000_000L, VodPlaylist(2_000_000L, listOf(10_000_000L))))
        assertEquals(10_000_000L, subtitleStartUs(10_000_000L, 3_000_000L, null))
    }

    @Test
    fun `under any order of seeks, track switches, forced resets and delay changes only subtitles load from the shifted time (ADR 0224)`() {
        repeat(SEEDS) { seed ->
            val random = Random(seed)
            val inner = RecordingPeriod()
            var delayUs = 0L
            val period = InStreamSubtitleDelayPeriod(inner) { positionUs -> subtitleStartUs(positionUs, delayUs, PLAYLIST) }
            val streams = arrayOfNulls<SampleStream>(SLOTS)
            var chosen = arrayOfNulls<ExoTrackSelection>(SLOTS)
            repeat(STEPS) { step ->
                val positionUs = random.nextLong(0L, DURATION_US)
                val context = "seed $seed step $step"
                when (random.nextInt(3)) {
                    0 -> delayUs = random.nextLong(-30L, 31L) * 1_000_000L
                    1 -> {
                        val next = arrayOf<ExoTrackSelection?>(
                            FixedTrackSelection(VIDEO, 0),
                            FixedTrackSelection(listOf(AUDIO_JA, AUDIO_EN).random(random), 0),
                            listOf(null, SUBS_EN, SUBS_SIGNS, CAPTIONS).random(random)?.let { FixedTrackSelection(it, 0) },
                        )
                        val retain = BooleanArray(SLOTS) { chosen[it]?.trackGroup == next[it]?.trackGroup && random.nextInt(4) != 0 }
                        val textBefore = streams[TEXT_SLOT]
                        inner.touched.clear()
                        inner.forceReset = random.nextInt(5) == 0
                        assertEquals(context, positionUs, period.selectTracks(next, retain, streams, BooleanArray(SLOTS), positionUs))
                        inner.touched.forEach { slot ->
                            assertEquals(context, expectedStartUs(next[slot], positionUs, delayUs), inner.startsUs[slot])
                        }
                        if (textBefore != null && retain[TEXT_SLOT]) assertSame(context, textBefore, streams[TEXT_SLOT])
                        chosen = next
                    }
                    else -> {
                        assertEquals(context, positionUs, period.seekToUs(positionUs))
                        chosen.indices.filter { inner.streams[it] != null }.forEach { slot ->
                            assertEquals(context, expectedStartUs(chosen[slot], positionUs, delayUs), inner.startsUs[slot])
                        }
                    }
                }
                chosen.indices.forEach { slot ->
                    val outer = streams[slot]
                    assertEquals(context, chosen[slot] != null, outer != null)
                    if (outer != null) {
                        outer.isReady
                        assertSame(context, inner.streams[slot], inner.lastAsked)
                    }
                }
            }
        }
    }

    @Test
    fun `subtitle loaders are paced in playback time only under a negative delay, and load first when they trail the video (ADR 0224)`() {
        val clock = SubtitleDelayClock()
        val video = FakeLoader(nextLoadUs = 6_000_000L, busy = true)
        val text = FakeLoader(nextLoadUs = 8_000_000L)
        val loader = SubtitleTimeLoaders(clock).create(listOf(video, text), listOf(listOf(C.TRACK_TYPE_VIDEO), listOf(C.TRACK_TYPE_TEXT)))
        val playingAt = LoadingInfo.Builder().setPlaybackPositionUs(4_000_000L).build()

        loader.continueLoading(playingAt)
        assertEquals(0, text.loads)

        clock.delayUs = -12_000_000L
        assertEquals(-4_000_000L, loader.nextLoadPositionUs)
        loader.continueLoading(playingAt)
        assertEquals(1, text.loads)

        text.nextLoadUs = 19_000_000L
        text.loading = false
        loader.continueLoading(playingAt)
        assertEquals(1, text.loads)

        text.nextLoadUs = 12_000_000L
        text.loading = true
        assertEquals(6_000_000L, loader.nextLoadPositionUs)

        clock.delayUs = 3_000_000L
        text.nextLoadUs = 5_000_000L
        text.loading = false
        loader.continueLoading(playingAt)
        assertEquals(2, text.loads)
    }

    private fun expectedStartUs(selection: ExoTrackSelection?, positionUs: Long, delayUs: Long): Long =
        if (selection?.trackGroup in listOf(SUBS_EN, SUBS_SIGNS)) subtitleStartUs(positionUs, delayUs, PLAYLIST) else positionUs

    private class RecordingPeriod : MediaPeriod {
        val streams = arrayOfNulls<SampleStream>(SLOTS)
        val startsUs = LongArray(SLOTS)
        val touched = mutableSetOf<Int>()
        var forceReset = false
        var lastAsked: SampleStream? = null

        override fun selectTracks(
            selections: Array<out ExoTrackSelection?>,
            mayRetainStreamFlags: BooleanArray,
            streams: Array<SampleStream?>,
            streamResetFlags: BooleanArray,
            positionUs: Long,
        ): Long {
            val resetKept = forceReset.also { forceReset = false }
            selections.indices.forEach { slot ->
                assertSame(this.streams[slot], streams[slot])
                if (streams[slot] != null && (selections[slot] == null || !mayRetainStreamFlags[slot])) streams[slot] = null
                if (selections[slot] != null && (streams[slot] == null || resetKept)) {
                    if (streams[slot] == null) streams[slot] = RecordingStream(this)
                    startsUs[slot] = positionUs
                    streamResetFlags[slot] = true
                    touched += slot
                }
                this.streams[slot] = streams[slot]
            }
            return positionUs
        }

        override fun seekToUs(positionUs: Long): Long {
            startsUs.fill(positionUs)
            return positionUs
        }

        override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) = Unit
        override fun maybeThrowPrepareError() = Unit
        override fun getTrackGroups() = TrackGroupArray(VIDEO, AUDIO_JA, AUDIO_EN, SUBS_EN, SUBS_SIGNS, CAPTIONS)
        override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) = Unit
        override fun readDiscontinuity() = C.TIME_UNSET
        override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters) = positionUs
        override fun getBufferedPositionUs() = 0L
        override fun getNextLoadPositionUs() = 0L
        override fun continueLoading(loadingInfo: LoadingInfo) = false
        override fun isLoading() = false
        override fun reevaluateBuffer(positionUs: Long) = Unit
    }

    private class RecordingStream(private val period: RecordingPeriod) : SampleStream {
        override fun isReady(): Boolean {
            period.lastAsked = this
            return true
        }
        override fun maybeThrowError() = Unit
        override fun readData(formatHolder: FormatHolder, buffer: DecoderInputBuffer, readFlags: Int) = C.RESULT_NOTHING_READ
        override fun skipData(positionUs: Long) = 0
    }

    private class FakeLoader(var nextLoadUs: Long, private val busy: Boolean = false) : SequenceableLoader {
        var loads = 0
        var loading = false
        override fun getBufferedPositionUs() = nextLoadUs
        override fun getNextLoadPositionUs() = nextLoadUs
        override fun continueLoading(loadingInfo: LoadingInfo): Boolean = (!busy && !loading).also {
            if (it) {
                loads++
                loading = true
            }
        }
        override fun isLoading() = loading
        override fun reevaluateBuffer(positionUs: Long) = Unit
    }

    private companion object {
        const val SEEDS = 40
        val PLAYLIST = VodPlaylist(2_000_000L, emptyList())
        const val STEPS = 200
        const val SLOTS = 3
        const val TEXT_SLOT = 2
        const val DURATION_US = 24L * 60L * 1_000_000L
        val VIDEO = TrackGroup("video", Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build())
        val AUDIO_JA = TrackGroup("ja", Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build())
        val AUDIO_EN = TrackGroup("en", Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build())
        val SUBS_EN = TrackGroup("subs-en", Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).build())
        val SUBS_SIGNS = TrackGroup("subs-signs", Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).build())
        val CAPTIONS = TrackGroup("main:cc:0", Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_CEA608).setPrimaryTrackGroupId("main").build())
    }
}
