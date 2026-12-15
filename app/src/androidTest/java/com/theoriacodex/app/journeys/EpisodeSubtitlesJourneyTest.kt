package com.theoriacodex.app.journeys

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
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

    private fun openSubtitlesReading(choice: String) {
        val button = compose.onNode(hasTestTag(SUBTITLES) and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, choice))
        waitFor("the Subtitles button reads \"$choice\"", timeoutMillis = 20_000) {
            showControls()
            button.isDisplayed()
        }
        activate(button)
    }

    private fun showControls() {
        val media = compose.onNodeWithContentDescription("Media actions", useUnmergedTree = true).fetchSemanticsNode()
        val show = media.config.getOrNull(SemanticsActions.CustomActions).orEmpty().firstOrNull { it.label == "Show controls" } ?: return
        compose.runOnUiThread { show.action() }
    }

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
