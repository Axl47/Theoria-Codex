package com.theoriacodex.app.viewer.state

import com.theoriacodex.app.viewer.ViewerSeries
import com.theoriacodex.app.viewer.rollsOn
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaStream
import com.theoriacodex.domain.model.MediaTrack
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerRollOnRuleTest {
    private val identity = ViewerSessionIdentity("watching")

    @Test fun `the player rolls on only into the episode the end of this one would move the Viewer to anyway (ADR 0228)`() {
        val watching = act(open(ViewerSeries.Watching()), ViewerAction.SetPlaybackMode(ViewerPlaybackMode.NEXT))
        val cases = mapOf(
            "watching" to watching,
            "clip open" to act(watching, ViewerAction.StartClip),
            "play once" to act(watching, ViewerAction.SetPlaybackMode(ViewerPlaybackMode.ONCE)),
            "loop" to act(watching, ViewerAction.SetPlaybackMode(ViewerPlaybackMode.LOOP)),
            "slideshow" to act(watching, ViewerAction.SetSlideshow(true)),
            "last episode" to act(watching, ViewerAction.SelectPage(2)),
            "not a series" to act(open(series = null), ViewerAction.SetPlaybackMode(ViewerPlaybackMode.NEXT)),
        )

        cases.forEach { (case, state) ->
            val playing = act(state, ViewerAction.Play)
            val current = checkNotNull(playing.currentMedia)
            val ended = reduceViewerState(playing, ViewerAction.PlaybackCompleted(identity, current.key, current.loadGeneration)).state
            assertEquals(case, ended.currentMedia?.key?.takeIf { it != current.key }, playing.completionTarget())
        }
        val second = checkNotNull(act(watching, ViewerAction.SelectPage(1)).currentMedia).key
        val stream = MediaStream("https://example.test/e2.m3u8", "Main")
        assertTrue(watching.rollsOn(into = second, stream))
        assertFalse("swiped away in the last second", act(watching, ViewerAction.SelectPage(2)).rollsOn(into = second, stream))
        assertFalse(act(watching, ViewerAction.ChooseAudio("Japanese")).rollsOn(into = second, stream))
        assertFalse(act(watching, ViewerAction.ChooseSubtitle(ViewerSubtitleChoice.Track("English"))).rollsOn(into = second, stream))
        assertTrue(act(watching, ViewerAction.ChooseSubtitle(ViewerSubtitleChoice.Off)).rollsOn(into = second, stream))
        assertFalse(watching.rollsOn(into = second, stream.copy(audioTracks = listOf(MediaTrack("https://example.test/e2-ja.m4a", "Japanese")))))
    }

    @Test fun `once the player has rolled on, the Viewer follows it to the next episode and keeps it paused or playing, or ends where there is none (ADR 0228)`() {
        val watching = act(act(open(ViewerSeries.Watching()), ViewerAction.SetPlaybackMode(ViewerPlaybackMode.NEXT)), ViewerAction.Play)
        val first = checkNotNull(watching.currentMedia)
        val rolledOn = ViewerAction.PlaybackCompleted(identity, first.key, first.loadGeneration, rolledOn = true)

        listOf(watching, act(watching, ViewerAction.StartClip), act(watching, ViewerAction.SetPlaybackMode(ViewerPlaybackMode.ONCE))).forEach { state ->
            val moved = act(state, rolledOn)
            assertEquals(1, moved.currentPageIndex)
            assertTrue(moved.controls.playback.playing)
        }
        assertFalse(act(act(watching, ViewerAction.Pause), rolledOn).also { assertEquals(1, it.currentPageIndex) }.controls.playback.playing)
        assertEquals(2, act(act(watching, ViewerAction.SelectPage(2)), rolledOn).currentPageIndex)

        val last = act(watching, ViewerAction.SelectPage(2))
        val lastMedia = checkNotNull(last.currentMedia)
        val stranded = act(last, ViewerAction.PlaybackCompleted(identity, lastMedia.key, lastMedia.loadGeneration, rolledOn = true))
        assertNotNull(stranded.currentMedia)
        assertFalse(stranded.controls.playback.playing)
        assertTrue(stranded.controls.playback.completed)
    }

    private fun act(state: ViewerUiState, action: ViewerAction) = reduceViewerState(state, action).state

    private fun open(series: ViewerSeries?) =
        reduceViewerState(ViewerUiState.Empty, ViewerAction.ReplaceSession(identity, episodes("e1", "e2", "e3"), series = series)).state

    private fun episodes(vararg ids: String) = ids.map { id ->
        val media = ImageRef(null, null, "video/mp4", streams = listOf(MediaStream("https://example.test/$id.m3u8", "Main")))
        Post(PostId(SourceKey.HITOMI, id), media, media, listOf(media), null, null, null, emptyList(), emptyList(), null, null, title = id)
    }
}
