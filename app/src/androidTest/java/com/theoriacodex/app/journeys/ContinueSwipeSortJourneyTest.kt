package com.theoriacodex.app.journeys

import android.content.Context
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import com.theoriacodex.app.codex.profileScopedCodexId
import com.theoriacodex.app.ui.IN_PROGRESS_HIDDEN_PREFERENCES
import com.theoriacodex.app.ui.routes.activeRecommendationProfile
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.down
import androidx.compose.ui.test.moveTo
import androidx.compose.ui.test.up
import androidx.compose.ui.test.performTouchInput
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.data.repository.ReadingPosition
import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class ContinueSwipeSortJourneyTest : AppJourneyFixture() {
    override fun customizePost(index: Int, post: Post): Post {
        if (index != GALLERY) return post
        val pages = List(PAGES) { page -> solidImage("$index-$page", Color.HSVToColor(floatArrayOf(page * 360f / PAGES, 0.7f, 0.9f))) }
        return post.copy(preview = pages.first(), full = pages.first(), media = pages, mediaCount = PAGES)
    }

    private fun gallery() = posts.getValue(SourceKey.PIXIV)[GALLERY]

    private fun inProgressShown() = compose.onAllNodesWithTag("history-in-progress").fetchSemanticsNodes().isNotEmpty()

    @Before
    fun forgetHiddenItems() {
        InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences(IN_PROGRESS_HIDDEN_PREFERENCES, Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun readGalleryHalfway() = io {
        container.data.recentsRepository.recordWatchedPost(gallery(), ViewerStreamSource.SEARCH, null, RecentPostSection.WATCHED, RESUME_PAGE)
        container.data.readingPositions.record(ReadingPosition(gallery().id, RecentPostSection.WATCHED, RESUME_PAGE, System.currentTimeMillis()))
    }

    @Test
    fun historyListsNothingInProgressWithNothingHalfRead() {
        launch()
        library(LibrarySection.History)
        check(!inProgressShown()) { "In progress showed with nothing half read" }
    }

    @Test
    fun aHalfReadGalleryResumesOnItsSavedPageFromHistory() {
        readGalleryHalfway()
        launch()
        library(LibrarySection.History)
        waitFor("In progress is listed") { inProgressShown() }
        activate(compose.onNodeWithText(checkNotNull(gallery().title)))
        waitFor("the Viewer resumes on page $RESUME_PAGE") { compose.onNodeWithContentDescription("Page $RESUME_PAGE of $PAGES").isDisplayed() }
    }

    @Test
    fun hidingCanBeUndoneAndOtherwiseSurvivesARelaunch() {
        readGalleryHalfway()
        launch()
        library(LibrarySection.History)
        val hide = "Hide ${gallery().title}"
        waitFor("In progress is listed") { inProgressShown() }

        activate(compose.onNodeWithContentDescription(hide))
        waitFor("the item is hidden") { !inProgressShown() && compose.onNodeWithText("Hidden from In progress").isDisplayed() }
        activate(compose.onNodeWithText("Undo"))
        waitFor("Undo lists it again") { inProgressShown() }

        activate(compose.onNodeWithContentDescription(hide))
        waitFor("the item is hidden again") { !inProgressShown() }
        coldGraphRelaunch()
        library(LibrarySection.History)
        waitFor("History is shown") { compose.onNodeWithText("Today").isDisplayed() }
        check(!inProgressShown()) { "a hidden item returned after relaunch" }
    }

    @Test
    fun sortUnfiledOffersOnlyLikesInNoCodexAndSavesToASuggestedCodex() {
        val liked = posts.getValue(SourceKey.PIXIV).take(3)
        val filed = io {
            val profile = container.settings.observeSettings().first().activeRecommendationProfile()
            liked.forEach { post -> container.workflows.likesCodexSync.toggle(profile, post, post.canonicalTags) }
            container.content.ensureCodex(profileScopedCodexId("profile-main", "sorted"), "Sorted").also {
                container.content.addItems(it.codexId, listOf(liked[0]))
            }
        }
        launch()
        library(LibrarySection.Saved)
        activate(compose.onNodeWithText("Likes"))
        waitFor("the Sort unfiled chip is displayed") { compose.onNodeWithText("Sort unfiled").isDisplayed() }
        activate(compose.onNodeWithText("Sort unfiled"))
        val deck = compose.onNodeWithTag("triage-deck")
        waitFor("the deck is displayed") { deck.isDisplayed() }
        waitFor("the deck holds the two unfiled likes") { compose.onNodeWithText("1 / 2").isDisplayed() }

        deck.performTouchInput {
            down(Offset(width * 0.5f, height * 0.6f))
            moveTo(Offset(width * 0.5f, height * 0.3f))
            moveTo(Offset(width * 0.335f, height * 0.14f))
            advanceEventTime(400)
            up()
        }
        waitFor("one like is saved to the suggested codex") { io { container.content.observeCodexItems(filed.codexId).first().size == 2 } }
        assertEquals(2, io { container.content.observeCodexItems(filed.codexId).first().size })
    }

    private companion object {
        const val GALLERY = 3
        const val PAGES = 8
        const val RESUME_PAGE = 5
    }
}
