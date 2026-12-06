package com.theoriacodex.app.journeys

import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException
import com.theoriacodex.app.fixtures.JourneyTestActivity
import com.theoriacodex.app.fixtures.series.FixtureSeries
import com.theoriacodex.app.viewer.assumeTheEmulatorDecoderWorks
import com.theoriacodex.domain.diagnostics.DiagnosticSink
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.Post
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SeriesBridgesJourneyTest : SeriesJourneyFixture() {
    private val playbackErrors = CopyOnWriteArrayList<Throwable>()
    private var previousSink: DiagnosticSink? = null

    @Before
    fun recordPlaybackErrors() {
        previousSink = Diagnostics.install { area, message, error ->
            if (area == "playback" && message.startsWith("Viewer video error") && error != null) playbackErrors += error
            previousSink?.record(area, message, error)
        }
    }

    @After
    fun restoreDiagnostics() {
        previousSink?.let(Diagnostics::install)
    }

    override fun customizePost(index: Int, post: Post): Post =
        if (index == SERIES_POST) post.copy(taxonomy = listOf(PostTaxonomyTerm(value = FixtureSeries.TAG, facet = SearchFacet.SERIES))) else post

    @Test
    fun holdingAPostsSeriesTagSearchesTheSeriesTabForIt() {
        openSearchPost(SERIES_POST, RECENT_SEARCH)
        activate(compose.onNodeWithContentDescription("Info"))
        val chip = hasText(FixtureSeries.TAG) and SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription)
        waitFor("the info sheet shows the series tag") { compose.onAllNodes(chip).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(chip)[0].performTouchInput { longClick() }
        val title = FixtureSeries.TAG.replace('_', ' ')
        activate(compose.onNodeWithText("Find $title in Series"))

        waitFor("the Series tab searches for \"$title\"") { editableText("Series search input") == title }
    }

    @Test
    fun aSeriesPageOffersFindArtWhichOpensSearchWithTheTitleReady() {
        launch()
        openFixtureSeriesPage()
        waitFor("the series page opens") { compose.onNodeWithContentDescription("More options").isDisplayed() }
        val searchesBefore = container.registry.requests.size
        activate(compose.onNodeWithContentDescription("More options"))
        activate(compose.onNodeWithText("Find art"))

        waitFor("Search opens its composer with the title typed in", diagnostics = { "input holds ${editableText("Search query input")}; ${shownLabels()}" }) { editableText("Search query input") == FixtureSeries.TITLE }
        assertEquals("Find art only prepares the search", searchesBefore, container.registry.requests.size)
    }

    @Test
    fun lookingUpAChapterPageLooksUpThatPage() {
        launch()
        openFixtureChapter(number = 1, page = 2)
        JourneyTestActivity.lastGrab = null
        lookUp()

        waitFor("the look-up sheet answers for the page", timeoutMillis = 20_000) { lookUpAnswered() }
        val grabbed = checkNotNull(JourneyTestActivity.lastGrab).let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        val secondPage = FixtureSeries.pageColor(FixtureSeries.pageUrl(FixtureSeries.chapter(1), 1))
        assertEquals("the grab is of page 2", secondPage, grabbed.getPixel(grabbed.width / 2, grabbed.height / 2))
    }

    @Test
    fun lookingUpAFrameLeavesAPausedEpisodePausedWhereItWas() = skippingTheEmulatorDecoder {
        launch()
        openFixtureEpisode()
        waitFor("the episode plays past its start", timeoutMillis = 30_000) { (timelineFraction() ?: 0f) > PLAYED_FRACTION }
        showControls("Pause")
        activate(compose.onNodeWithContentDescription("Pause"))
        waitFor("the episode is paused") { compose.onAllNodes(hasContentDescription("Play")).fetchSemanticsNodes().isNotEmpty() }
        openInfo()
        val beforeLookUp = settledFraction()
        tapLookUp()
        waitFor("the look-up sheet answers for the frame", timeoutMillis = 20_000) { lookUpAnswered() }
        pressSystemBack()
        waitFor("the look-up sheet closes") { !lookUpAnswered() }

        showControls("Play")
        waitFor("the timeline shows again") { timelineFraction() != null }
        SystemClock.sleep(SETTLE_MS)
        val after = checkNotNull(timelineFraction())
        assertTrue("the episode moved from $beforeLookUp to $after", abs(after - beforeLookUp) < STILL_FRACTION)
    }

    private fun settledFraction(): Float {
        var last = checkNotNull(timelineFraction())
        repeat(SETTLE_READS) {
            SystemClock.sleep(SETTLE_MS)
            val now = checkNotNull(timelineFraction())
            if (now == last) return now
            last = now
        }
        return last
    }

    private fun openInfo() {
        val dock = compose.onAllNodes(hasContentDescription("Info"))
        if (dock.fetchSemanticsNodes().isNotEmpty()) activate(dock[0]) else activate(compose.onNodeWithContentDescription("Media actions", useUnmergedTree = true))
        waitFor("the info sheet offers Look up", diagnostics = ::shownLabels) { compose.onAllNodes(hasContentDescription("Look up")).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun lookUp() {
        openInfo()
        tapLookUp()
    }

    private fun tapLookUp() = activate(compose.onNodeWithContentDescription("Look up"))

    private fun shownLabels(): String = compose.onAllNodes(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.Text) or SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription),
        useUnmergedTree = true,
    ).fetchSemanticsNodes().joinToString { node ->
        (node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()).toString()
    }

    private fun showControls(description: String) {
        if (compose.onAllNodes(hasContentDescription(description)).fetchSemanticsNodes().isNotEmpty()) return
        compose.onNodeWithContentDescription("Media actions", useUnmergedTree = true).performTouchInput { click(center) }
        waitFor("the player controls show $description") { compose.onAllNodes(hasContentDescription(description)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun hasContentDescription(value: String) = SemanticsMatcher("has description $value") { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(value) == true
    }

    private fun lookUpAnswered() = compose.onAllNodes(hasText(PICTURE_TAGS_NEEDED) or hasText(NOTHING_FOUND)).fetchSemanticsNodes().isNotEmpty()

    private fun editableText(tag: String): String? = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().firstOrNull()
        ?.config?.getOrNull(SemanticsProperties.EditableText)?.text

    private fun timelineFraction(): Float? = compose.onAllNodes(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo) and hasAnyAncestor(hasTestTag("viewer-timeline-track")),
        useUnmergedTree = true,
    ).fetchSemanticsNodes().firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.current }

    private fun skippingTheEmulatorDecoder(journey: () -> Unit) = try {
        journey()
    } catch (failure: Throwable) {
        assumeTheEmulatorDecoderWorks(playbackErrors.firstNotNullOfOrNull { (it.cause as? MediaCodecDecoderException)?.codecInfo?.name })
        throw failure
    }

    private companion object {
        const val SERIES_POST = 3
        const val RECENT_SEARCH = "journey:series-bridges"
        const val PICTURE_TAGS_NEEDED = "Tags need Picture tags"
        const val NOTHING_FOUND = "Nothing found"
        const val PLAYED_FRACTION = 0.02f
        const val STILL_FRACTION = 0.005f
        const val SETTLE_MS = 500L
        const val SETTLE_READS = 6
    }
}
