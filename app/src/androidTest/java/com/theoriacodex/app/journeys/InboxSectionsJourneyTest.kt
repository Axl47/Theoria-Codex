package com.theoriacodex.app.journeys

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.theoriacodex.app.IncomingDelivery
import com.theoriacodex.app.LatestDelivery
import com.theoriacodex.app.checks.observeUnits
import com.theoriacodex.app.fixtures.series.FixtureSeries
import com.theoriacodex.app.library.LIBRARY_SETTINGS_TAG
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.series.SeriesLink
import com.theoriacodex.data.checks.CheckUnitKind
import com.theoriacodex.data.checks.UnitAlert
import com.theoriacodex.data.checks.seriesUnitId
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.markKey
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InboxSectionsJourneyTest : SeriesJourneyFixture() {
    @Test
    fun theInboxListsEachKindUnderAHeadingThatStaysCollapsedAfterARestart() {
        val query = Query.newest(SourceKey.PIXIV).withIncludeTermsAsRequired(listOf(SearchTerm("landscape")))
        val saved = io { container.data.savedSearches.save("Landscapes", RecentSearchEntry(query, "landscapes", 1)) }
        launch()
        fillInbox(saved.id)
        openInbox()
        val headings = listOf("Followed (1)", "Searches (1)", "Series (1)", "Anime (1)")
        waitFor("every kind has an open section") { headings.all { state(it) == "Expanded" } }
        assertEquals(headings, headings.sortedBy { compose.onNode(heading(it)).fetchSemanticsNode().positionInRoot.y })
        waitFor("the series is listed") { listed(FixtureSeries.TITLE) && listed(FixtureSeries.ANIME_TITLE) }

        activate(compose.onNode(heading("Series (1)")))
        waitFor("only the series section collapses") {
            state("Series (1)") == "Collapsed" && !listed(FixtureSeries.TITLE) && listed(FixtureSeries.ANIME_TITLE)
        }

        coldGraphRelaunch()
        openInbox()
        waitFor("the sections are as they were left") { state("Series (1)") == "Collapsed" && state("Anime (1)") == "Expanded" }
        check(!listed(FixtureSeries.TITLE)) { "a collapsed section lists its series after a restart" }

        io {
            container.data.uiRestoreRepository.updateUnitAlerts { alerts ->
                val id = seriesUnitId(FixtureSeries.anime.id).value
                alerts + (id to alerts.getValue(id).copy(pending = 3, since = 0L))
            }
        }
        waitFor("a skipped anime moves to a collapsed Skipped") {
            state("Skipped (1)") == "Collapsed" && state("Anime (1)") == null && !listed(FixtureSeries.ANIME_TITLE)
        }
        activate(compose.onNode(heading("Skipped (1)")))
        waitFor("a skipped row says what it is") { compose.onNode(row(FixtureSeries.ANIME_TITLE) and hasText("Anime")).isDisplayed() }
    }

    @Test
    fun aNotificationOpensTheInboxOnceFromAnyScreen_adr_0250() {
        val query = Query.newest(SourceKey.PIXIV).withIncludeTermsAsRequired(listOf(SearchTerm("landscape")))
        val saved = io { container.data.savedSearches.save("Landscapes", RecentSearchEntry(query, "landscapes", 1)) }
        launch()
        fillInbox(saved.id)
        openSettings()
        waitFor("Settings covers Library") { compose.onNodeWithText("Recommendation profile").isDisplayed() }

        LatestDelivery.offer(IncomingDelivery.Inbox())
        waitFor("the Inbox opens over Library") { state("Searches (1)") == "Expanded" }
        assertNull(LatestDelivery.waiting.value)

        scenario.recreate()
        waitFor("the Inbox stays open") { state("Searches (1)") == "Expanded" }
        pressSystemBack()
        waitFor("Back closes it for good") { state("Searches (1)") == null && compose.onNodeWithTag(LIBRARY_SETTINGS_TAG).isDisplayed() }
    }

    @Test
    fun aSeriesNotificationTappedAfterTheInboxOneOpensAlone_adr_0246() {
        val query = Query.newest(SourceKey.PIXIV).withIncludeTermsAsRequired(listOf(SearchTerm("landscape")))
        val saved = io { container.data.savedSearches.save("Landscapes", RecentSearchEntry(query, "landscapes", 1)) }
        launch()
        fillInbox(saved.id)
        library(LibrarySection.Saved)
        compose.runOnUiThread {
            LatestDelivery.offer(IncomingDelivery.Inbox())
            LatestDelivery.offer(IncomingDelivery.Series(SeriesLink(FixtureSeries.anime.id)))
        }
        waitFor("the series page opens") { compose.onNodeWithText(FixtureSeries.EPISODE_NAME).isDisplayed() }
        assertNull(LatestDelivery.waiting.value)
        pressSystemBack()
        waitFor("Back returns to Library with no Inbox") {
            compose.onNodeWithTag(LIBRARY_SETTINGS_TAG).isDisplayed() && state("Followed (1)") == null
        }
    }

    private fun fillInbox(savedSearch: String) {
        waitFor("the launch new-posts check finishes", timeoutMillis = 15_000) {
            io { savedSearch in container.data.uiRestoreRepository.observeSavedSearchNewPosts().first().marks }
        }
        val post = posts.getValue(SourceKey.PIXIV).first().id
        val now = System.currentTimeMillis()
        io {
            container.data.uiRestoreRepository.updateSavedSearchNewPosts {
                it.copy(marks = mapOf(savedSearch to NewPostMarks(emptyList(), listOf(post.markKey()), now)))
            }
            container.data.uiRestoreRepository.updateUnitAlerts { alerts ->
                alerts + listOf(FixtureSeries.manga, FixtureSeries.anime)
                    .associate { seriesUnitId(it.id).value to UnitAlert(baselineAt = 1L, witness = "0") }
            }
            container.data.settingsRepository.updateSettings { current ->
                val artist = CreatorProfile(SourceKey.PIXIV, "Aster Vale", "aster", uploadsQuery = "user:aster")
                current.copy(followedCreators = listOf(FollowedCreator(
                    artist, "aster", NewPostMarks(latestPostIds = listOf(post.sourcePostId), checkedAtEpochMs = now), attemptedAtEpochMs = now,
                )))
            }
        }
        waitFor("one creator, one search and two series have something new") {
            io { container.observeUnits().first().units.filter { it.unread > 0 }.groupingBy { it.kind }.eachCount() } ==
                mapOf(CheckUnitKind.SERIES to 2, CheckUnitKind.CREATOR to 1, CheckUnitKind.SEARCH to 1)
        }
    }

    private fun openInbox() {
        library(LibrarySection.Saved)
        activate(compose.onNodeWithContentDescription("Inbox"))
    }

    private fun heading(text: String) = hasText(text) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    private fun state(heading: String): String? = compose.onAllNodes(heading(heading)).fetchSemanticsNodes()
        .singleOrNull()?.config?.getOrNull(SemanticsProperties.StateDescription)

    private fun listed(title: String): Boolean =
        compose.onAllNodes(row(title)).fetchSemanticsNodes().isNotEmpty()

    private fun row(title: String) = hasText(title) and hasClickAction() and hasAnyAncestor(hasAnyDescendant(heading("Followed (1)")))
}
