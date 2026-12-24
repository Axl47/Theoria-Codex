package com.theoriacodex.app.ui

import android.app.Application
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.codex.FOLLOWED_CODEX_ID
import com.theoriacodex.app.codex.SAVED_SEARCHES_CODEX_ID
import com.theoriacodex.app.codex.SavedMarks
import com.theoriacodex.app.di.DataDependencies
import com.theoriacodex.app.fixtures.JourneyAppContainer
import com.theoriacodex.app.fixtures.tearDownJourney
import com.theoriacodex.app.related.RelatedPostsUiState
import com.theoriacodex.app.search.SearchVisibilityFilters
import com.theoriacodex.app.search.state.SearchUiState
import com.theoriacodex.app.search.state.SearchRestorationUiState
import com.theoriacodex.app.search.state.SearchQueryUiState
import com.theoriacodex.app.search.state.SearchContentUiState
import com.theoriacodex.app.search.SearchScreen
import com.theoriacodex.app.related.testRelatedShelf
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.ui.components.FeedDurations
import com.theoriacodex.app.ui.components.FeedGrid
import com.theoriacodex.app.ui.components.SeenPostsEffect
import com.theoriacodex.app.ui.components.rememberFeedView
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.SavedSearchNewPosts
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.data.repository.markKey
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.FeedCards
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class NewPostMarkersTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val graph by lazy {
        runBlocking(Dispatchers.IO) {
            JourneyAppContainer(ApplicationProvider.getApplicationContext(), temporary.newFolder(), emptyMap(), scope).also { it.awaitReady() }
        }
    }
    private val posts = listOf("a", "b", "c", "d", "e", "f").map { testPost(sourcePostId = it) }
    private val show = mutableStateOf(true)

    @After fun cleanup() = compose.tearDownJourney(graph, scope) { show.value = false }

    @Test
    fun `a visit clears only the new posts it showed mostly on screen, keeps every marker until it ends, and the Viewer clears what it opens wherever it was opened (ADR 0019, 0152)`() {
        val data = graph.data
        runBlocking {
            val id = saveSearch()
            data.uiRestoreRepository.updateSavedSearchNewPosts {
                SavedSearchNewPosts(marks = mapOf(id to NewPostMarks(latestPostIds = posts.map { it.id.markKey() }, checkedAtEpochMs = 1)))
            }
        }
        lateinit var navigation: NavHostController
        compose.setContent {
            navigation = rememberNavController()
            if (show.value) NavHost(navigation, startDestination = "library") {
                composable("library") { Text("library") }
                composable("collection") { Collection(data) }
                composable("viewer") { Text("viewer") }
            }
        }
        compose.runOnIdle { navigation.navigate("collection") }
        awaitText("new: a, b, c, d, e, f")
        awaitLiveNewPosts(data, "c", "d", "e", "f")

        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(2)
        awaitLiveNewPosts(data, "e", "f")
        compose.onNodeWithText("new: a, b, c, d, e, f").assertExists()

        compose.runOnIdle { navigation.navigate("viewer") }
        runBlocking {
            data.markViewedNewPost(posts[5], ViewerSession(posts, launchedFrom(FOLLOWED_CODEX_ID)))
            data.markViewedNewPost(posts[4], ViewerSession(posts, launchedFrom(SAVED_SEARCHES_CODEX_ID)))
        }
        compose.runOnIdle { navigation.popBackStack() }
        awaitText("new: a, b, c, d, f")

        compose.runOnIdle {
            navigation.popBackStack()
            navigation.navigate("collection")
        }
        awaitText("new: none")
    }

    @Test
    fun `a Viewer opened from Search clears the marks of the posts it shows without touching collection markers (ADR 0019)`() {
        val data = graph.data
        runBlocking {
            data.uiRestoreRepository.updateSavedSearchNewPosts {
                SavedSearchNewPosts(marks = mapOf("search" to NewPostMarks(latestPostIds = posts.map { it.id.markKey() }, checkedAtEpochMs = 1)))
            }
            data.markViewedNewPost(posts[5], ViewerSession(posts, ViewerLaunchContext("search", 0, ViewerStreamSource.SEARCH, 0)))
            assertEquals(posts.take(5).map { it.id.markKey() }, liveNewPosts(data))
            assertEquals(mapOf("search" to setOf(posts[5].id)), data.seenPosts.opened.value)
        }
    }

    @Test
    fun `scrolling a card into view clears it in Followed and in saved searches, badged here or not (ADR 0019)`() {
        val data = graph.data
        val followed = CreatorProfile(SourceKey.PIXIV, "Artist", "1", uploadsQuery = "user:1")
        runBlocking {
            val id = saveSearch()
            data.uiRestoreRepository.updateSavedSearchNewPosts {
                SavedSearchNewPosts(marks = mapOf(id to NewPostMarks(latestPostIds = listOf(posts[0].id.markKey()), checkedAtEpochMs = 1)))
            }
            data.settingsRepository.updateSettings { current ->
                current.copy(followedCreators = listOf(FollowedCreator(followed, "a", NewPostMarks(latestPostIds = listOf("a", "b", "c"), checkedAtEpochMs = 1))))
            }
        }
        compose.setContent {
            val navigation = rememberNavController()
            if (show.value) NavHost(navigation, startDestination = "collection") {
                composable("collection") { Collection(data) }
            }
        }
        awaitText("new: a")

        compose.waitUntilSettled(10_000) { runBlocking { liveNewPosts(data).isEmpty() && followedUnread(data) == listOf("c") } }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(2)
        compose.waitUntilSettled(10_000) { runBlocking { followedUnread(data).isEmpty() } }
    }

    @Test
    fun `a folded file is one card, new only while no copy was seen, and scrolling past it clears every copy (ADR 0019, 0248)`() {
        val data = graph.data
        val copies = mapOf(posts[0].id to setOf(posts[1].id), posts[2].id to setOf(posts[3].id))
        val cards = listOf(posts[0], posts[2], posts[4], posts[5])
        runBlocking {
            val id = saveSearch()
            val latest = listOf(posts[1], posts[2], posts[3]).map { it.id.markKey() }
            data.uiRestoreRepository.updateSavedSearchNewPosts {
                SavedSearchNewPosts(marks = mapOf(id to NewPostMarks(listOf(posts[3].id.markKey()), latest, checkedAtEpochMs = 1)))
            }
        }
        compose.setContent {
            val navigation = rememberNavController()
            if (show.value) NavHost(navigation, startDestination = "collection") {
                composable("collection") { Collection(data, cards, copies) }
            }
        }
        awaitText("new: a")
        awaitLiveNewPosts(data)
    }

    @Test
    fun `a Viewer opened from a collection clears every copy folded into the post it shows (ADR 0019)`() {
        val data = graph.data
        runBlocking {
            data.uiRestoreRepository.updateSavedSearchNewPosts {
                SavedSearchNewPosts(marks = mapOf("search" to NewPostMarks(latestPostIds = posts.map { it.id.markKey() }, checkedAtEpochMs = 1)))
            }
            val copies = mapOf(posts[0].id to setOf(posts[1].id, posts[2].id))
            data.markViewedNewPost(posts[0], ViewerSession(posts, launchedFrom(SAVED_SEARCHES_CODEX_ID), foldedCopies = copies))
            assertEquals(posts.drop(3).map { it.id.markKey() }, liveNewPosts(data))
        }
    }

    @Test
    fun `a card the Viewer showed stays seen when a new copy folds into it later (ADR 0019)`() {
        val data = graph.data
        val copies = mutableStateOf(emptyMap<PostId, Set<PostId>>())
        val cards = listOf(posts[0], posts[2])
        runBlocking {
            data.uiRestoreRepository.updateSavedSearchNewPosts {
                SavedSearchNewPosts(marks = mapOf("search" to NewPostMarks(latestPostIds = posts.take(2).map { it.id.markKey() }, checkedAtEpochMs = 1)))
            }
        }
        compose.setContent {
            val navigation = rememberNavController()
            if (show.value) NavHost(navigation, startDestination = "collection") {
                composable("collection") { Collection(data, cards, copies.value) }
            }
        }
        awaitText("new: a")
        runBlocking { data.markViewedNewPost(posts[0], ViewerSession(posts, launchedFrom(SAVED_SEARCHES_CODEX_ID))) }
        awaitText("new: none")
        copies.value = mapOf(posts[0].id to setOf(posts[1].id))
        compose.waitForIdle()
        compose.onNodeWithText("new: none").assertExists()
    }

    @Test
    fun `scrolling a Search card clears every copy the search folded into it, wherever it is new (ADR 0019, 0248)`() {
        val data = graph.data
        val card = posts[0]
        val copies = mapOf(card.id to setOf(posts[1].id))
        runBlocking {
            val id = saveSearch()
            data.uiRestoreRepository.updateSavedSearchNewPosts {
                SavedSearchNewPosts(marks = mapOf(id to NewPostMarks(latestPostIds = listOf(posts[1].id.markKey()), checkedAtEpochMs = 1)))
            }
        }
        val state = SearchUiState(
            query = SearchQueryUiState(appliedQueryHash = "query"),
            content = SearchContentUiState(cards = FeedCards(listOf(card), copies = copies), hasExecutedSearch = true),
            restoration = SearchRestorationUiState.Restored(),
        )
        compose.setContent {
            if (show.value) {
                val seen = rememberNewPostsSeen(data)
                val newPosts = remember(seen) { seen.forCopies(state.content.cards.copies) }
                SearchScreen(
                    state = state, related = testRelatedShelf(), onAction = {}, resolvePostById = { null },
                    recoverPostMedia = { _, _ -> null },
                    newPostIds = remember(newPosts) { newPosts.among(state.content.results) }, onNewPostsSeen = newPosts.onSeen,
                )
            }
        }
        awaitLiveNewPosts(data)
    }

    @Test
    fun `a card only the Viewer showed clears a copy a later page folds into it, in the Viewer and in the grid (ADR 0019)`() {
        val data = graph.data
        val session = ViewerSession(posts, ViewerLaunchContext("query", 0, ViewerStreamSource.SEARCH, 0))
        val id = runBlocking { saveSearch() }
        fun marks() = runBlocking {
            data.uiRestoreRepository.updateSavedSearchNewPosts {
                SavedSearchNewPosts(marks = mapOf(id to NewPostMarks(latestPostIds = listOf(posts[1].id.markKey()), checkedAtEpochMs = 1)))
            }
        }
        marks()
        runBlocking {
            data.markViewedNewPost(posts[5], session)
            data.markViewedNewPost(posts[4], session, feedCopies = mapOf(posts[5].id to setOf(posts[1].id)))
            assertEquals(emptyList<String>(), liveNewPosts(data))
        }

        marks()
        compose.setContent {
            val navigation = rememberNavController()
            if (show.value) NavHost(navigation, startDestination = "collection") {
                composable("collection") { Collection(data, listOf(posts[0], posts[2], posts[3], posts[4], posts[5]), mapOf(posts[5].id to setOf(posts[1].id))) }
            }
        }
        awaitLiveNewPosts(data)
    }

    @Test
    fun `a card scrolled past while nothing is new counts as seen where a search only listed it when it began (ADR 0019)`() {
        val data = graph.data
        runBlocking {
            val id = saveSearch()
            data.uiRestoreRepository.updateSavedSearchNewPosts {
                SavedSearchNewPosts(marks = mapOf(id to NewPostMarks(checkedAtEpochMs = 1).listed(listOf(posts[0], posts[5]).map { it.id.markKey() })))
            }
        }
        compose.setContent {
            val navigation = rememberNavController()
            if (show.value) NavHost(navigation, startDestination = "collection") {
                composable("collection") { Collection(data) }
            }
        }
        compose.waitUntilSettled(10_000) {
            runBlocking { data.uiRestoreRepository.observeSavedSearchNewPosts().first() }.marks.values.single().baselinePostIds == listOf(posts[5].id.markKey())
        }
    }

    private suspend fun saveSearch(): String {
        val query = Query(QueryMode.Source(SourceKey.PIXIV), listOf("landscape"), emptyList(), SortMode.NEWEST, null)
        return graph.data.savedSearches.save("Landscapes", RecentSearchEntry(query, "landscapes", 1)).id
    }

    private suspend fun followedUnread(data: DataDependencies) =
        data.settingsRepository.observeSettings().first().followedCreators.flatMap { it.marks.newPostIds }

    @Composable
    private fun Collection(data: DataDependencies, cards: List<Post> = posts, copies: Map<PostId, Set<PostId>> = emptyMap()) {
        val news = remember { data.uiRestoreRepository.observeSavedSearchNewPosts() }.collectAsState(null).value ?: return
        val marks = rememberCardMarks(
            data, SAVED_SEARCHES_CODEX_ID, copies,
            SavedMarks(
                mapOf(SAVED_SEARCHES_CODEX_ID to news.marks.values.flatMapTo(mutableSetOf()) { it.newPostIds }),
                news.marks.values.flatMapTo(mutableSetOf()) { it.knownPostIds },
            ),
        )
        val feed = rememberFeedView("new-post-markers", cards, SearchVisibilityFilters(), FeedDurations.NONE, RelatedPostsUiState.Idle)
        val grid = rememberLazyStaggeredGridState()
        val newPosts = requireNotNull(rememberCollectionNewPostsSeen(data, SAVED_SEARCHES_CODEX_ID, copies))
        SeenPostsEffect(grid, remember(newPosts) { newPosts.among(cards) }, newPosts.onSeen, copies)
        Column {
            Text("new: " + cards.filter { it.id in marks.newCards(cards.map(Post::id)) }.joinToString { it.id.sourcePostId }.ifEmpty { "none" })
            FeedGrid(feed, grid, footerMessage = null, modifier = Modifier.width(400.dp).height(500.dp), shelf = {}) { _, _ ->
                Box(Modifier.height(400.dp))
            }
        }
    }

    private fun awaitLiveNewPosts(data: DataDependencies, vararg ids: String) {
        val expected = ids.mapTo(mutableSetOf()) { id -> posts.single { it.id.sourcePostId == id }.id.markKey() }
        compose.waitUntilSettled(10_000) { runBlocking { liveNewPosts(data).toSet() == expected } }
    }

    private fun launchedFrom(codexId: String) = ViewerLaunchContext("codex:$codexId", 0, ViewerStreamSource.CODEX, 0)

    private suspend fun liveNewPosts(data: DataDependencies) =
        data.uiRestoreRepository.observeSavedSearchNewPosts().first().marks.values.flatMap { it.newPostIds }

    private fun awaitText(text: String) =
        compose.waitUntilSettled(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
}
