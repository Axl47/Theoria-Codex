package com.theoriacodex.app.journeys

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.media3.exoplayer.mediacodec.MediaCodecDecoderException
import com.theoriacodex.app.fixtures.series.FixtureSeries
import com.theoriacodex.app.viewer.assumeTheEmulatorDecoderWorks
import com.theoriacodex.domain.diagnostics.DiagnosticSink
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.series.Series
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.After
import org.junit.Before

abstract class SeriesJourneyFixture : AppJourneyFixture() {
    final override val withSeries = true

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

    protected fun skippingTheEmulatorDecoder(journey: () -> Unit) = try {
        journey()
    } catch (failure: Throwable) {
        assumeTheEmulatorDecoderWorks(playbackErrors.firstNotNullOfOrNull { (it.cause as? MediaCodecDecoderException)?.codecInfo?.name })
        throw failure
    }

    protected fun openFixtureSeriesPage(series: Series = FixtureSeries.manga) {
        tab("Series")
        val card = compose.onNodeWithText(series.title)
        waitFor("the Series tab lists ${series.title}") { card.isDisplayed() }
        activate(card)
    }

    protected fun openFixtureChapter(number: Int, group: String? = null, page: Int = 1) {
        val chapter = FixtureSeries.chapter(number, group)
        if (page > 1) {
            io { checkNotNull(container.series).repository.recordProgress(FixtureSeries.manga.id, chapter.address, page.toLong(), chapter.pages.toLong(), null) }
        }
        openFixtureSeriesPage()
        val matcher = hasText(chapter.name) and hasText(chapter.group, substring = true) and hasClickAction()
        val row = compose.onNode(matcher)
        waitFor("the series page lists ${chapter.name} from ${chapter.group}") { row.isDisplayed() || scrolledTo(matcher) }
        activate(row)
        awaitViewer()
    }

    protected fun openFixtureEpisode() {
        openFixtureSeriesPage(FixtureSeries.anime)
        val row = compose.onNode(hasText(FixtureSeries.EPISODE_NAME) and hasClickAction())
        waitFor("the series page lists ${FixtureSeries.EPISODE_NAME}") { row.isDisplayed() }
        activate(row)
        awaitViewer()
    }

    protected fun timelineFraction(): Float? = compose.onAllNodes(
        SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo) and hasAnyAncestor(hasTestTag("viewer-timeline-track")),
        useUnmergedTree = true,
    ).fetchSemanticsNodes().firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)?.current }

    private fun scrolledTo(matcher: SemanticsMatcher): Boolean =
        runCatching { compose.onNode(hasScrollToNodeAction()).performScrollToNode(matcher) }.isSuccess && compose.onNode(matcher).isDisplayed()

    protected fun awaitViewer() {
        waitFor("the Viewer opens", timeoutMillis = 20_000) { compose.onNodeWithContentDescription("Media actions", useUnmergedTree = true).isDisplayed() }
    }
}
