package com.theoriacodex.app.viewer

import androidx.media3.exoplayer.trackselection.TrackSelector
import java.lang.reflect.Modifier
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackTrackChoiceTest {
    @Test fun `every item gets the subtitles and audio chosen on the last, by label (ADR 0343)`() {
        val choice = PlaybackTrackChoice(subtitle = PlaybackTrackChoice.Subtitle.Labelled("English"), audioLabel = "Japanese")
        assertEquals(1, choice.subtitleIndex(listOf("Español", "English"), mediaPick = null))
        assertEquals(1, choice.subtitleIndex(listOf("Español", "English"), mediaPick = 0))
        assertEquals(1, choice.audioIndex(listOf("English", "Japanese"), firstSeparate = 0))
        assertEquals("an audio label the item lacks plays its first separate audio", 0, choice.audioIndex(listOf("English", "Korean"), firstSeparate = 0))
        assertNull("nor anything else when it has none, which leaves Media3's pick", choice.audioIndex(listOf("English", "Korean"), firstSeparate = null))
        assertEquals("with no choice at all, separate audio still plays first", 0, null.audioIndex(listOf("English", "Korean"), firstSeparate = 0))
        assertNull(PlaybackTrackChoice(subtitle = PlaybackTrackChoice.Subtitle.Off).subtitleIndex(listOf("Español", "English"), mediaPick = 0))
    }

    @Test fun `with no choice, the subtitle in the device's language shows, else the first, unless Media3 shows one (ADR 0343)`() {
        val none = PlaybackTrackChoice(locale = Locale.US)
        assertEquals(1, none.subtitleIndex(listOf("Signs", "English [CC]"), mediaPick = null))
        assertEquals(2, none.copy(locale = Locale.forLanguageTag("es-PR")).subtitleIndex(listOf("English", "Signs", "ESPAÑOL"), mediaPick = null))
        assertEquals(1, none.copy(locale = Locale.forLanguageTag("pt")).subtitleIndex(listOf("Signs", "pt-BR", "Portugal"), mediaPick = null))
        assertEquals(0, none.subtitleIndex(listOf("Signs", "Englishman"), mediaPick = null))
        assertEquals(1, none.subtitleIndex(listOf("English", "Signs"), mediaPick = 1))
        assertNull(none.subtitleIndex(emptyList(), mediaPick = null))
    }

    @Test fun `a chosen subtitle the item lacks shows its default instead of none (ADR 0343)`() {
        val english = PlaybackTrackChoice(subtitle = PlaybackTrackChoice.Subtitle.Labelled("English"), locale = Locale.US)
        assertEquals(1, english.subtitleIndex(listOf("Español", "English [CC]"), mediaPick = null))
        assertEquals(1, english.subtitleIndex(listOf("English [CC]", "English"), mediaPick = 0))
    }

    @Test fun `the Viewer's selector hands every call Media3 can make on to the one that chooses (ADR 0343)`() {
        val overridable = TrackSelector::class.java.declaredMethods.filter { method ->
            !method.isSynthetic && listOf(Modifier::isFinal, Modifier::isPrivate, Modifier::isStatic).none { it(method.modifiers) }
        }
        val missing = overridable.filter { method ->
            runCatching { PlaybackTrackSelector::class.java.getDeclaredMethod(method.name, *method.parameterTypes) }.isFailure
        }
        assertEquals(emptyList<String>(), missing.map { it.name })
    }
}
