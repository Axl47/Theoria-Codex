package com.theoriacodex.app.journeys

import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.markKey
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import org.junit.Test

class SwipeNewJourneyTest : AppJourneyFixture() {
    private val uploads = CopyOnWriteArrayList<Post>()

    override fun fixturePosts(media: ImageRef): Map<SourceKey, List<Post>> {
        val fixtures = super.fixturePosts(media)
        uploads.addAll(fixtures.getValue(SourceKey.PIXIV))
        return fixtures + (SourceKey.PIXIV to uploads)
    }

    override fun customizePost(index: Int, post: Post): Post = post.copy(contentHash = "%032x".format(index))

    @Test
    fun swipingANewPostClearsItsMirrorOnTheLinkedProfileAndTheSearchThatAlsoHoldsIt() {
        val pixiv = posts.getValue(SourceKey.PIXIV).first()
        val gelbooru = posts.getValue(SourceKey.GELBOORU).first()
        val query = Query(QueryMode.Source(SourceKey.PIXIV), listOf("landscape"), emptyList(), SortMode.NEWEST, null)
        val saved = io { container.data.savedSearches.save("Landscapes", RecentSearchEntry(query, "landscapes", 1)) }
        launch()
        waitFor("the launch new-posts check finishes", timeoutMillis = 15_000) {
            io { saved.id in container.data.uiRestoreRepository.observeSavedSearchNewPosts().first().marks }
        }
        val now = System.currentTimeMillis()
        val pixivProfile = requireNotNull(pixiv.creatorProfile)
        val gelbooruProfile = requireNotNull(gelbooru.creatorProfile)
        io {
            container.data.settingsRepository.updateSettings { current ->
                current.copy(
                    followedCreators = listOf(
                        FollowedCreator(pixivProfile, "a", NewPostMarks(latestPostIds = listOf(pixiv.id.sourcePostId), checkedAtEpochMs = now)),
                        FollowedCreator(gelbooruProfile, "b", NewPostMarks(latestPostIds = listOf(gelbooru.id.sourcePostId), checkedAtEpochMs = now)),
                    ),
                    creatorAliases = listOf(listOf(pixivProfile, gelbooruProfile)),
                )
            }
            container.data.uiRestoreRepository.updateSavedSearchNewPosts { state ->
                state.copy(marks = mapOf(saved.id to NewPostMarks(emptyList(), listOf(pixiv.id.markKey()), now)))
            }
        }
        library(LibrarySection.Saved)
        waitFor("Followed counts the file both profiles posted once") {
            compose.onAllNodesWithText("2 new").fetchSemanticsNodes().isEmpty() &&
                compose.onNodeWithContentDescription("Swipe new posts in Followed").isDisplayed()
        }
        activate(compose.onNodeWithContentDescription("Swipe new posts in Followed"))
        val deck = compose.onNodeWithTag("triage-deck")
        waitFor("the deck is displayed") { deck.isDisplayed() }

        deck.performTouchInput { swipeLeft() }
        waitFor("neither profile and no search holds an unread mark") {
            io {
                container.data.settingsRepository.observeSettings().first().followedCreators.all { it.newPostIds.isEmpty() } &&
                    container.data.uiRestoreRepository.observeSavedSearchNewPosts().first().marks.values.all { it.newPostIds.isEmpty() }
            }
        }
        pressSystemBack()
        waitFor("Followed no longer counts anything new") { compose.onAllNodesWithText("1 new").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun swipingTheNewPostsOfASavedSearchMarksEachOneSeen() {
        val query = Query(QueryMode.Source(SourceKey.PIXIV), listOf("landscape"), emptyList(), SortMode.NEWEST, null)
        val saved = io { container.data.savedSearches.save("Landscapes", RecentSearchEntry(query, "landscapes", 1)) }
        launch()
        waitFor("the launch new-posts check finishes", timeoutMillis = 15_000) {
            io { saved.id in container.data.uiRestoreRepository.observeSavedSearchNewPosts().first().marks }
        }
        val fresh = uploads.last().copy(id = PostId(SourceKey.PIXIV, "swipe-new"), createdAtEpochMs = 10_000L)
        val shown = uploads.take(20).map { it.id.markKey() }
        uploads.add(0, fresh)
        io {
            container.data.uiRestoreRepository.updateSavedSearchNewPosts { state ->
                state.copy(marks = mapOf(saved.id to NewPostMarks(shown, listOf(fresh.id.markKey()) + shown, System.currentTimeMillis())))
            }
        }
        library(LibrarySection.Saved)
        waitFor("the Searches shelf shows 1 new") { compose.onAllNodesWithText("1 new").fetchSemanticsNodes().isNotEmpty() }
        waitFor("the swipe button is displayed") { compose.onNodeWithContentDescription("Swipe new posts in Searches").isDisplayed() }
        activate(compose.onNodeWithContentDescription("Swipe new posts in Searches"))
        val deck = compose.onNodeWithTag("triage-deck")
        waitFor("the deck is displayed") { deck.isDisplayed() }

        deck.performTouchInput { swipeLeft() }
        waitFor("the swiped post is no longer new") {
            io { container.data.uiRestoreRepository.observeSavedSearchNewPosts().first().marks.getValue(saved.id).newPostIds.isEmpty() }
        }
    }

    @Test
    fun swipingTheNewCardOfASavedSearchAlsoClearsTheCopyItsResultsFoldedIntoIt() {
        val query = Query(QueryMode.Source(SourceKey.PIXIV), listOf("landscape"), emptyList(), SortMode.NEWEST, null)
        val saved = io { container.data.savedSearches.save("Landscapes", RecentSearchEntry(query, "landscapes", 1)) }
        launch()
        waitFor("the launch new-posts check finishes", timeoutMillis = 15_000) {
            io { saved.id in container.data.uiRestoreRepository.observeSavedSearchNewPosts().first().marks }
        }
        val fresh = uploads.last().copy(id = PostId(SourceKey.PIXIV, "swipe-new"), createdAtEpochMs = 10_000L, contentHash = "f".repeat(32))
        val copy = fresh.copy(id = PostId(SourceKey.PIXIV, "swipe-new-copy"), createdAtEpochMs = 9_999L)
        val shown = uploads.take(20).map { it.id.markKey() }
        uploads.addAll(0, listOf(fresh, copy))
        io {
            container.data.uiRestoreRepository.updateSavedSearchNewPosts { state ->
                val latest = listOf(fresh, copy).map { it.id.markKey() } + shown
                state.copy(marks = mapOf(saved.id to NewPostMarks(shown, latest, System.currentTimeMillis())))
            }
        }
        library(LibrarySection.Saved)
        waitFor("the Searches shelf counts the folded file once") { compose.onAllNodesWithText("1 new").fetchSemanticsNodes().isNotEmpty() }
        waitFor("the swipe button is displayed") { compose.onNodeWithContentDescription("Swipe new posts in Searches").isDisplayed() }
        activate(compose.onNodeWithContentDescription("Swipe new posts in Searches"))
        val deck = compose.onNodeWithTag("triage-deck")
        waitFor("the deck is displayed") { deck.isDisplayed() }

        deck.performTouchInput { swipeLeft() }
        waitFor("neither copy of the file is still new") {
            io { container.data.uiRestoreRepository.observeSavedSearchNewPosts().first().marks.getValue(saved.id).newPostIds.isEmpty() }
        }
    }

    @Test
    fun swipingASearchToACardItsGridNeverShowedClearsThatCardAndItsFoldedCopy() {
        val (target, copy) = foldedPairBelowTheFold()
        openRecentSearch("swipe:search")
        swipePastTheFoldClears(target, copy, "Filter and sort")
    }

    @Test
    fun swipingACreatorPageToACardItsGridNeverShowedClearsThatCardAndItsFoldedCopy() {
        val (target, copy) = foldedPairBelowTheFold()
        openCreatorPage("swipe:creator")
        waitFor("the creator page is open") { compose.onAllNodesWithText("Follow").fetchSemanticsNodes().isNotEmpty() }
        swipePastTheFoldClears(target, copy, "Filter creator uploads")
    }

    private fun foldedPairBelowTheFold(): Pair<Post, Post> {
        val target = uploads[BELOW_THE_FOLD]
        val copy = target.copy(id = PostId(SourceKey.PIXIV, "below-fold-copy"))
        uploads.add(BELOW_THE_FOLD + 1, copy)
        return target to copy
    }

    private fun swipePastTheFoldClears(target: Post, copy: Post, filters: String) {
        val first = compose.onNodeWithTag(searchCardTestTag(uploads.first().id))
        waitFor("the grid shows its first card") { first.isDisplayed() }
        val unread = listOf(target.id, copy.id)
        io {
            container.data.settingsRepository.updateSettings { current ->
                val creator = requireNotNull(target.creatorProfile)
                current.copy(followedCreators = listOf(FollowedCreator(creator, "a", NewPostMarks(latestPostIds = unread.map(PostId::sourcePostId), checkedAtEpochMs = System.currentTimeMillis()))))
            }
        }
        suspend fun followedUnread() = container.data.settingsRepository.observeSettings().first().followedCreators.single().newPostIds

        activate(compose.onNodeWithContentDescription(filters))
        activate(compose.onNodeWithText("Swipe"))
        val deck = compose.onNodeWithTag("triage-deck")
        waitFor("the deck is displayed") { deck.isDisplayed() }
        val unreadInDeck = io { followedUnread() }
        check(unreadInDeck == unread) { "only $unreadInDeck was still new when the deck opened" }
        repeat(BELOW_THE_FOLD + 1) { decided ->
            waitFor("card ${decided + 1} is up") { compose.onNodeWithText("${decided + 1} / ", substring = true).isDisplayed() }
            deck.performTouchInput { swipeLeft() }
        }
        waitFor("neither copy of the decided card is still new") { io { followedUnread().isEmpty() } }
    }

    private companion object {
        const val BELOW_THE_FOLD = 11
    }
}
