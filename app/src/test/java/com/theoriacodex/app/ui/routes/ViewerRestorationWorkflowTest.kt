package com.theoriacodex.app.ui.routes

import com.theoriacodex.app.search.state.emptySearchQuery
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.data.repository.RecentSearchKind
import android.app.Application
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.fixtures.JourneyAppContainer
import com.theoriacodex.app.media.OfflineMediaCoordinator
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.viewer.ViewerRestorationRequest
import com.theoriacodex.app.viewer.ViewerSession
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.app.viewer.testViewerOwner
import com.theoriacodex.data.repository.FileBackedReadingPositionRepository
import com.theoriacodex.data.repository.OfflineMediaStore
import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.data.repository.SettingsRepository
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.ViewerLaunchContext
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.model.Query
import com.theoriacodex.app.related.RelatedPostsRouteController
import com.theoriacodex.app.related.RelatedPostsUiState
import com.theoriacodex.app.related.UnsupportedRelatedPostsLoader
import com.theoriacodex.app.related.ViewerFeedOwner
import com.theoriacodex.app.related.ViewerFeedSnapshot
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.SavedSearchNewPosts
import com.theoriacodex.data.repository.markKey
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertTrue
import com.theoriacodex.app.di.DataDependencies
import com.theoriacodex.data.repository.DATASTORE_STATISTICS_FILE_NAME
import com.theoriacodex.data.repository.ReadingPosition
import com.theoriacodex.data.repository.ReadingPositionRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ViewerRestorationWorkflowTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `a Viewer exit flush waits for a view still being recorded (ADR 0215)`() = runTest {
        val post = testPost(SourceKey.PIXIV, "closing")
        val held = CompletableDeferred<Unit>()
        withGraph(listOf(post), data = { graph -> heldUntil(held, graph.data) }) { graph, workflow ->
            val launch = ViewerSession(listOf(post), context(ViewerStreamSource.RECENTS, "recents:watched"))
            val viewerScope = CoroutineScope(Job())
            val recording = viewerScope.launch(start = CoroutineStart.UNDISPATCHED) { workflow.recordVisiblePost(post, 1, launch) }
            try {
                viewerScope.cancel()
                val recordingsAwaited = CompletableDeferred<Unit>()
                val flushed = async {
                    workflow.awaitRecordings()
                    recordingsAwaited.complete(Unit)
                    graph.data.flushPendingWrites()
                }
                runCurrent()
                assertFalse(recordingsAwaited.isCompleted)

                held.complete(Unit)
                flushed.await()
            } finally {
                held.complete(Unit)
                recording.join()
            }

            assertEquals(1, FileBackedReadingPositionRepository(graph.data.storageDirectory).get(post.id, RecentPostSection.WATCHED)?.mediaNumber)
            val stored = graph.data.storageDirectory.resolve(DATASTORE_STATISTICS_FILE_NAME).readText()
            assertTrue(Regex("\"watchedPostCount\"\\s*:\\s*1\\b").containsMatchIn(stored))
        }
    }

    private fun heldUntil(held: CompletableDeferred<Unit>, data: DataDependencies) = data.copy(
        settingsRepository = object : SettingsRepository by data.settingsRepository {
            override fun observeSettings() = flow {
                held.await()
                emitAll(data.settingsRepository.observeSettings())
            }

            override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
                held.await()
                data.settingsRepository.updateSettings(transform)
            }
        },
        readingPositions = object : ReadingPositionRepository by data.readingPositions {
            override suspend fun record(position: ReadingPosition) {
                held.await()
                data.readingPositions.record(position)
            }
        },
    )

    @Test
    fun `the Viewer clears the copies a creator card stands for only when opened from that creator's feed (ADR 0248)`() = runTest {
        val card = testPost(SourceKey.PIXIV, "card")
        val copy = testPost(SourceKey.PIXIV, "copy")
        val snapshot = ViewerFeedSnapshot(queryHash = "creator:PIXIV:artist", results = listOf(card), copies = mapOf(card.id to setOf(copy.id)))
        val creatorFeed = object : ViewerFeedOwner {
            override val streamSource = ViewerStreamSource.CREATOR_PROFILE
            override val viewerFeed = snapshot
            override val viewerFeedChanges = flowOf(snapshot)
            override val related = RelatedPostsRouteController(backgroundScope, UnsupportedRelatedPostsLoader, { RelatedPostsUiState.Idle }, { snapshot.results }, updateState = {})
            override fun loadNextPage() = Unit
            override fun rememberResolvedPost(post: Post) = Unit
        }
        withGraph(listOf(card), feedOwner = { source -> creatorFeed.takeIf { source == it.streamSource } }) { graph, workflow ->
            val saved = graph.data.savedSearches.save("Art", RecentSearchEntry(Query.newest(SourceKey.PIXIV), "art", 1)).id
            graph.data.uiRestoreRepository.updateSavedSearchNewPosts {
                SavedSearchNewPosts(marks = mapOf(saved to NewPostMarks(latestPostIds = listOf(card, copy).map { it.id.markKey() }, checkedAtEpochMs = 1)))
            }
            suspend fun stillNew() = graph.data.uiRestoreRepository.observeSavedSearchNewPosts().first().marks.getValue(saved).newPostIds

            workflow.recordVisiblePost(card, 1, ViewerSession(listOf(card), context(ViewerStreamSource.CREATOR_PROFILE, "creator:PIXIV:another")))
            assertEquals(listOf(copy.id.markKey()), stillNew())
            workflow.recordVisiblePost(card, 1, ViewerSession(listOf(card), context(ViewerStreamSource.CREATOR_PROFILE, "creator:PIXIV:artist")))
            assertEquals(emptyList<String>(), stillNew())
        }
    }

    @Test
    fun `cold reconstruction preserves filtered order and canonical selection without a live route`() = runTest {
        val posts = (1..3).map { testPost(SourceKey.PIXIV, "$it") }
        withGraph(posts) { graph, workflow ->
            graph.content.ensureCodex("collection", "Collection")
            graph.content.addItems("collection", posts)
            val launch = ViewerSession(
                posts = listOf(posts[2], posts[0]),
                context = context(ViewerStreamSource.CODEX, "codex:collection"),
            )
            val saved = SavedStateHandle()
            val firstOwner = testViewerOwner(saved, scopeOverride = this@runTest)
            firstOwner.replaceSession(launch)
            firstOwner.onAction(ViewerAction.SelectPage(1))
            val coldOwner = testViewerOwner(
                SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) }),
                scopeOverride = this@runTest,
            )

            val restored = requireNotNull(workflow.restoreSession(requireNotNull(coldOwner.restorationRequest)))
            coldOwner.replaceSession(restored)

            assertEquals(listOf(posts[2].id, posts[0].id), restored.posts.map(Post::id))
            assertEquals(posts[0].id, coldOwner.state.value.currentPage?.post?.id)
            assertFalse(restored.liveSearchBinding)
            assertEquals(emptyList<Any>(), graph.registry.requests)
        }
    }

    @Test
    fun `a restored Viewer still knows which sources' saved links expire (ADR 0105)`() = runTest {
        val post = testPost(SourceKey.GELBOORU, "saved")
        withGraph(listOf(post)) { graph, workflow ->
            graph.content.ensureCodex("collection", "Collection")
            graph.content.addItems("collection", listOf(post))

            val restored = requireNotNull(workflow.restoreSession(ViewerRestorationRequest(
                ViewerSessionIdentity("cold", "codex:collection", ViewerStreamSource.CODEX.name),
                post.id, listOf(post.id), 0, null,
            )))

            assertEquals(setOf(SourceKey.GELBOORU), restored.mediaLookup.expiringLinks)
        }
    }

    @Test
    fun `missing neighbors never substitute unrelated posts and selected provider post can recover cold search`() = runTest {
        val selected = testPost(SourceKey.PIXIV, "selected")
        val missing = testPost(SourceKey.PIXIV, "missing")
        withGraph(listOf(selected)) { _, workflow ->
            val restored = requireNotNull(workflow.restoreSession(ViewerRestorationRequest(
                session = ViewerSessionIdentity("cold", "old-search", ViewerStreamSource.SEARCH.name),
                selectedPostId = selected.id,
                orderedPostIds = listOf(missing.id, selected.id),
                selectedMediaIndex = 0,
                recentsSection = null,
            )))
            assertEquals(listOf(selected), restored.posts)
            assertEquals(0, restored.context.startIndex)
            assertFalse(restored.liveSearchBinding)
        }
    }

    @Test
    fun `stats-list restoration preserves remote siblings as sparse placeholders when their source adapter is available`() = runTest {
        val selected = testPost(SourceKey.PIXIV, "selected")
        val remoteSibling = testPost(SourceKey.PIXIV, "remote-sibling")
        val unavailableSibling = PostId(SourceKey.DANBOORU, "offline-only")
        withGraph(listOf(selected, remoteSibling)) { _, workflow ->
            val restored = requireNotNull(workflow.restoreSession(ViewerRestorationRequest(
                session = ViewerSessionIdentity("stats", "${STATS_LIST_QUERY_HASH_PREFIX}PIXIV:selected", ViewerStreamSource.RECENTS.name),
                selectedPostId = selected.id,
                orderedPostIds = listOf(remoteSibling.id, selected.id, unavailableSibling),
                selectedMediaIndex = 0,
                recentsSection = null,
            )))
            assertEquals(listOf(remoteSibling.id, selected.id), restored.posts.map(Post::id))
            assertEquals(1, restored.context.startIndex)
            assertEquals(null, restored.posts[0].preview.url)
        }
    }

    @Test
    fun `recent gallery resumes last page while highest progress remains monotonic and start over is explicit`() = runTest {
        val gallery = testPost(SourceKey.PIXIV, "gallery").copy(
            media = (1..5).map { ImageRef("https://fixture.invalid/$it.jpg", null, "image/jpeg") },
            mediaCount = 5,
        )
        withGraph(listOf(gallery)) { graph, workflow ->
            val launch = ViewerSession(listOf(gallery), context(ViewerStreamSource.RECENTS, "recents:watched"))
            workflow.recordVisiblePost(gallery, 5, launch)
            workflow.recordVisibleMediaProgress(gallery, 2, launch)
            val resumed = workflow.prepareResumableSession(launch)
            assertEquals(1, resumed.initialMediaIndices[gallery.id])
            assertEquals(5, graph.data.recentsRepository.observeWatchedPosts().first().single().maxViewedMediaNumber)
            val neighbor = testPost(SourceKey.PIXIV, "unwatched-neighbor")
            val neighborLaunch = workflow.prepareResumableSession(launch.copy(posts = listOf(neighbor, gallery)))
            assertEquals(0, neighborLaunch.initialMediaIndices[neighbor.id])
            assertEquals(1, neighborLaunch.initialMediaIndices[gallery.id])
            val viewer = testViewerOwner(SavedStateHandle(), scopeOverride = this@runTest)
            viewer.replaceSession(neighborLaunch)
            viewer.onAction(ViewerAction.SelectPage(1))
            assertEquals(1, viewer.state.value.currentPage?.selectedMediaIndex)
            graph.data.flushPendingWrites()
            val fromDisk = FileBackedReadingPositionRepository(graph.data.storageDirectory)
            assertEquals(2, fromDisk.get(gallery.id, RecentPostSection.WATCHED)?.mediaNumber)

            val restarted = workflow.prepareResumableSession(launch, startOver = true)
            assertEquals(0, restarted.initialMediaIndices[gallery.id])
            assertEquals(5, graph.data.recentsRepository.observeWatchedPosts().first().single().maxViewedMediaNumber)
        }
    }

    @Test
    fun `Search, For You and Recents share last viewed media across entry points`() = runTest {
        val crossings = listOf(
            ViewerStreamSource.SEARCH to ViewerStreamSource.FOR_YOU,
            ViewerStreamSource.FOR_YOU to ViewerStreamSource.RECENTS,
            ViewerStreamSource.RECENTS to ViewerStreamSource.SEARCH,
        )
        val galleries = crossings.indices.map { index ->
            testPost(SourceKey.PIXIV, "shared-gallery-$index").copy(
                media = (1..5).map { ImageRef("https://fixture.invalid/$index-$it.jpg", null, "image/jpeg") },
                mediaCount = 5,
            )
        }
        withGraph(galleries) { graph, workflow ->
            val expectedIndices = mutableMapOf<com.theoriacodex.domain.model.PostId, Int>()
            crossings.forEachIndexed { index, (origin, destination) ->
                val gallery = galleries[index]
                val launch = ViewerSession(listOf(gallery), context(origin, "shared-$index"), liveSearchBinding = origin != ViewerStreamSource.RECENTS)
                workflow.recordVisiblePost(gallery, 5, launch)
                workflow.recordVisibleMediaProgress(gallery, 2, launch)
                expectedIndices[gallery.id] = 1
                val target = launch.copy(context = context(destination, "target-$index"))
                val resumed = workflow.prepareResumableSession(target)
                assertEquals(1, resumed.initialMediaIndices[gallery.id])
                assertEquals(target.copy(posts = resumed.posts, initialMediaIndices = expectedIndices.toMap()), resumed)
                val recent = graph.data.recentsRepository.observeWatchedPosts().first().first { it.post.id == gallery.id }
                assertEquals(RecentPostSection.WATCHED, recent.section)
                assertEquals(5, recent.maxViewedMediaNumber)
            }
        }
    }

    @Test
    fun `related shelf restoration stays transient`() = runTest {
        val post = testPost(SourceKey.PIXIV, "related")
        withGraph(listOf(post)) { _, workflow ->
            assertNull(workflow.restoreSession(ViewerRestorationRequest(
                ViewerSessionIdentity("related", "related", ViewerStreamSource.RELATED.name),
                post.id, listOf(post.id), 0, null,
            )))
        }
    }

    @Test
    fun `a rebuilt search Viewer takes back the search its saves are ranked by (ADR 0178)`() = runTest {
        val post = testPost(SourceKey.PIXIV, "1")
        val query = emptySearchQuery().withIncludeTermsAsRequired(listOf(SearchTerm("sky")))
        withGraph(listOf(post)) { graph, workflow ->
            graph.content.ensureCodex("collection", "Collection")
            graph.content.addItems("collection", listOf(post))
            graph.data.recentsRepository.recordSearch(query, "searched", RecentSearchKind.UNIFIED, listOf(SourceKey.PIXIV))

            suspend fun rebuilt(queryHash: String): ViewerSession? {
                val saved = SavedStateHandle()
                testViewerOwner(saved, scopeOverride = this@runTest)
                    .replaceSession(ViewerSession(listOf(post), context(ViewerStreamSource.SEARCH, queryHash)))
                val cold = testViewerOwner(SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) }), scopeOverride = this@runTest)
                return workflow.restoreSession(requireNotNull(cold.restorationRequest))
            }

            assertEquals(query, requireNotNull(rebuilt("searched")).saveQuery)
            assertNull(requireNotNull(rebuilt("never-recorded")).saveQuery)
        }
    }

    private suspend fun TestScope.withGraph(
        posts: List<Post>,
        data: (JourneyAppContainer) -> DataDependencies = { it.data.copy(readingPositions = FileBackedReadingPositionRepository(it.data.storageDirectory)) },
        feedOwner: (ViewerStreamSource) -> ViewerFeedOwner? = { null },
        block: suspend (JourneyAppContainer, ViewerRouteWorkflow) -> Unit,
    ) {
        val graph = JourneyAppContainer(
            ApplicationProvider.getApplicationContext(), temporary.newFolder(),
            posts.groupBy { it.id.source }, this,
        )
        try {
            graph.awaitReady()
            val offlineMedia = OfflineMediaCoordinator(
                OfflineMediaStore(temporary.newFolder(), StandardTestDispatcher(testScheduler)), backgroundScope,
                { it }, { emptyList() }, { _, _, _ -> error("Restoration never saves media offline") },
            )
            val workflow = ViewerRouteWorkflow(
                data(graph),
                this, graph.sources, feedOwner, offlineMedia,
                providerDispatcher = StandardTestDispatcher(testScheduler),
            )
            block(graph, workflow)
        } finally {
            graph.shutdown()
        }
    }

    private fun context(source: ViewerStreamSource, query: String) = ViewerLaunchContext(
        query, 0, source, 0,
        recentsSection = RecentPostSection.WATCHED.takeIf { source == ViewerStreamSource.RECENTS },
    )
}
