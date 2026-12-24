package com.theoriacodex.app.journeys

import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.core.net.toUri
import com.theoriacodex.app.fixtures.series.FixtureSeries
import com.theoriacodex.domain.links.TheoriaShareLink
import com.theoriacodex.domain.links.TheoriaShareLinks
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class AnimeSeasonsJourneyTest : SeriesJourneyFixture() {
    @After fun listFlat() {
        FixtureSeries.animeInSeasons = false
    }

    @Test
    fun aSeasonBasedAnimeSwitchesSeasonsFromItsHeaderAndKeepsEachEpisodeOnesProgressUnderOneFollow_adr_0256() {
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

    @Test
    fun aLinkIntoTheSecondSeasonsEpisodeOnePlaysThatEpisodeAtItsTimestamp_adr_0240() {
        FixtureSeries.animeInSeasons = true
        val (later, earlier) = FixtureSeries.seasonEpisodes
        val anime = FixtureSeries.anime
        val link = TheoriaShareLink.Series(anime.id.source, anime.id.address, anime.title, later.address, 1f, positionSeconds = SHARED_SECONDS)
        launch(TheoriaShareLinks.encode(link).toUri())

        val shared = compose.onNode(hasText("Shared · 0:0$SHARED_SECONDS · ${later.season} · ${FixtureSeries.EPISODE_NAME}"))
        waitFor("the series page names the shared episode", timeoutMillis = 30_000) { shared.isDisplayed() }
        activate(compose.onNode(hasText("Open") and hasClickAction()))
        awaitViewer()
        waitFor("the shared episode plays", timeoutMillis = 30_000) { (timelineFraction() ?: 0f) > PLAYED_FRACTION }
        pressSystemBack()

        val repository = checkNotNull(container.series).repository
        waitFor("the second season's Episode 1 keeps progress from the shared time, the first's none") {
            val positions = io { repository.entries(anime.id) }.associate { it.entry.address to it.position }
            (positions[later.address] ?: 0) >= SHARED_SECONDS * 1_000L && positions[earlier.address] == 0L
        }
    }

    @Test
    fun anEpisodeRegroupedWhileItPlaysKeepsSavingWhereContinueLooks_adr_0256() {
        launch()
        openFixtureEpisode()
        waitFor("the episode plays", timeoutMillis = 30_000) { (timelineFraction() ?: 0f) > PLAYED_FRACTION }
        val repository = checkNotNull(container.series).repository
        val regrouped = FixtureSeries.seasonEpisodes.last()
        fun position() = io { repository.entries(FixtureSeries.anime.id) }.single().position
        io { repository.store(FixtureSeries.anime, listOf(regrouped)) }
        val before = position()

        waitFor("playback after the regrouping reaches the episode listed now", timeoutMillis = 40_000) { position() > before }
        assertEquals(regrouped.address, io { repository.series(FixtureSeries.anime.id) }?.lastOpenedEntry)
        pressSystemBack()
    }

    private companion object {
        const val PLAYED_FRACTION = 0.02f
        const val SHARED_SECONDS = 2L
    }
}
