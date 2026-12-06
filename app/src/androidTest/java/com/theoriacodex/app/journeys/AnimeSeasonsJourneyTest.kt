package com.theoriacodex.app.journeys

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithText
import com.theoriacodex.app.fixtures.series.FixtureSeries
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class AnimeSeasonsJourneyTest : SeriesJourneyFixture() {
    @After fun listFlat() {
        FixtureSeries.animeInSeasons = false
    }

    @Test
    fun aSeasonBasedAnimeSwitchesSeasonsFromItsHeaderAndKeepsEachEpisodeOnesProgressUnderOneFollow_adr_0256() = skippingTheEmulatorDecoder {
        FixtureSeries.animeInSeasons = true
        launch()
        openFixtureSeriesPage(FixtureSeries.anime)
        val seasonOne = compose.onNodeWithText("Season 1 · 1 episode")
        waitFor("the page opens on the season to continue") { seasonOne.isDisplayed() }

        activate(seasonOne)
        activate(compose.onNodeWithText("Season 2"))
        waitFor("the header switches to the second season") { compose.onNodeWithText("Season 2 · 1 episode").isDisplayed() }
        activate(compose.onNode(hasText(FixtureSeries.EPISODE_NAME) and hasClickAction()))
        awaitViewer()
        waitFor("the second season's episode plays", timeoutMillis = 30_000) { (timelineFraction() ?: 0f) > PLAYED_FRACTION }
        pressSystemBack()

        val continuing = compose.onNode(hasText("Season 2 · ${FixtureSeries.EPISODE_NAME}", substring = true) and hasClickAction())
        waitFor("Continue names the episode with its season") { continuing.isDisplayed() }
        val (later, earlier) = FixtureSeries.seasonEpisodes.map { it.address }
        val repository = checkNotNull(container.series).repository
        waitFor("only the second season's Episode 1 has progress") {
            val positions = io { repository.entries(FixtureSeries.anime.id) }.associate { it.entry.address to it.position }
            (positions[later] ?: 0) > 0 && positions[earlier] == 0L
        }
        assertEquals(1, io { repository.observeFollowed().first() }.count { it.series.id == FixtureSeries.anime.id })
    }

    private companion object {
        const val PLAYED_FRACTION = 0.02f
    }
}
