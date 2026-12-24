package com.theoriacodex.app.journeys

import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.theoriacodex.app.fixtures.JourneyTestActivity
import com.theoriacodex.data.repository.CreatorFollowsRepository
import com.theoriacodex.data.repository.FollowedCreator
import kotlinx.coroutines.flow.first
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.SeriesUpdateInterval
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Test

class CreatorFollowJourneyTest : AppJourneyFixture() {
    @Test
    fun theFirstFollowAsksForNotificationsAndDecliningKeepsTheFollow() {
        openCreatorPage()
        val asked = JourneyTestActivity.notificationAsks.get()
        activate(compose.onNodeWithText("Follow"))
        waitFor("the notification permission is asked once") { JourneyTestActivity.notificationAsks.get() == asked + 1 }
        waitFor("the creator is followed") { follows().size == 1 }
        waitFor("Following button is shown") { compose.onAllNodesWithText("Following").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun someoneWhoAlreadySavedASearchIsAskedForNotificationsOnceWhileChecksAreOn() {
        io {
            container.data.savedSearches.save("Landscapes", RecentSearchEntry(Query.newest(SourceKey.PIXIV), "landscapes", 1))
            container.data.settingsRepository.updateSettings { it.copy(seriesUpdateInterval = SeriesUpdateInterval.OFF) }
        }
        val asked = JourneyTestActivity.notificationAsks.get()
        launch()
        library(LibrarySection.Saved)
        assertEquals("nobody is asked while checks are off", asked, JourneyTestActivity.notificationAsks.get())

        io { container.data.settingsRepository.updateSettings { it.copy(seriesUpdateInterval = SeriesUpdateInterval.HOURS_12) } }
        waitFor("the notification permission is asked") {
            JourneyTestActivity.notificationAsks.get() == asked + 1 && io { container.data.uiRestoreRepository.wereNotificationsAsked() }
        }

        coldGraphRelaunch()
        library(LibrarySection.Saved)
        assertEquals("a restart does not ask again", asked + 1, JourneyTestActivity.notificationAsks.get())
    }

    @Test
    fun unfollowingOffersUndoInTheButtonAndUndoRestoresTheSameFollow() {
        openCreatorPage()
        activate(compose.onNodeWithText("Follow"))
        waitFor("one creator is followed") { follows().size == 1 }
        waitFor("the cards on screen count as seen for the follow") { follows().single().marks.userSeenPostIds.isNotEmpty() }
        compose.waitForIdle()
        val followed = follows().single()

        activate(compose.onNodeWithText("Following"))
        waitFor("no creators are followed") { follows().isEmpty() }
        activate(compose.onNodeWithContentDescription("Unfollowed", substring = true))
        waitFor("creator is followed again") { follows().isNotEmpty() }

        assertEquals(listOf(followed), follows())
        waitFor("Following button is shown") { compose.onAllNodesWithText("Following").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun follows(): List<FollowedCreator> = io { CreatorFollowsRepository(container.data.settingsRepository).observe().first() }

    private fun openCreatorPage() = openCreatorPage(RECENT_SEARCH)

    private companion object {
        const val RECENT_SEARCH = "journey:creator-follow"
    }
}
