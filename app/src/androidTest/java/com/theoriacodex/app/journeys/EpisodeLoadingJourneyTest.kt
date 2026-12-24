package com.theoriacodex.app.journeys

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.fixtures.series.FixtureSeries
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeLoadingJourneyTest : SeriesJourneyFixture() {
    private val spinner get() = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate))
    private var lookup = CompletableDeferred<Unit>()

    @After fun answerLookups() {
        lookup.complete(Unit)
        FixtureSeries.episodeLookup = null
        FixtureSeries.animeSourceDown = false
        FixtureSeries.animeInSeasons = false
    }

    @Test
    fun aLoadingEpisodeIsBlackUnderASpinnerFromItsPageAndFromContinueAfterARestart_adr_0181() {
        giveTheAnimeARedCover()
        holdLookups()
        launch()
        openFixtureEpisode()
        assertLoadsBlackUnderASpinner("opened from its page")
        pressSystemBack()

        coldGraphRelaunch {
            giveTheAnimeARedCover()
            io { checkNotNull(container.series).repository.recordProgress(FixtureSeries.anime.id, FixtureSeries.episode.address, LEFT_AT_MS, LENGTH_MS, null) }
            holdLookups()
        }
        openFixtureSeriesPage(FixtureSeries.anime)
        val carryOn = compose.onNode(hasText("Continue watching", substring = true) and hasClickAction())
        waitFor("the series page offers to continue") { carryOn.isDisplayed() }
        assertTrue("the series page shows the cover", coverShare() > SHOWN)
        activate(carryOn)
        awaitViewer()
        assertLoadsBlackUnderASpinner("continued after a restart")
    }

    @Test
    fun theNextAndPreviousEpisodeAndAnActivityRebuiltWhileLoadingNeverShowTheCover_adr_0181() {
        FixtureSeries.animeInSeasons = true
        giveTheAnimeARedCover()
        holdLookups()
        launch()
        openFixtureEpisode()
        waitFor("the first lookup is held") { spinner.isDisplayed() }
        scenario.recreate()
        awaitViewer()
        assertLoadsBlackUnderASpinner("rebuilt while it loaded")

        listOf("Next episode", "Previous episode").forEach { step ->
            mediaAction("Show controls")
            activate(compose.onNodeWithContentDescription(step))
            repeat(HELD_LOOKS) { assertNoCover("reached with $step") }
            awaitPlaying("reached with $step")
        }
    }

    @Test
    fun aDownloadedEpisodeNeverShowsItsCover_adr_0181() {
        giveTheAnimeARedCover()
        launch()
        val downloads = checkNotNull(container.series).downloads
        io {
            downloads.download(FixtureSeries.anime.id, listOf(FixtureSeries.episode.address))
            check(downloads.drain(automatic = false).downloaded == 1) { "The episode did not download" }
        }
        FixtureSeries.animeSourceDown = true
        openFixtureEpisode()
        waitFor("the series page leaves the screen") { coverShare() < SHOWN }
        awaitPlaying("opened from its download")
    }

    private fun assertLoadsBlackUnderASpinner(how: String) {
        waitFor("the episode $how spins while its address is looked up") { spinner.isDisplayed() }
        waitFor("the series page leaves the screen") { coverShare() < SHOWN }
        repeat(HELD_LOOKS) {
            assertTrue("the episode $how stopped spinning while it was looked up", spinner.isDisplayed())
            assertNoCover(how)
        }
        lookup.complete(Unit)
        awaitPlaying(how)
    }

    private fun awaitPlaying(how: String) = waitFor("the episode $how plays", timeoutMillis = 30_000) {
        assertNoCover(how)
        videoShare() > PLAYING && !spinner.isDisplayed()
    }

    private fun assertNoCover(how: String) {
        assertTrue("the episode $how shows its cover while it loads", coverShare() < SHOWN)
        assertTrue("the episode $how shows its first frame stretched over the page", videoShare() < STRETCHED)
    }

    private fun coverShare() = screenShare { Color.red(it) > 80 && Color.green(it) < 40 && Color.blue(it) < 40 }

    private fun videoShare() = screenShare { Color.blue(it) in 90..220 && Color.red(it) < 80 && Color.green(it) in 40..120 }

    private fun screenShare(matches: (Int) -> Boolean): Float {
        val screen = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        val sample = Bitmap.createScaledBitmap(screen, SAMPLE_SIDE, SAMPLE_SIDE, false)
        val pixels = IntArray(SAMPLE_SIDE * SAMPLE_SIDE).also { sample.getPixels(it, 0, SAMPLE_SIDE, 0, 0, SAMPLE_SIDE, SAMPLE_SIDE) }
        return pixels.count(matches) / pixels.size.toFloat()
    }

    private fun giveTheAnimeARedCover() = io {
        checkNotNull(container.series).repository.store(
            FixtureSeries.anime.copy(coverUrl = solidPoster("episode-cover", Color.RED).url),
            if (FixtureSeries.animeInSeasons) FixtureSeries.seasonEpisodes else listOf(FixtureSeries.episode),
        )
    }

    private fun holdLookups() {
        lookup = CompletableDeferred()
        FixtureSeries.episodeLookup = lookup
    }

    private companion object {
        const val LEFT_AT_MS = 9_000L
        const val LENGTH_MS = 30_000L
        const val HELD_LOOKS = 10
        const val SAMPLE_SIDE = 100
        const val SHOWN = 0.005f
        const val PLAYING = 0.1f
        const val STRETCHED = 0.5f
    }
}
