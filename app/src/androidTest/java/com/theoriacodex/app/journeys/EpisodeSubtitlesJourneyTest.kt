package com.theoriacodex.app.journeys

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.core.view.children
import com.theoriacodex.app.viewer.ViewerSubtitleOverlay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeSubtitlesJourneyTest : SeriesJourneyFixture() {
    private val tuningRow get() = compose.onNodeWithTag(TUNING_ROW)

    @Test
    fun aWatchedEpisodeTurnsSubtitlesOnAndKeepsTheSizeAndDelayItWasGiven_adr_0224() {
        launch()
        openFixtureEpisode()

        openSubtitlesReading("English")
        activate(compose.onNodeWithTag("$SUBTITLES:Off"))
        openSubtitlesReading("Off")
        waitFor("Size and delay is offered only while a track is on") {
            compose.onNodeWithTag("$SUBTITLES:English").isDisplayed() && !tuningRow.isDisplayed()
        }
        activate(compose.onNodeWithTag("$SUBTITLES:English"))

        openSubtitlesReading("English")
        activate(tuningRow)
        awaitTuning("100%", "0.0 s")
        repeat(2) { activate(compose.onNodeWithContentDescription("Larger subtitles")) }
        repeat(3) { activate(compose.onNodeWithContentDescription("Show subtitles later")) }
        awaitTuning("120%", "+0.3 s")
        pressSystemBack()

        openSubtitlesReading("English")
        waitFor("the sheet names the size and delay it was given") { compose.onNode(hasTestTag(TUNING_ROW) and hasText("120% · +0.3 s")).isDisplayed() }
        activate(tuningRow)
        awaitTuning("120%", "+0.3 s")
    }

    @Test
    fun dialogueKeepsRoomBelowItAndLiftsAboveTheControlsWhileSignsStay_adr_0181() {
        launch()
        openFixtureEpisode()
        waitFor("the episode shows its subtitles", timeoutMillis = 20_000) { subtitles() != null }
        showControls()
        activate(compose.onNodeWithTag("viewer-center-playback"))

        assertSubtitlesMakeRoom("portrait")
        activate(compose.onNodeWithContentDescription("Rotate to landscape"))
        waitFor("the episode turns to landscape") {
            onActivity { it.resources.configuration.orientation } == Configuration.ORIENTATION_LANDSCAPE
        }
        assertSubtitlesMakeRoom("landscape")
        showControls()
        activate(compose.onNodeWithContentDescription("Fill screen"))
        assertSubtitlesMakeRoom("full screen")

        activate(compose.onNodeWithTag("viewer-lock"))
        val unlock = compose.onNodeWithContentDescription("Unlock controls")
        waitFor("the dialogue rises above Unlock") {
            compose.onNodeWithTag("viewer-lock-overlay").performTouchInput { click(topCenter + Offset(0f, height / 4f)) }
            compose.waitForIdle()
            val dialogue = subtitles()?.dialogue
            dialogue != null && unlock.isDisplayed() && dialogue.last < unlock.fetchSemanticsNode().boundsInWindow.top
        }
    }

    private fun assertSubtitlesMakeRoom(screen: String) {
        mediaAction("Hide controls")
        val resting = settledSubtitles()
        val room = resting.videoBottom - resting.dialogue.last
        assertTrue("$screen: $resting", room in resting.videoHeight / 25..resting.videoHeight / 18)
        assertTrue("$screen: $resting", resting.dialogue.last <= resting.gestureBarTop)

        showControls()
        val lifted = settledSubtitles()
        val timeline = compose.onAllNodesWithTag("viewer-timeline-track", useUnmergedTree = true).fetchSemanticsNodes().minOf { it.boundsInWindow.top }
        assertTrue("$screen: $lifted under a timeline at $timeline", lifted.dialogue.last < timeline)
        assertEquals("$screen: the text keeps its size", resting.dialogue.count(), lifted.dialogue.count())
        assertEquals("$screen: the sign stays", resting.sign, lifted.sign)
    }

    private fun settledSubtitles(): SubtitlesOnScreen {
        var last: SubtitlesOnScreen? = null
        waitFor("the subtitles come to rest") {
            compose.waitForIdle()
            val now = subtitles()
            (now != null && now == last).also { last = now }
        }
        return checkNotNull(last)
    }

    private fun subtitles(): SubtitlesOnScreen? = onActivity { activity ->
        val root = activity.window.decorView
        val overlay = root.descendants().filterIsInstance<ViewerSubtitleOverlay>().firstOrNull { it.isShown && it.width > 0 } ?: return@onActivity null
        val bitmap = Bitmap.createBitmap(overlay.width, overlay.height, Bitmap.Config.ARGB_8888).also { overlay.draw(Canvas(it)) }
        val pixels = IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
        val top = IntArray(2).also(overlay::getLocationInWindow)[1]
        val inked = (0 until bitmap.height).filter { y -> (0 until bitmap.width).any { x -> Color.alpha(pixels[y * bitmap.width + x]) != 0 } }.map { it + top }
        bitmap.recycle()
        val (sign, dialogue) = inked.partition { it < top + overlay.height / 4 }
        if (sign.isEmpty() || dialogue.isEmpty()) return@onActivity null
        val gestureBar = root.rootWindowInsets.getInsets(WindowInsets.Type.navigationBars()).bottom
        SubtitlesOnScreen(sign.first()..sign.last(), dialogue.first()..dialogue.last(), top + overlay.height, overlay.height, root.height - gestureBar)
    }

    private fun <T> onActivity(read: (Activity) -> T): T {
        var result: Result<T>? = null
        scenario.onActivity { result = runCatching { read(it) } }
        return checkNotNull(result).getOrThrow()
    }

    private fun View.descendants(): Sequence<View> =
        sequenceOf(this) + if (this is ViewGroup) children.flatMap { it.descendants() } else emptySequence()

    private data class SubtitlesOnScreen(
        val sign: IntRange, val dialogue: IntRange, val videoBottom: Int, val videoHeight: Int, val gestureBarTop: Int,
    )

    private fun openSubtitlesReading(choice: String) {
        val button = compose.onNode(hasTestTag(SUBTITLES) and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, choice))
        waitFor("the Subtitles button reads \"$choice\"", timeoutMillis = 20_000) {
            showControls()
            button.isDisplayed()
        }
        activate(button)
    }

    private fun showControls() = mediaAction("Show controls")

    private fun awaitTuning(size: String, delay: String) {
        val inPanel = hasAnyAncestor(hasTestTag("viewer-subtitle-tuning"))
        waitFor("the panel reads $size and $delay") {
            compose.onNode(hasText(size) and inPanel).isDisplayed() && compose.onNode(hasText(delay) and inPanel).isDisplayed()
        }
    }

    private companion object {
        const val SUBTITLES = "viewer-episode-subtitles"
        const val TUNING_ROW = "viewer-subtitle-tuning-row"
    }
}
