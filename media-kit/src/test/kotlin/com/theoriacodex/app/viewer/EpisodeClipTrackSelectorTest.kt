@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class EpisodeClipTrackSelectorTest {
    @Test fun `a clip keeps the audio that was playing, whatever name the Viewer gave it (ADR 0223)`() {
        assertEquals("a track its file names", "2", audioOf("Japanese", named("English"), named("Commentary"), named("Japanese")))
        assertEquals("a track with only a language", "1", audioOf("ja", spoken("en"), spoken("ja")))
        assertEquals("the second of two with one name", "1", audioOf("English (2)", named("English"), named("English")))
        assertEquals("a track with neither", "1", audioOf("Track 2", Format.Builder(), Format.Builder()))
    }

    private fun named(label: String) = Format.Builder().setLabel(label)

    private fun spoken(language: String) = Format.Builder().setLanguage(language)

    private fun audioOf(playing: String, vararg tracks: Format.Builder): String? {
        val groups = tracks.mapIndexed { index, format -> TrackGroup("$index", format.setSampleMimeType(MimeTypes.AUDIO_AAC).build()) }
        val selector = clipTrackSelector(playing).createTrackSelector(RuntimeEnvironment.getApplication())
        selector.init({}, DefaultBandwidthMeter.getSingletonInstance(RuntimeEnvironment.getApplication()))
        val picked = selector.selectTracks(arrayOf(AudioCapabilities), TrackGroupArray(*groups.toTypedArray()), MediaSource.MediaPeriodId(Any()), Timeline.EMPTY)
        return picked.selections.single()?.trackGroup?.id
    }

    private object AudioCapabilities : RendererCapabilities {
        override fun getName() = "Audio"
        override fun getTrackType() = C.TRACK_TYPE_AUDIO
        override fun supportsFormat(format: Format) = RendererCapabilities.create(C.FORMAT_HANDLED)
        override fun supportsMixedMimeTypeAdaptation() = RendererCapabilities.ADAPTIVE_NOT_SUPPORTED
    }
}
