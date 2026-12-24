package com.theoriacodex.app.journeys

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import com.theoriacodex.app.library.librarySectionTag
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.markKey
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import com.theoriacodex.app.checks.observeUnits
import com.theoriacodex.data.checks.CheckUnitKind
import com.theoriacodex.domain.model.SearchTerm
import org.junit.Test

class SavedSearchNewPostsJourneyTest : AppJourneyFixture() {
    private val uploads = CopyOnWriteArrayList<Post>()

    override fun fixturePosts(media: ImageRef): Map<SourceKey, List<Post>> {
        val fixtures = super.fixturePosts(media)
        uploads.addAll(fixtures.getValue(SourceKey.PIXIV))
        return fixtures + (SourceKey.PIXIV to uploads)
    }

    @Test
    fun libraryReturnsToTheChosenSectionEvenWithNewPostsAfterRestart() {
        val query = Query(QueryMode.Source(SourceKey.PIXIV), listOf("landscape"), emptyList(), SortMode.NEWEST, null)
        val saved = io { container.data.savedSearches.save("Landscapes", RecentSearchEntry(query, "landscapes", 1)) }
        launch()
        waitFor("saved search has been checked") { io { saved.id in newPosts().marks } }
        library(LibrarySection.History)
        waitFor("History is remembered") { io { container.data.uiRestoreRepository.getLibrarySection() == LibrarySection.History.name } }
        tab("Search")
        io {
            container.data.uiRestoreRepository.updateSavedSearchNewPosts { state ->
                state.copy(marks = mapOf(saved.id to NewPostMarks(emptyList(), listOf(uploads.first().id.markKey()), System.currentTimeMillis())))
            }
        }
        coldGraphRelaunch()
        waitFor("new posts mark Library") { compose.onAllNodesWithTag("tab-new-dot", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        tab("Library")
        compose.onNodeWithTag(librarySectionTag(LibrarySection.History)).assertIsSelected()
    }

    @Test
    fun reopeningSavedSearchesAfterACheckFoundNewPostsShowsThemFirstAndClearsTheCount() {
        val query = Query(QueryMode.Source(SourceKey.PIXIV), listOf("landscape"), emptyList(), SortMode.NEWEST, null)
        val saved = io { container.data.savedSearches.save("Landscapes", RecentSearchEntry(query, "landscapes", 1)) }
        launch()
        waitFor("the launch new-posts check finishes", timeoutMillis = 15_000) { io { saved.id in newPosts().marks } }
        library(LibrarySection.Saved)
        activate(compose.onNodeWithText("Searches"))
        waitFor("Searches shows the first page's newest post") { inCollection() && shows(uploads[19].id) }
        activate(compose.onNodeWithContentDescription("Back"))
        waitFor("Searches closes") { !inCollection() }

        val fresh = uploads.last().copy(id = PostId(SourceKey.PIXIV, "journey-new"), createdAtEpochMs = 10_000L)
        val shown = uploads.take(20).map { it.id.markKey() }
        val belowFoldId = uploads.first().id
        val belowFold = belowFoldId.markKey()
        val followedOnly = uploads[18].id
        uploads.add(0, fresh)
        io {
            container.data.uiRestoreRepository.updateSavedSearchNewPosts { state ->
                state.copy(marks = mapOf(saved.id to NewPostMarks(shown - belowFold, listOf(fresh.id.markKey()) + shown, System.currentTimeMillis())))
            }
        }
        waitFor("the Searches shelf shows 2 new") { compose.onAllNodesWithText("2 new").fetchSemanticsNodes().isNotEmpty() }
        waitFor("the shelf loads the new post and marks only the new cards") { shows(fresh.id) && newCards() == 2 }

        activate(compose.onNodeWithText("Searches"))
        waitFor("reopened Searches shows the new post") { inCollection() && shows(fresh.id) }
        waitFor("the new post on screen counts as seen") {
            io { newPosts().marks.getValue(saved.id).newPostIds == listOf(belowFold) }
        }
        waitFor("the seen card keeps its marker for the visit") { newCards() == 1 && !shows(belowFoldId) }
        check(shows(followedOnly)) { "the card to follow is not on screen" }
        followWithUnread(followedOnly)
        waitFor("a card on screen that only Followed still counts as new is seen there too") {
            io { followedUnread().isEmpty() }
        }

        activate(compose.onNodeWithTag(searchCardTestTag(fresh.id)))
        waitFor("the Viewer opens the new post") { compose.onAllNodesWithContentDescription("Media actions").fetchSemanticsNodes().isNotEmpty() }
        pressSystemBack()
        waitFor("Searches is back") { inCollection() && shows(fresh.id) }
        waitFor("opening the post cleared its marker") { newCards() == 0 }
        check(io { newPosts().marks.getValue(saved.id).newPostIds } == listOf(belowFold)) { "the post never scrolled to lost its mark" }
    }

    @Test
    fun aPostMarkedNewUnderTheFilterSheetStaysNewUntilTheSheetCloses() {
        val query = Query(QueryMode.Source(SourceKey.PIXIV), listOf("landscape"), emptyList(), SortMode.NEWEST, null)
        val saved = io { container.data.savedSearches.save("Landscapes", RecentSearchEntry(query, "landscapes", 1)) }
        launch()
        waitFor("the launch new-posts check finishes", timeoutMillis = 15_000) { io { saved.id in newPosts().marks } }
        library(LibrarySection.Saved)
        activate(compose.onNodeWithText("Searches"))
        val newest = uploads[19].id
        waitFor("Searches shows the newest post") { inCollection() && shows(newest) }
        activate(compose.onNodeWithContentDescription("Filter and sort"))
        waitFor("the filter sheet covers the grid") { compose.onAllNodesWithTag("codex-filter-scroll").fetchSemanticsNodes().isNotEmpty() }
        val marked = listOf(newest.markKey())
        io {
            container.data.uiRestoreRepository.updateSavedSearchNewPosts { state ->
                state.copy(marks = mapOf(saved.id to NewPostMarks(emptyList(), marked, System.currentTimeMillis())))
            }
        }
        repeat(6) {
            Thread.sleep(500)
            compose.waitForIdle()
            check(io { newPosts().marks.getValue(saved.id).newPostIds } == marked) { "the post was marked seen under the sheet" }
        }
        pressSystemBack()
        waitFor("closing the sheet shows the card and counts it as seen") { io { newPosts().marks.getValue(saved.id).newPostIds.isEmpty() } }
    }

    @Test
    fun theCardOfTwoNewCopiesOfOneFileIsOneNewCardAndSeeingItClearsBoth() {
        val (fresh, copy) = foldedPair()
        val saved = savedWithMarks { shown -> NewPostMarks(shown, listOf(fresh, copy).map { it.id.markKey() } + shown, System.currentTimeMillis()) }
        waitFor("the Searches shelf counts the file once") { compose.onAllNodesWithText("1 new").fetchSemanticsNodes().isNotEmpty() }
        activate(compose.onNodeWithText("Searches"))
        waitFor("Searches shows one card for the file") { inCollection() && (shows(fresh.id) != shows(copy.id)) }
        waitFor("that card carries the one marker") { newCards() == 1 }
        waitFor("seeing the card clears both copies") { io { newPosts().marks.getValue(saved).newPostIds.isEmpty() } }
    }

    @Test
    fun aCardScrolledPastWhileNothingIsNewIsNotNewWhenAnotherSearchFindsItLater() {
        val saved = savedWithMarks { shown -> NewPostMarks(checkedAtEpochMs = System.currentTimeMillis()).listed(uploads.take(2).map { it.id.markKey() } + shown) }
        activate(compose.onNodeWithText("Searches"))
        val card = uploads[19].id
        waitFor("Searches shows the card with nothing new") { inCollection() && shows(card) && newCards() == 0 }
        waitFor("the card on screen counts as seen") { io { card.markKey() !in newPosts().marks.getValue(saved).baselinePostIds } }
        activate(compose.onNodeWithContentDescription("Back"))
        waitFor("Searches closes") { !inCollection() }
        val other = Query(QueryMode.Source(SourceKey.PIXIV), listOf("mountain"), emptyList(), SortMode.NEWEST, null)
        val second = io { container.data.savedSearches.save("Mountains", RecentSearchEntry(other, "mountains", 1)) }
        val found = listOf(card, uploads.first().id).map { it.markKey() }
        io {
            container.data.uiRestoreRepository.updateSavedSearchNewPosts { state ->
                state.copy(marks = state.marks + (second.id to NewPostMarks(latestPostIds = found, checkedAtEpochMs = System.currentTimeMillis())))
            }
        }
        waitFor("the Searches shelf counts only the post never shown") { compose.onAllNodesWithText("1 new").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aCardWhoseFileWasSeenInAnotherCopyIsNotNew() {
        val (fresh, copy) = foldedPair()
        val belowFold = uploads[2].id.markKey()
        val saved = savedWithMarks { shown ->
            val latest = listOf(fresh, copy).map { it.id.markKey() } + shown
            NewPostMarks(shown - belowFold + copy.id.markKey(), latest, System.currentTimeMillis())
        }
        waitFor("the shelf counts only the post below the fold") {
            (shows(fresh.id) || shows(copy.id)) && compose.onAllNodesWithText("1 new").fetchSemanticsNodes().isNotEmpty()
        }
        activate(compose.onNodeWithText("Searches"))
        waitFor("Searches shows the file's card") { inCollection() && (shows(fresh.id) || shows(copy.id)) }
        val fileCardNew = hasStateDescription("New") and (hasTestTag(searchCardTestTag(fresh.id)) or hasTestTag(searchCardTestTag(copy.id)))
        check(compose.onAllNodes(fileCardNew, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) {
            "a card whose file was seen in another copy is marked new"
        }
        waitFor("seeing the card clears the copy still counted new") {
            io { newPosts().marks.getValue(saved).newPostIds == listOf(belowFold) }
        }
    }

    @Test
    fun aCardWhoseFileWasSeenOnAnotherSiteIsNotNewAndScrollingPastItClearsItsMark() {
        val fresh = uploads.last().copy(id = PostId(SourceKey.PIXIV, "mirror-new"), createdAtEpochMs = 10_000L, contentHash = "f".repeat(32))
        val elsewhere = fresh.copy(id = PostId(SourceKey.DANBOORU, "mirror-seen"))
        uploads.add(0, fresh)
        container.data.fileMirrors.learn(listOf(elsewhere), stored = true)
        val saved = savedWithMarks { shown ->
            val seen = shown + elsewhere.id.markKey()
            NewPostMarks(seen, listOf(fresh.id.markKey()) + seen, System.currentTimeMillis())
        }
        activate(compose.onNodeWithText("Searches"))
        waitFor("Searches shows the file's card") { inCollection() && shows(fresh.id) }
        check(newCards() == 0) { "a card whose file was seen on another site is marked new" }
        waitFor("scrolling past the card clears its own mark") { io { newPosts().marks.getValue(saved).newPostIds.isEmpty() } }
    }

    @Test
    fun theSearchAnInboxRowOpensShowsOneCardForTwoNewCopiesAndSeeingItClearsTheRow() {
        val (fresh, copy) = foldedPair()
        val query = Query.newest(SourceKey.PIXIV).withIncludeTermsAsRequired(listOf(SearchTerm("landscape")))
        val saved = io { container.data.savedSearches.save("Landscapes", RecentSearchEntry(query, "landscapes", 1)) }
        launch()
        waitFor("the launch new-posts check finishes", timeoutMillis = 15_000) { io { saved.id in newPosts().marks } }
        val shown = uploads.drop(2).take(20).map { it.id.markKey() }
        val copies = listOf(fresh, copy).map { it.id.markKey() }
        io {
            container.data.uiRestoreRepository.updateSavedSearchNewPosts {
                it.copy(marks = mapOf(saved.id to NewPostMarks(shown, copies + shown, System.currentTimeMillis())))
            }
        }
        waitFor("the Inbox row counts each copy") { io { savedSearchUnread() == 2 } }
        library(LibrarySection.Saved)
        activate(compose.onNodeWithContentDescription("Inbox"))
        activate(compose.onNode(hasText("Landscapes") and hasText("Saved search") and hasClickAction()))

        waitFor("Search shows one card for the file") { shows(fresh.id) != shows(copy.id) }
        waitFor("seeing the card clears both copies") { io { newPosts().marks.getValue(saved.id).newPostIds.isEmpty() } }
        waitFor("the Inbox row has nothing new left") { io { savedSearchUnread() == 0 } }
        check(shows(fresh.id) != shows(copy.id)) { "Search shows a second card for the file" }
    }

    @Test
    fun anInboxRowOpensItsSavedSearchNewestFirstAndLeavesTheSavedSortAlone() {
        val query = Query.newest(SourceKey.PIXIV).withIncludeTermsAsRequired(listOf(SearchTerm("landscape"))).copy(sort = SortMode.TOP)
        val saved = io { container.data.savedSearches.save("Landscapes", RecentSearchEntry(query, "landscapes", 1)) }
        launch()
        waitFor("the launch new-posts check finishes", timeoutMillis = 15_000) { io { saved.id in newPosts().marks } }
        val fresh = uploads.first().id.markKey()
        io {
            container.data.uiRestoreRepository.updateSavedSearchNewPosts {
                it.copy(marks = mapOf(saved.id to NewPostMarks(emptyList(), listOf(fresh), System.currentTimeMillis())))
            }
        }
        library(LibrarySection.Saved)
        activate(compose.onNodeWithContentDescription("Inbox"))
        activate(compose.onNode(hasText("Landscapes") and hasText("Saved search") and hasClickAction()))

        waitFor("seeing the new post clears the row") { io { savedSearchUnread() == 0 } }
        check(container.registry.requests.none { it.query.sort == SortMode.TOP }) { "the Inbox opened the search in its saved sort" }
        check(io { container.data.savedSearches.observeSavedSearches().first() }.single().search.query.sort == SortMode.TOP) {
            "opening from the Inbox changed the saved search"
        }
    }

    @Test
    fun aCreatorPageCardForTwoNewCopiesClearsBothOnceSeen() {
        val (fresh, copy) = foldedPair()
        val query = Query(QueryMode.Source(SourceKey.PIXIV), listOf("landscape"), emptyList(), SortMode.NEWEST, null)
        val saved = io { container.data.savedSearches.save("Landscapes", RecentSearchEntry(query, "landscapes", 1)) }
        openCreatorPage("journey:creator-copies")
        waitFor("the creator page is open") { compose.onAllNodesWithText("Follow").fetchSemanticsNodes().isNotEmpty() }
        waitFor("the creator page shows one card for the file") { shows(fresh.id) && !shows(copy.id) }
        waitFor("the launch new-posts check finishes", timeoutMillis = 15_000) { io { saved.id in newPosts().marks } }
        val shown = uploads.drop(2).take(20).map { it.id.markKey() }
        val copies = listOf(fresh, copy).map { it.id.markKey() }
        io {
            container.data.uiRestoreRepository.updateSavedSearchNewPosts {
                it.copy(marks = mapOf(saved.id to NewPostMarks(shown, copies + shown, System.currentTimeMillis())))
            }
        }
        waitFor("seeing the card on the creator page clears both copies") { io { newPosts().marks.getValue(saved.id).newPostIds.isEmpty() } }
    }

    @Test
    fun aCreatorPageUnderAnimatedOnlyShowsTheAnimatedCopyAndFollowingCountsBothAsSeen() {
        val (still, moving) = foldedPair { it.copy(rawTags = it.rawTags + "animated") }
        openCreatorPage("journey:creator-animated")
        waitFor("the creator page shows the still copy") { shows(still.id) && !shows(moving.id) }
        activate(compose.onNodeWithText("Follow"))
        waitFor("the follow knows both copies") {
            io { container.data.settingsRepository.observeSettings().first() }.followedCreators.singleOrNull()
                ?.marks?.knownPostIds.orEmpty().containsAll(listOf(still.id.sourcePostId, moving.id.sourcePostId))
        }
        activate(compose.onNodeWithContentDescription("Filter creator uploads"))
        activate(compose.onNodeWithText("Animated only"))
        pressSystemBack()
        waitFor("the animated copy takes the still card's place") { shows(moving.id) && !shows(still.id) }
    }

    private suspend fun savedSearchUnread() =
        container.observeUnits().first().units.filter { it.kind == CheckUnitKind.SEARCH }.sumOf { it.unread }

    private fun foldedPair(copyAs: (Post) -> Post = { it }): Pair<Post, Post> {
        val fresh = uploads.last().copy(id = PostId(SourceKey.PIXIV, "fold-new"), createdAtEpochMs = 10_000L, contentHash = "e".repeat(32))
        val copy = fresh.copy(id = PostId(SourceKey.PIXIV, "fold-new-copy"), createdAtEpochMs = 9_999L).let(copyAs)
        uploads.addAll(0, listOf(fresh, copy))
        return fresh to copy
    }

    private fun savedWithMarks(marks: (List<String>) -> NewPostMarks): String {
        val query = Query(QueryMode.Source(SourceKey.PIXIV), listOf("landscape"), emptyList(), SortMode.NEWEST, null)
        val saved = io { container.data.savedSearches.save("Landscapes", RecentSearchEntry(query, "landscapes", 1)) }
        launch()
        waitFor("the launch new-posts check finishes", timeoutMillis = 15_000) { io { saved.id in newPosts().marks } }
        val shown = uploads.drop(2).take(20).map { it.id.markKey() }
        io { container.data.uiRestoreRepository.updateSavedSearchNewPosts { it.copy(marks = mapOf(saved.id to marks(shown))) } }
        library(LibrarySection.Saved)
        return saved.id
    }

    private fun newCards() = compose.onAllNodes(hasStateDescription("New") and hasTestTagPrefix("search_card_"), useUnmergedTree = true)
        .fetchSemanticsNodes().size

    private fun hasTestTagPrefix(prefix: String) =
        SemanticsMatcher("TestTag starts with $prefix") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true }

    private fun hasStateDescription(value: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value)

    private fun followWithUnread(id: PostId) {
        val artist = CreatorProfile(id.source, "Artist", "journey", uploadsQuery = "user:journey")
        val now = System.currentTimeMillis()
        io {
            container.data.settingsRepository.updateSettings { current ->
                current.copy(followedCreators = listOf(FollowedCreator(artist, "journey", NewPostMarks(latestPostIds = listOf(id.sourcePostId), checkedAtEpochMs = now), attemptedAtEpochMs = now)))
            }
        }
    }

    private suspend fun followedUnread() =
        container.data.settingsRepository.observeSettings().first().followedCreators.flatMap { it.marks.newPostIds }

    private suspend fun newPosts() = container.data.uiRestoreRepository.observeSavedSearchNewPosts().first()

    private fun inCollection() = compose.onAllNodesWithTag("codex-chip-row").fetchSemanticsNodes().isNotEmpty()

    private fun shows(id: PostId) = compose.onAllNodesWithTag(searchCardTestTag(id)).fetchSemanticsNodes().isNotEmpty()
}
