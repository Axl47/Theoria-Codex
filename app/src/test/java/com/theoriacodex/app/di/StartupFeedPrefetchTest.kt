package com.theoriacodex.app.di

import android.app.Application
import android.content.ContextWrapper
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkInfo
import android.net.Uri
import android.os.Bundle
import com.theoriacodex.app.MainActivity
import com.theoriacodex.app.isStartupFeedHostActivity
import com.theoriacodex.app.media.APP_LOCK_ENABLED_KEY
import com.theoriacodex.app.media.appLockPreferences
import com.theoriacodex.app.clearDeliveries
import com.theoriacodex.app.quietDeliveries
import com.theoriacodex.app.search.LAST_ACTIVE_QUERY_KEY
import com.theoriacodex.app.search.defaultQuery
import com.theoriacodex.app.search.searchExecutionKey
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.app.search.state.modeKey
import com.theoriacodex.app.search.withSearchAnimationFilter
import com.theoriacodex.app.ui.TopLevelDestination
import com.theoriacodex.app.ui.components.SEARCH_FEED_FAB_CONTEXT
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructure
import com.theoriacodex.app.viewer.VideoPlaybackInfrastructureOwner
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.data.repository.FirstPageStore
import com.theoriacodex.data.repository.InMemoryQueryRepository
import com.theoriacodex.data.repository.InMemoryReadingPositionRepository
import com.theoriacodex.data.repository.InMemoryRecentsRepository
import com.theoriacodex.data.repository.InMemorySettingsRepository
import com.theoriacodex.data.repository.InMemoryUiRestoreRepository
import com.theoriacodex.data.repository.ReadingPosition
import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.data.repository.SearchScrollState
import com.theoriacodex.data.repository.SourceRuntimeSettings
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.MediaFilter
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkInfo

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class StartupFeedPrefetchTest {
    @get:Rule val temporary = TemporaryFolder()

    private val positions = InMemoryReadingPositionRepository()
    private val recents = InMemoryRecentsRepository()
    private val application = RuntimeEnvironment.getApplication()

    @Before
    fun resetEnvironment() {
        appLockPreferences(application).edit().putBoolean(APP_LOCK_ENABLED_KEY, false).commit()
        setMetered(false)
    }

    private fun setMetered(metered: Boolean) {
        val type = if (metered) ConnectivityManager.TYPE_MOBILE else ConnectivityManager.TYPE_WIFI
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, type, 0, true, NetworkInfo.State.CONNECTED)
        shadowOf(application.getSystemService(ConnectivityManager::class.java)).setActiveNetworkInfo(info)
    }

    private fun videoPost(index: Int, source: SourceKey = SourceKey.RULE34VIDEO, mime: String = "video/mp4", url: String = "https://cdn.example/clip_$index.mp4"): Post {
        val ref = ImageRef(url = url, localPath = null, mime = mime)
        return Post(
            id = PostId(source, "post_$index"),
            preview = ImageRef(url = "https://cdn.example/thumb_$index.jpg", localPath = null, mime = "image/jpeg"),
            full = ref,
            media = listOf(ref),
            pageUrl = null,
            width = 1920,
            height = 1080,
            canonicalTags = emptyList(),
            rawTags = emptyList(),
            authorName = null,
            createdAtEpochMs = null,
            isVideo = true,
        )
    }

    private fun imagePost(index: Int, source: SourceKey = SourceKey.DANBOORU): Post {
        val ref = ImageRef(url = "https://cdn.example/img_$index.jpg", localPath = null, mime = "image/jpeg")
        return Post(
            id = PostId(source, "img_$index"),
            preview = ref,
            full = ref,
            media = listOf(ref),
            pageUrl = null,
            width = 800,
            height = 1200,
            canonicalTags = emptyList(),
            rawTags = emptyList(),
            authorName = null,
            createdAtEpochMs = null,
        )
    }

    @Test
    fun `search tab prefetches only the restored query first screen from its saved scroll offset and applies query filters (ADR 0269)`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val queries = InMemoryQueryRepository()
        val unified = defaultQuery(QueryMode.Unified)
        val key = searchExecutionKey(unified, SearchSourceScope.GlobalUnified)
        val uiRestore = InMemoryUiRestoreRepository()
        uiRestore.setLastTab(TopLevelDestination.Search.route)
        uiRestore.setSearchScrollState(key, SearchScrollState(firstVisibleItemIndex = 2, firstVisibleItemOffsetPx = 100))
        val custom = requireNotNull(SourceKey.parse("custom_site_example"))
        val settings = InMemorySettingsRepository()
        settings.updateSettings {
            it.copy(runtime = SourceRuntimeSettings(enabledSources = setOf(SourceKey.RULE34VIDEO, SourceKey.DANBOORU, custom)))
        }
        val searchStore = FirstPageStore(File(temporary.root, FirstPageStore.SEARCH_FILE_NAME), dispatcher)
        searchStore.save(
            key,
            listOf(
                videoPost(0),
                videoPost(1),
                videoPost(2),
                videoPost(99, source = SourceKey.GELBOORU),
                imagePost(3),
                videoPost(4, source = custom, url = "https://custom.example/stream.m3u8", mime = "application/x-mpegURL"),
                videoPost(5),
                videoPost(6),
                videoPost(7),
                videoPost(8),
            ),
        )

        val requests = startupFirstScreenVideoRequests(
            queryRepository = queries,
            uiRestoreRepository = uiRestore,
            settingsRepository = settings,
            searchFirstPage = searchStore,
            availableSources = { setOf(SourceKey.RULE34VIDEO, SourceKey.DANBOORU, SourceKey.GELBOORU, custom) },
            readingPositions = positions,
            recents = recents,
        )

        assertEquals(
            listOf(
                "https://cdn.example/clip_2.mp4",
                "https://custom.example/stream.m3u8",
                "https://cdn.example/clip_5.mp4",
                "https://cdn.example/clip_6.mp4",
                "https://cdn.example/clip_7.mp4",
            ),
            requests.map { it.location },
        )

        val animatedQuery = unified.copy(media = MediaFilter.ANIMATED)
        queries.upsertAppliedQueries(mapOf(modeKey(animatedQuery.mode) to animatedQuery, LAST_ACTIVE_QUERY_KEY to animatedQuery))
        val animatedKey = searchExecutionKey(animatedQuery, SearchSourceScope.GlobalUnified)
        uiRestore.setSearchScrollState(animatedKey, SearchScrollState(firstVisibleItemIndex = 1, firstVisibleItemOffsetPx = 0))
        searchStore.save(animatedKey, listOf(imagePost(0), videoPost(1), imagePost(2), videoPost(3), videoPost(4)))
        val animatedRequests = startupFirstScreenVideoRequests(
            queries, uiRestore, settings, searchStore, { setOf(SourceKey.RULE34VIDEO, SourceKey.DANBOORU) }, positions, recents,
        )
        assertEquals(
            listOf("https://cdn.example/clip_1.mp4", "https://cdn.example/clip_3.mp4", "https://cdn.example/clip_4.mp4"),
            animatedRequests.map { it.location },
        )

        searchStore.save("stale-query-key", listOf(videoPost(0)))
        assertTrue(
            startupFirstScreenVideoRequests(
                queries, uiRestore, settings, searchStore, { setOf(SourceKey.RULE34VIDEO, custom) }, positions, recents,
            ).isEmpty(),
        )

        val single = defaultQuery(QueryMode.Source(SourceKey.GELBOORU))
        queries.upsertAppliedQueries(mapOf(modeKey(single.mode) to single, LAST_ACTIVE_QUERY_KEY to single))
        searchStore.save(searchExecutionKey(single, SearchSourceScope.Single(SourceKey.GELBOORU)), listOf(videoPost(10, source = SourceKey.GELBOORU)))
        val singleRequests = startupFirstScreenVideoRequests(
            queries, uiRestore, settings, searchStore, { setOf(SourceKey.RULE34VIDEO, SourceKey.GELBOORU) }, positions, recents,
        )
        assertEquals(listOf("https://cdn.example/clip_10.mp4"), singleRequests.map { it.location })
    }

    @Test
    fun `search tab skips startup prefetch when deferred visibility filters are active (ADR 0269)`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val queries = InMemoryQueryRepository()
        val unified = defaultQuery(QueryMode.Unified)
        val key = searchExecutionKey(unified, SearchSourceScope.GlobalUnified)
        val uiRestore = InMemoryUiRestoreRepository()
        uiRestore.setLastTab(TopLevelDestination.Search.route)
        val settings = InMemorySettingsRepository()
        settings.updateSettings { it.copy(runtime = SourceRuntimeSettings(enabledSources = setOf(SourceKey.RULE34VIDEO))) }
        val searchStore = FirstPageStore(File(temporary.root, FirstPageStore.SEARCH_FILE_NAME), dispatcher)
        searchStore.save(key, (1..6).map { videoPost(it) })

        val blockingStates = listOf(
            FeedFabRestoreState(hideLiked = true),
            FeedFabRestoreState(hideSaved = true),
            FeedFabRestoreState(hideWatched = true),
            FeedFabRestoreState().withSearchAnimationFilter(unified.mode) { it.copy(durationMinBucket = 1, durationMaxBucket = 9) },
        )
        blockingStates.forEach { fabState ->
            uiRestore.setFeedFabRestoreState(SEARCH_FEED_FAB_CONTEXT, fabState)
            assertTrue(
                "Expected skip for $fabState",
                startupFirstScreenVideoRequests(queries, uiRestore, settings, searchStore, { setOf(SourceKey.RULE34VIDEO) }, positions, recents).isEmpty(),
            )
        }
    }

    @Test
    fun `non-search tabs produce no startup video requests (ADR 0269)`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val queries = InMemoryQueryRepository()
        val uiRestore = InMemoryUiRestoreRepository()
        val settings = InMemorySettingsRepository()
        val searchStore = FirstPageStore(File(temporary.root, FirstPageStore.SEARCH_FILE_NAME), dispatcher)
        val key = searchExecutionKey(defaultQuery(QueryMode.Unified), SearchSourceScope.GlobalUnified)
        searchStore.save(key, (1..6).map { videoPost(it) })

        listOf(TopLevelDestination.ForYou, TopLevelDestination.Library, TopLevelDestination.Series).forEach { destination ->
            uiRestore.setLastTab(destination.route)
            assertTrue(
                startupFirstScreenVideoRequests(queries, uiRestore, settings, searchStore, { setOf(SourceKey.RULE34VIDEO) }, positions, recents).isEmpty(),
            )
        }
    }

    @Test
    fun `app lock or metered startup skips prefetch without initializing playback infrastructure (ADR 0269)`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val queries = InMemoryQueryRepository()
        val uiRestore = InMemoryUiRestoreRepository()
        uiRestore.setLastTab(TopLevelDestination.Search.route)
        val settings = InMemorySettingsRepository()
        settings.updateSettings { it.copy(runtime = SourceRuntimeSettings(enabledSources = setOf(SourceKey.RULE34VIDEO))) }
        val searchStore = FirstPageStore(File(temporary.root, FirstPageStore.SEARCH_FILE_NAME), dispatcher)
        searchStore.save(searchExecutionKey(defaultQuery(QueryMode.Unified), SearchSourceScope.GlobalUnified), listOf(videoPost(1)))
        val owner = object : ContextWrapper(application), VideoPlaybackInfrastructureOwner {
            override val videoPlaybackInfrastructure: VideoPlaybackInfrastructure
                get() = throw AssertionError("Playback infrastructure must not initialize when startup prefetch is skipped")
        }

        appLockPreferences(application).edit().putBoolean(APP_LOCK_ENABLED_KEY, true).commit()
        prefetchStartupFeedVideos(owner, queries, uiRestore, settings, searchStore, { setOf(SourceKey.RULE34VIDEO) }, positions, recents)

        appLockPreferences(application).edit().putBoolean(APP_LOCK_ENABLED_KEY, false).commit()
        setMetered(true)
        prefetchStartupFeedVideos(owner, queries, uiRestore, settings, searchStore, { setOf(SourceKey.RULE34VIDEO) }, positions, recents)

        setMetered(false)
        uiRestore.setLastTab(TopLevelDestination.Library.route)
        prefetchStartupFeedVideos(owner, queries, uiRestore, settings, searchStore, { setOf(SourceKey.RULE34VIDEO) }, positions, recents)
    }

    @Test
    fun `a gallery starts on its watched page even when that page is a still or only in history (ADR 0269)`() = runTest {
        val source = SourceKey.RULE34VIDEO
        val settings = InMemorySettingsRepository()
        settings.updateSettings { it.copy(runtime = SourceRuntimeSettings(enabledSources = setOf(source))) }
        val query = defaultQuery(QueryMode.Unified)
        val store = FirstPageStore(File(temporary.root, FirstPageStore.SEARCH_FILE_NAME), StandardTestDispatcher(testScheduler))
        val first = videoPost(1)
        val gallery = first.copy(media = listOfNotNull(first.full, videoPost(2).full, imagePost(3).full), mediaCount = 3)
        val key = searchExecutionKey(query, SearchSourceScope.GlobalUnified)
        store.save(key, listOf(gallery))
        suspend fun selected() = startupFirstScreenVideoRequests(
            InMemoryQueryRepository(), InMemoryUiRestoreRepository(), settings, store, { setOf(source) }, positions, recents,
        ).map { it.location }

        assertEquals(listOf("https://cdn.example/clip_1.mp4"), selected())
        positions.record(ReadingPosition(first.id, RecentPostSection.WATCHED, 3, 1L))
        assertTrue(selected().isEmpty())
        positions.record(ReadingPosition(first.id, RecentPostSection.WATCHED, 2, 2L))
        assertEquals(listOf("https://cdn.example/clip_2.mp4"), selected())
        store.save(key, listOf(first))
        recents.recordWatchedPost(gallery, com.theoriacodex.data.repository.ViewerStreamSource.SEARCH, key, RecentPostSection.WATCHED, 2)
        assertEquals(listOf("https://cdn.example/clip_2.mp4"), selected())
    }

    @Test
    fun `a pending link or saved navigation defers selection to the restored screen (ADR 0269)`() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()
        assertTrue(isStartupFeedHostActivity(activity, null))
        val link = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/post"))
        activity.intent = link
        assertFalse(isStartupFeedHostActivity(activity, null))
        val state = Bundle()
        quietDeliveries().apply { receive(link); save(state) }
        clearDeliveries()
        activity.intent = Intent()
        assertFalse(isStartupFeedHostActivity(activity, state))
        assertFalse(isStartupFeedHostActivity(activity, Bundle()))
    }

    @Test
    fun `startup waits for the host and cancels outstanding fetches once on exit (ADR 0269)`() = runTest {
        val startup = StartupFeedPrefetch()
        var starts = 0
        var stops = 0
        repeat(2) {
            startup.schedule(this) {
                starts++
                return@schedule { stops++ }
            }
        }
        advanceUntilIdle()
        assertEquals(0, starts)
        startup.hostCreated()
        advanceUntilIdle()
        assertEquals(1, starts)
        repeat(2) { startup.stop() }
        advanceUntilIdle()
        assertEquals(1, stops)
    }

    @Test
    fun `leaving while stores load prevents a late startup fetch (ADR 0269)`() = runTest {
        val startup = StartupFeedPrefetch()
        val ready = CompletableDeferred<Unit>()
        var fetched = false
        startup.hostCreated()
        startup.schedule(this) {
            ready.await()
            fetched = true
            null
        }
        advanceUntilIdle()
        startup.stop()
        ready.complete(Unit)
        advanceUntilIdle()
        assertFalse(fetched)
    }
}
