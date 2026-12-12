@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.theoriacodex.app.viewer

import android.os.Process
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.TheoriaApplication
import com.theoriacodex.app.diagnostics.MediaStartPath
import com.theoriacodex.app.diagnostics.MediaSurface
import com.theoriacodex.app.diagnostics.MediaTimingRecord
import com.theoriacodex.app.diagnostics.MediaTimings
import com.theoriacodex.app.search.LAST_ACTIVE_QUERY_KEY
import com.theoriacodex.app.search.SearchResultCard
import com.theoriacodex.app.search.defaultQuery
import com.theoriacodex.app.search.searchExecutionKey
import com.theoriacodex.app.search.state.modeKey
import com.theoriacodex.app.search.state.sources
import com.theoriacodex.app.source.requestHeaders
import com.theoriacodex.app.ui.components.AdaptivePostGrid
import com.theoriacodex.app.ui.components.SEARCH_FEED_FAB_CONTEXT
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.data.repository.FirstPageStore
import com.theoriacodex.data.repository.SearchScrollState
import com.theoriacodex.data.storage.ApplicationDataState
import com.theoriacodex.data.storage.QueryStorageCodec
import com.theoriacodex.data.storage.QueryStorageRecord
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FeedColdStartBenchmarkTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val arguments = InstrumentationRegistry.getArguments()

    @Before
    fun checkEnvironment() {
        assumeTrue("Pass -e mediaBench true to run the media benchmark", arguments.getString("mediaBench") == "true")
        check(context.packageName == "com.theoriacodex.debug")
    }

    @Test
    fun prepareSearchTab() = runBlocking {
        val target = requireNotNull(arguments.getString("mediaBenchTargetTab")) { "Pass -e mediaBenchTargetTab" }
        val app = context.applicationContext as TheoriaApplication
        val container = app.awaitAppContainer()
        val uiRestore = container.data.uiRestoreRepository
        val queries = container.data.queryRepository
        val tabs = container.data.homeTabs
        var initialized = container.features.search.initializeRoute()
        val available = initialized.availableSources.toSet()
        var previousLastQueryJson = ""
        var previousModeKey = ""
        var previousModeQueryJson = ""
        if (target == "__restore__") {
            arguments.getString("mediaBenchRestoreTab")?.takeIf { it.isNotEmpty() }?.let { tabs.save(it) }
            val restoreScrollKey = arguments.getString("mediaBenchRestoreScrollKey")?.takeIf { it.isNotEmpty() }
                ?: searchExecutionKey(initialized.query, initialized.sourceScope)
            val restoreIndex = arguments.getString("mediaBenchRestoreScrollIndex")?.toIntOrNull()
            val restoreOffset = arguments.getString("mediaBenchRestoreScrollOffset")?.toIntOrNull()
            if (restoreIndex != null && restoreOffset != null) {
                uiRestore.setSearchScrollState(restoreScrollKey, SearchScrollState(restoreIndex, restoreOffset))
            }
            arguments.getString("mediaBenchRestoreFab")?.takeIf { it.isNotEmpty() }?.let { encoded ->
                uiRestore.setFeedFabRestoreState(SEARCH_FEED_FAB_CONTEXT, Json.decodeFromString(FeedFabRestoreState.serializer(), encoded))
            }
            val restoreModeKey = arguments.getString("mediaBenchRestoreModeKey")?.takeIf { it.isNotEmpty() }
            val restoreModeQuery = arguments.getString("mediaBenchRestoreModeQuery")?.takeIf { it.isNotEmpty() }
            if (restoreModeKey != null && restoreModeQuery != null) {
                queries.upsertAppliedQuery(
                    restoreModeKey,
                    QueryStorageCodec.decode(Json.decodeFromString(QueryStorageRecord.serializer(), restoreModeQuery)),
                )
            }
            arguments.getString("mediaBenchRestoreLastQuery")?.takeIf { it.isNotEmpty() }?.let { encoded ->
                queries.upsertAppliedQuery(
                    LAST_ACTIVE_QUERY_KEY,
                    QueryStorageCodec.decode(Json.decodeFromString(QueryStorageRecord.serializer(), encoded)),
                )
            }
            initialized = container.features.search.initializeRoute()
        } else if (target != "__none__") {
            val allowed = initialized.sourceScope.sources(initialized.runtime.enabledSources, available)
            val usableSource = SourceKey.RULE34VIDEO.takeIf { it in allowed }
                ?: allowed.firstOrNull { it != SourceKey.GELBOORU && it != SourceKey.NHENTAI }
            if (usableSource == null || initialized.query.dateRange != null) {
                val benchSource = SourceKey.RULE34VIDEO.takeIf { it in available }
                    ?: available.firstOrNull { it != SourceKey.GELBOORU && it != SourceKey.NHENTAI }
                    ?: SourceKey.RULE34VIDEO
                val benchMode = QueryMode.Source(benchSource)
                val benchModeKey = modeKey(benchMode)
                val previousLast = queries.observeAppliedQuery(LAST_ACTIVE_QUERY_KEY).first()
                if (previousLast != null) {
                    previousLastQueryJson = Json.encodeToString(QueryStorageRecord.serializer(), QueryStorageCodec.encode(previousLast))
                }
                val previousMode = queries.observeAppliedQuery(benchModeKey).first()
                if (previousMode?.dateRange != null) {
                    previousModeKey = benchModeKey
                    previousModeQueryJson = Json.encodeToString(QueryStorageRecord.serializer(), QueryStorageCodec.encode(previousMode))
                    queries.upsertAppliedQuery(benchModeKey, defaultQuery(benchMode))
                }
                queries.upsertAppliedQuery(LAST_ACTIVE_QUERY_KEY, defaultQuery(benchMode))
                initialized = container.features.search.initializeRoute()
            }
        }
        val executionKey = searchExecutionKey(initialized.query, initialized.sourceScope)
        val effectiveAllowed = initialized.sourceScope.sources(initialized.runtime.enabledSources, available)
        val source = SourceKey.RULE34VIDEO.takeIf { it in effectiveAllowed }
            ?: effectiveAllowed.firstOrNull { it != SourceKey.GELBOORU && it != SourceKey.NHENTAI }
            ?: SourceKey.RULE34VIDEO
        val previousTab = uiRestore.getLastTab()
        val previousScroll = uiRestore.getSearchScrollState(executionKey)
        val previousFab = uiRestore.getFeedFabRestoreStates()[SEARCH_FEED_FAB_CONTEXT]
        if (target != "__restore__" && target != "__none__") {
            if (previousTab != null && previousTab != target) tabs.save(target)
            uiRestore.setSearchScrollState(executionKey, SearchScrollState(0, 0))
            if (previousFab != null) {
                uiRestore.setFeedFabRestoreState(
                    SEARCH_FEED_FAB_CONTEXT,
                    previousFab.copy(
                        hideLiked = false,
                        hideSaved = false,
                        hideWatched = false,
                        durationMinBucket = 0,
                        durationMaxBucket = 25,
                        searchAnimationByScope = emptyMap(),
                    ),
                )
            }
        }
        reportMediaBench(
            instrumentation,
            "prepareSearchTab",
            JSONObject()
                .put("previousTab", previousTab ?: "")
                .put("previousTabPresent", previousTab != null)
                .put("previousScrollIndex", previousScroll?.firstVisibleItemIndex ?: 0)
                .put("previousScrollOffset", previousScroll?.firstVisibleItemOffsetPx ?: 0)
                .put("previousFab", previousFab?.let { Json.encodeToString(FeedFabRestoreState.serializer(), it) } ?: "")
                .put("previousLastQuery", previousLastQueryJson)
                .put("previousModeKey", previousModeKey)
                .put("previousModeQuery", previousModeQueryJson)
                .put("executionKey", executionKey)
                .put("source", source.id),
        )
    }

    @Test
    fun feedColdStart() = runBlocking {
        val processStartMs = Process.getStartElapsedRealtime()
        val testStartMs = SystemClock.elapsedRealtime()
        val app = context.applicationContext as TheoriaApplication
        val appOnCreateMs = app.createdAtElapsedMs
        val controlUrl = requireNotNull(arguments.getString("mediaBenchControlUrl")) { "Pass -e mediaBenchControlUrl" }
        val coldKey = requireNotNull(arguments.getString("mediaBenchColdKey")) { "Pass -e mediaBenchColdKey" }
        val containerReadyMs = AtomicLong(0L)
        val routeInitMs = AtomicLong(0L)
        val postsLoadedMs = AtomicLong(0L)
        val placedAt = ConcurrentHashMap<String, Long>()
        val activeAt = ConcurrentHashMap<String, Long>()
        val watcher = StandingStartWatcher()
        val recordsBeforeStop = HashSet<Any>()
        var loadedPosts = emptyList<Post>()
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setShowWhenLocked(true)
                activity.setTurnScreenOn(true)
            }
            withTimeout(PLAYER_TIMEOUT_MS) { while (scenario.state != Lifecycle.State.RESUMED) delay(POLL_MS) }
            scenario.onActivity { activity ->
                activity.setContent {
                    val containerState by app.appContainerState.collectAsStateWithLifecycle()
                    var posts by remember { mutableStateOf<List<Post>>(emptyList()) }
                    val ready = containerState as? ApplicationDataState.Ready
                    LaunchedEffect(ready) {
                        val container = ready?.value ?: return@LaunchedEffect
                        containerReadyMs.compareAndSet(0L, SystemClock.elapsedRealtime())
                        container.features.search.initializeRoute()
                        routeInitMs.compareAndSet(0L, SystemClock.elapsedRealtime())
                        val restored = FirstPageStore(File(context.cacheDir, FirstPageStore.SEARCH_FILE_NAME)).load(coldKey)
                        postsLoadedMs.compareAndSet(0L, SystemClock.elapsedRealtime())
                        loadedPosts = restored
                        posts = restored
                    }
                    MaterialTheme {
                        if (posts.isNotEmpty()) {
                            AdaptivePostGrid(posts, rememberLazyStaggeredGridState(), Modifier.fillMaxSize()) {
                                items(posts, key = { it.id.sourcePostId }) { post ->
                                    val clip = clipPath(post)
                                    Box(Modifier.onPlaced { placedAt.putIfAbsent(clip, SystemClock.elapsedRealtime()) }) {
                                        SearchResultCard(
                                            post = post,
                                            pixivUgoiraClient = null,
                                            onClick = null,
                                            onViewportChanged = { visible -> if (visible) activeAt.putIfAbsent(clip, SystemClock.elapsedRealtime()) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                watcher.start(activity.window.decorView)
            }
            var stopped = emptyList<String>()
            var rebuffering = 0
            var recovered = false
            try {
                val allRendered = withTimeoutOrNull(PLAYER_TIMEOUT_MS) {
                    while (watcher.firstFrames.size < COLD_CARDS) delay(POLL_MS)
                } != null
                if (!allRendered) {
                    var stoppedOnTimeout = emptyList<String>()
                    scenario.onActivity { stoppedOnTimeout = watcher.stoppedCards() }
                    val serverSnapshot = runCatching { fetchServerStats(controlUrl).toString() }.getOrNull()
                    error(
                        "Timed out waiting for $COLD_CARDS first frames: " +
                            "loaded=${loadedPosts.size} placed=${placedAt.keys} active=${activeAt.keys} " +
                            "leased=${watcher.leasedAt.keys} firstFrames=${watcher.firstFrames.keys} " +
                            "stopped=$stoppedOnTimeout server=$serverSnapshot",
                    )
                }
                delay(COLD_WATCH_MS)
                scenario.onActivity {
                    watcher.endFrameWindow()
                    stopped = watcher.stoppedCards()
                    rebuffering = watcher.rebufferingCount()
                    watcher.awaitResumeOfPaused()
                }
                check(stopped.isEmpty()) { "Every card must keep playing or rebuffer toward playing; stopped: $stopped" }
                recovered = withTimeoutOrNull(PLAYER_TIMEOUT_MS) { while (watcher.awaitingResume().isNotEmpty()) delay(POLL_MS) } != null
            } finally {
                recordsBeforeStop.addAll(MediaTimings.log.snapshot())
                scenario.onActivity {
                    watcher.stop()
                    context.videoPlaybackInfrastructure().feedPreviewPlayerPool.stopForViewer()
                }
                loadedPosts.forEach { post ->
                    post.full?.url?.let { url -> context.videoPlaybackInfrastructure().removeCached(url, post.id.source.requestHeaders()) }
                }
            }
            check(loadedPosts.size == COLD_CARDS) { "Restored feed must have $COLD_CARDS posts: ${loadedPosts.size}" }
            check(placedAt.size == COLD_CARDS) { "Every card must be on the first screen: ${placedAt.keys}" }
            check(recovered) { "Every rebuffering card must resume playing: ${watcher.awaitingResume()}" }
            val feedRecords = MediaTimings.log.snapshot()
                .filter { it !in recordsBeforeStop && it.event.surface == MediaSurface.FEED }
            check(feedRecords.size == COLD_CARDS) { "Every card must record its timing: $feedRecords" }
            val serverStats = fetchServerStats(controlUrl)
            report(
                clips = loadedPosts.map(::clipPath),
                milestones = ColdStartMilestones(
                    processStartMs = processStartMs,
                    appOnCreateMs = appOnCreateMs,
                    testStartMs = testStartMs,
                    containerReadyMs = containerReadyMs.get(),
                    routeInitMs = routeInitMs.get(),
                    postsLoadedMs = postsLoadedMs.get(),
                ),
                placedAt = placedAt,
                activeAt = activeAt,
                watcher = watcher,
                feedRecords = feedRecords,
                rebuffering = rebuffering,
                serverStats = serverStats,
            )
        }
    }

    private fun report(
        clips: List<String>,
        milestones: ColdStartMilestones,
        placedAt: Map<String, Long>,
        activeAt: Map<String, Long>,
        watcher: StandingStartWatcher,
        feedRecords: List<MediaTimingRecord>,
        rebuffering: Int,
        serverStats: JSONObject,
    ) {
        val ttfbMs = BenchConditions.of(arguments).ttfbMs
        val firstPlaced = placedAt.values.min()
        val timelines = serverStats.optJSONObject("timelines") ?: JSONObject()
        val firstServerResponseAt = clips.associateWith { clip ->
            val list = timelines.optJSONArray(clip)
            if (list != null && list.length() > 0) list.getJSONObject(0).getLong("at") else placedAt.getValue(clip)
        }
        val requestedAt = firstServerResponseAt.mapValues { (_, responseAt) -> responseAt - ttfbMs }
        fun fromPlaced(times: Map<String, Long>) = clips.map { clip -> times.getValue(clip) - placedAt.getValue(clip) }
        fun fromProcess(times: Map<String, Long>) = clips.map { clip -> times.getValue(clip) - milestones.processStartMs }
        val intervals = watcher.frameIntervalsMs()
        val typical = median(intervals)
        val feedEvents = feedRecords.map { it.event }
        val eventByClip = feedRecords.mapNotNull { record -> record.debug?.post?.let { it to record.event } }.toMap()
        val recordedFirstFrames = feedEvents.mapNotNull { it.firstFrameMs }
        val recordedFirstBytes = feedEvents.mapNotNull { it.firstByteMs }
        val clientFirstByteFromProcess = clips.mapNotNull { clip ->
            val event = eventByClip[clip] ?: return@mapNotNull null
            val firstByte = event.firstByteMs ?: return@mapNotNull null
            val firstFrame = event.firstFrameMs
            val firstByteAt = if (firstFrame != null) {
                watcher.firstFrames.getValue(clip) - (firstFrame - firstByte)
            } else {
                (activeAt[clip] ?: placedAt.getValue(clip)) + firstByte
            }
            firstByteAt - milestones.processStartMs
        }
        reportMediaBench(
            instrumentation,
            "feedColdStart",
            JSONObject()
                .put("feed_cold_first_byte_ms", recordedFirstBytes.takeIf { it.isNotEmpty() }?.let(::median))
                .put("feed_cold_recorded_ttff_ms", recordedFirstFrames.takeIf { it.isNotEmpty() }?.let(::median))
                .put("feed_cold_ttff_ms", median(fromPlaced(watcher.firstFrames)))
                .put("feed_cold_last_frame_ms", watcher.firstFrames.values.max() - firstPlaced)
                .put("feed_cold_lease_ms", median(fromPlaced(watcher.leasedAt)))
                .put("feed_cold_request_ms", median(fromPlaced(requestedAt)))
                .put("feed_cold_process_to_oncreate_ms", milestones.appOnCreateMs - milestones.processStartMs)
                .put("feed_cold_process_to_container_ms", milestones.containerReadyMs - milestones.processStartMs)
                .put("feed_cold_process_to_route_init_ms", milestones.routeInitMs - milestones.processStartMs)
                .put("feed_cold_process_to_posts_ms", milestones.postsLoadedMs - milestones.processStartMs)
                .put("feed_cold_process_to_placed_ms", median(fromProcess(placedAt)))
                .put("feed_cold_process_to_active_ms", median(clips.map { (activeAt[it] ?: placedAt.getValue(it)) - milestones.processStartMs }))
                .put("feed_cold_process_to_first_byte_ms", clientFirstByteFromProcess.takeIf { it.isNotEmpty() }?.let(::median))
                .put("feed_cold_process_to_first_frame_ms", median(fromProcess(watcher.firstFrames)))
                .put("feed_cold_process_to_last_frame_ms", watcher.firstFrames.values.max() - milestones.processStartMs)
                .put("feed_cold_connections", serverStats.optLong("connections"))
                .put("feed_cold_warm_starts", feedEvents.count { it.path == MediaStartPath.WARM_CONNECTION })
                .put("feed_cold_joined_starts", feedEvents.count { it.path == MediaStartPath.JOINED })
                .put("feed_cold_prefetch_starts", feedEvents.count { it.path == MediaStartPath.PREFETCH })
                .put("feed_cold_cache_starts", feedEvents.count { it.path == MediaStartPath.CACHE })
                .put("feed_cold_network_starts", feedEvents.count { it.path == MediaStartPath.NETWORK })
                .put("feed_cold_longest_frame_ms", intervals.max())
                .put("feed_cold_slow_frames", intervals.count { it > 2 * typical })
                .put("feed_cold_rebuffering", rebuffering)
                .put("diagnostics", JSONObject().apply {
                    put("testStart", milestones.testStartMs - milestones.processStartMs)
                    put("paths", JSONArray(feedEvents.map { it.path?.name }))
                    put("firstBytes", JSONArray(recordedFirstBytes))
                    put("firstFrames", JSONArray(recordedFirstFrames))
                    clips.forEach { clip ->
                        val event = eventByClip[clip]
                        put(clip, JSONObject()
                            .put("placed", placedAt.getValue(clip) - milestones.processStartMs)
                            .put("active", (activeAt[clip] ?: placedAt.getValue(clip)) - milestones.processStartMs)
                            .put("leased", watcher.leasedAt.getValue(clip) - milestones.processStartMs)
                            .put("serverFirstResponse", firstServerResponseAt.getValue(clip) - milestones.processStartMs)
                            .put("firstByteMs", event?.firstByteMs)
                            .put("path", event?.path?.name)
                            .put("firstFrame", watcher.firstFrames.getValue(clip) - milestones.processStartMs))
                    }
                })
                .put("server", serverStats.optJSONObject("snapshot") ?: JSONObject()),
        )
    }

    private suspend fun fetchServerStats(controlUrl: String): JSONObject = withContext(Dispatchers.IO) {
        val connection = (URL("$controlUrl/stats?since=0").openConnection() as HttpURLConnection).apply {
            connectTimeout = CONTROL_TIMEOUT_MS
            readTimeout = CONTROL_TIMEOUT_MS
        }
        try {
            JSONObject(connection.inputStream.bufferedReader().readText())
        } finally {
            connection.disconnect()
        }
    }

    private fun clipPath(post: Post) = "/clip_${post.id.sourcePostId.substringAfter('_')}.mp4"
}

private data class ColdStartMilestones(
    val processStartMs: Long,
    val appOnCreateMs: Long,
    val testStartMs: Long,
    val containerReadyMs: Long,
    val routeInitMs: Long,
    val postsLoadedMs: Long,
)

private const val COLD_CARDS = 6
private const val COLD_WATCH_MS = 1_000L
private const val POLL_MS = 20L
private const val CONTROL_TIMEOUT_MS = 5_000
