package com.theoriacodex.app.journeys

import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.data.repository.FirstPageStore
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.RecommendationProfile
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CompletableDeferred
import org.junit.Test

class LiveShelfLaunchJourneyTest : AppJourneyFixture() {
    @Test
    fun theFollowedShelfPaintsItsLastPageAtColdStartAndTheRefreshReplacesIt_adr_0337() {
        keepFollowedShelf(listOf(PIXIV_FOLLOW))
        val uploads = posts.getValue(SourceKey.PIXIV)
        val newer = (0 until 5).map { i -> uploads.first().copy(id = PostId(SourceKey.PIXIV, "journey-new-$i"), createdAtEpochMs = 5_000L + i) }
        posts = posts + (SourceKey.PIXIV to newer + uploads.drop(newer.size))
        val newest = newer.last().id
        val gate = relaunchHoldingCreatorPosts()
        library(LibrarySection.Saved)
        waitFor("the kept page shows while creator posts are held") { shows(PostId(SourceKey.PIXIV, "journey-19")) }
        check(!loading()) { "the Followed shelf shows its loading line beside kept posts" }
        check(!shows(newest)) { "a fresh post showed while creator posts were held" }
        gate.complete(Unit)
        waitFor("the refresh replaces the kept page and shows its newest post") { shows(newest) }
    }

    @Test
    fun anotherProfileSeesNoKeptShelfAtColdStart_adr_0337() {
        keepFollowedShelf(listOf(PIXIV_FOLLOW))
        val gate = relaunchHoldingCreatorPosts { switchProfile() }
        library(LibrarySection.Saved)
        holdsNoKeptPost(PostId(SourceKey.PIXIV, "journey-19"))
        gate.complete(Unit)
        waitFor("the second profile's shelf loads") { shows(PostId(SourceKey.PIXIV, "journey-19")) }
    }

    @Test
    fun switchingProfileWhileTheKeptShelfShowsDropsIt_adr_0337() {
        keepFollowedShelf(listOf(PIXIV_FOLLOW))
        val gate = relaunchHoldingCreatorPosts()
        library(LibrarySection.Saved)
        waitFor("the kept page shows") { shows(PostId(SourceKey.PIXIV, "journey-19")) }
        switchProfile()
        waitFor("the kept page is gone after the switch") { loading() && !shows(PostId(SourceKey.PIXIV, "journey-19")) }
        gate.complete(Unit)
        waitFor("the second profile's shelf loads") { shows(PostId(SourceKey.PIXIV, "journey-19")) }
    }

    @Test
    fun aShelfKeptBeforeAnUnfollowShowsNothing_adr_0337() {
        keepFollowedShelf(listOf(PIXIV_FOLLOW, GELBOORU_FOLLOW))
        val gate = relaunchHoldingCreatorPosts { follow(listOf(PIXIV_FOLLOW)) }
        library(LibrarySection.Saved)
        holdsNoKeptPost(PostId(SourceKey.GELBOORU, "journey-19"))
        gate.complete(Unit)
        waitFor("the remaining follow's posts load") { shows(PostId(SourceKey.PIXIV, "journey-19")) }
        check(!shows(PostId(SourceKey.GELBOORU, "journey-19"))) { "the unfollowed creator's post came back" }
    }

    private fun keepFollowedShelf(follows: List<FollowedCreator>) {
        follow(follows)
        launch()
        library(LibrarySection.Saved)
        waitFor("the Followed shelf loads") { follows.all { shows(PostId(it.creator.source, "journey-19")) } }
        waitFor("the Followed shelf is kept") {
            container.data.storageDirectory.resolve(FirstPageStore.FOLLOWED_SHELF_FILE_NAME).exists()
        }
    }

    private fun relaunchHoldingCreatorPosts(beforeLaunch: () -> Unit = {}): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        coldGraphRelaunch {
            container.registry.creatorPostsGate = gate
            beforeLaunch()
        }
        return gate
    }

    private fun holdsNoKeptPost(id: PostId) {
        waitFor("the Followed shelf is loading") { loading() }
        repeat(4) {
            Thread.sleep(500)
            compose.waitForIdle()
            check(!shows(id)) { "a kept post showed: $id" }
        }
    }

    private fun follow(follows: List<FollowedCreator>) {
        val now = System.currentTimeMillis()
        io {
            container.data.settingsRepository.updateSettings { current ->
                current.copy(followedCreators = follows.map { it.copy(marks = it.marks.copy(checkedAtEpochMs = now), attemptedAtEpochMs = now) })
            }
        }
    }

    private fun switchProfile() = io {
        container.data.settingsRepository.updateSettings { current ->
            current.copy(
                recommendationProfiles = current.recommendationProfiles + RecommendationProfile(SECOND_PROFILE, "Second"),
                activeProfileId = SECOND_PROFILE,
            )
        }
    }

    private fun loading() = compose.onAllNodesWithText("Loading posts…").fetchSemanticsNodes().isNotEmpty()

    private fun shows(id: PostId) = compose.onAllNodesWithTag(searchCardTestTag(id)).fetchSemanticsNodes().isNotEmpty()

    private companion object {
        const val SECOND_PROFILE = "journey-second"
        val PIXIV_FOLLOW = FollowedCreator(
            CreatorProfile(SourceKey.PIXIV, "Journey artist", "journey-artist", uploadsQuery = "journey-artist"), "journey-pixiv",
        )
        val GELBOORU_FOLLOW = FollowedCreator(
            CreatorProfile(SourceKey.GELBOORU, "Journey artist", "journey-artist", uploadsQuery = "journey-artist"), "journey-gelbooru",
        )
    }
}
