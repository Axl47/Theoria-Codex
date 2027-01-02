package com.theoriacodex.app.journeys

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import com.theoriacodex.app.library.LibrarySection
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.theoriacodex.app.fixtures.series.FixtureSeries
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeDownloadJourneyTest : SeriesJourneyFixture() {
    @After fun restoreSource() {
        FixtureSeries.animeSourceDown = false
    }

    @Test
    fun anEpisodeDownloadedFromItsSeriesPageShowsOfflineAndInStoragePlaysWithItsSourceDownAndDeletes_adr_0255() {
        launch()
        val before = storageUsed()
        val downloads = checkNotNull(container.series).downloads
        io { downloads.download(FixtureSeries.anime.id, listOf(FixtureSeries.episode.address), automatic = true) }

        openFixtureSeriesPage(FixtureSeries.anime)
        val marks = compose.onAllNodesWithContentDescription("Download")
        waitFor("the series page offers downloads") { marks.fetchSemanticsNodes().isNotEmpty() }
        activate(marks[marks.fetchSemanticsNodes().withIndex().minBy { it.value.boundsInRoot.top }.index])
        activate(compose.onNodeWithText("All"))
        waitFor("the menu takes over the episode waiting for Wi-Fi", timeoutMillis = 20_000) { io { downloads.drain(automatic = false) }.downloaded == 1 }
        waitFor("the episode shows as downloaded", timeoutMillis = 20_000) { shown(hasContentDescription("Delete download")) }
        pressSystemBack()

        assertTrue("the Library offline list names the anime", offlineOwners().contains(FixtureSeries.ANIME_TITLE))
        val downloaded = storageUsed()
        assertNotEquals("storage grows by the episode", before, downloaded)

        FixtureSeries.animeSourceDown = true
        openFixtureEpisode()
        waitFor("the downloaded episode plays with its source down", timeoutMillis = 30_000) { (timelineFraction() ?: 0f) > PLAYED_FRACTION }
        pressSystemBack()

        activate(compose.onNodeWithContentDescription("Delete download"))
        waitFor("the episode is no longer downloaded") { !shown(hasContentDescription("Delete download")) }
        compose.onNodeWithText("Deleted download").assertExists()
        pressSystemBack()
        waitFor("the download is gone once its Undo is", timeoutMillis = 20_000) { io { downloads.downloaded(FixtureSeries.anime.id) }.isEmpty() }

        assertTrue("the Library offline list drops the anime", !offlineOwners().contains(FixtureSeries.ANIME_TITLE))
        assertEquals("storage returns to its size before the download", before, storageUsed())
    }

    private fun storageUsed(): String {
        openSettings()
        val used = compose.onAllNodes(hasText(" used", substring = true))
        waitFor("Settings shows storage used") { used.fetchSemanticsNodes().isNotEmpty() }
        val text = used.fetchSemanticsNodes().first().config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString { it.text }
        pressSystemBack()
        return text
    }

    private fun offlineOwners(): String {
        library(LibrarySection.Codices)
        activate(compose.onNodeWithContentDescription("Library actions"))
        activate(compose.onNodeWithText("Transfers"))
        val manga = compose.onAllNodes(hasText(FixtureSeries.TITLE) and inSheet)
        waitFor("the offline list opens with the fixture manga") { manga.fetchSemanticsNodes().isNotEmpty() }
        val names = compose.onAllNodes(hasText(FixtureSeries.ANIME_TITLE) and inSheet).fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }.joinToString()
        pressSystemBack()
        return names
    }

    private fun shown(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    private val inSheet = hasAnyAncestor(hasTestTag("library-transfers"))

    private companion object {
        const val PLAYED_FRACTION = 0.02f
    }
}
