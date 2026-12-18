package com.theoriacodex.app.benchmark

import android.graphics.Bitmap
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.ViewModelProvider
import com.theoriacodex.app.appshell.AppShellViewModel
import com.theoriacodex.app.appshell.ViewerSessionRetentionViewModel
import kotlinx.coroutines.launch
import java.io.File
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.theoriacodex.app.R
import com.theoriacodex.app.search.SearchResultCard
import com.theoriacodex.app.media.MediaDurationKey
import com.theoriacodex.app.media.MediaDurationState
import com.theoriacodex.app.media.MediaDurationStates
import com.theoriacodex.app.media.mediaDurationStates
import com.theoriacodex.app.ui.components.ProvideFeedMotion
import com.theoriacodex.app.ui.theme.TheoriaNightTheme
import com.theoriacodex.app.viewer.ViewerScreen
import com.theoriacodex.app.viewer.ViewerScreenConfig
import com.theoriacodex.app.viewer.ViewerScreenHost
import com.theoriacodex.app.viewer.state.ViewerAction
import com.theoriacodex.app.viewer.state.ViewerChromeState
import com.theoriacodex.app.viewer.state.ViewerSessionIdentity
import com.theoriacodex.app.viewer.state.createViewerUiState
import com.theoriacodex.app.viewer.state.reduceViewer
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey

class BenchmarkFixtureActivity : ComponentActivity() {
    private var journey: BenchmarkAppJourney? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val scenario = intent?.getStringExtra(EXTRA_SCENARIO)
        if (scenario in JOURNEY_SCENARIOS) {
            BenchmarkDurationStartSignal.reset()
            lifecycleScope.launch {
                val session = BenchmarkAppJourney.create(this@BenchmarkFixtureActivity, lifecycleScope,
                    agedStatistics = scenario == SCENARIO_JOURNEY_AGED_STATISTICS,
                    withSeries = scenario == SCENARIO_JOURNEY_SERIES)
                journey = session
                val viewer = ViewModelProvider(this@BenchmarkFixtureActivity)[ViewerSessionRetentionViewModel::class.java]
                val shell = ViewModelProvider(this@BenchmarkFixtureActivity)[AppShellViewModel::class.java]
                setContent {
                    TheoriaNightTheme {
                        BenchmarkAppJourneyContent(session, this@BenchmarkFixtureActivity, viewer, shell,
                            durationEnabled = scenario == "journey_duration")
                    }
                }
            }
            return
        }
        if (scenario == SCENARIO_SEARCH_DURATION) BenchmarkDurationStartSignal.reset()
        val mediaUri = "android.resource://$packageName/${R.raw.benchmark_loop}".toUri().toString()
        val chromePosts = if (scenario == SCENARIO_VIEWER_CHROME) chromePosts(mediaUri) else null
        setContent {
            TheoriaNightTheme {
                when (scenario) {
                    SCENARIO_SEARCH -> BenchmarkSearchFixture(
                        mediaUri = mediaUri,
                        durationEnrichmentEnabled = false,
                    )
                    SCENARIO_SEARCH_DURATION -> BenchmarkSearchFixture(
                        mediaUri = mediaUri,
                        durationEnrichmentEnabled = true,
                    )
                    SCENARIO_VIEWER -> BenchmarkViewerFixture(mediaUri)
                    SCENARIO_VIEWER_CHROME -> BenchmarkViewerFixture(mediaUri, chromePosts)
                    else -> error("Unknown benchmark fixture scenario: $scenario")
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        BenchmarkViewerObservation.attach(window.decorView as ViewGroup)
    }

    override fun onStop() {
        BenchmarkViewerObservation.detach(window.decorView)
        super.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        journey?.close()
        journey = null
    }

    private companion object {
        const val EXTRA_SCENARIO = "benchmark_scenario"
        const val SCENARIO_SEARCH = "search"
        const val SCENARIO_SEARCH_DURATION = "search_duration"
        const val SCENARIO_VIEWER = "viewer"
        const val SCENARIO_VIEWER_CHROME = "viewer_chrome"
        const val SCENARIO_JOURNEY_AGED_STATISTICS = "journey_aged_statistics"
        const val SCENARIO_JOURNEY_SERIES = "journey_series"
        val JOURNEY_SCENARIOS = setOf("journey_mixed", "journey_duration", SCENARIO_JOURNEY_AGED_STATISTICS, SCENARIO_JOURNEY_SERIES)
    }

    private fun chromePosts(mediaUri: String): List<Post> {
        val stills = List(CHROME_GALLERY_PAGES) { index -> solidStill("chrome_$index", CHROME_COLORS[index % CHROME_COLORS.size]) }
        val video = benchmarkPosts("benchmark_viewer", 1, mediaUri, BENCHMARK_MEDIA_DURATION_MS).single()
        return listOf(stillPost("chrome_still", listOf(stills.first())), video, stillPost("chrome_gallery", stills))
    }

    private fun solidStill(name: String, color: Int): ImageRef {
        val file = File(cacheDir, "$name.png")
        val bitmap = Bitmap.createBitmap(1080, 1520, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return ImageRef(url = null, localPath = file.absolutePath, mime = "image/png")
    }

    private fun stillPost(id: String, media: List<ImageRef>) = Post(
        id = PostId(SourceKey.GELBOORU, id),
        preview = media.first(),
        full = media.first(),
        media = media,
        pageUrl = null,
        width = 1080,
        height = 1520,
        canonicalTags = listOf("benchmark"),
        rawTags = listOf("benchmark"),
        authorName = "Offline fixture",
        createdAtEpochMs = 0L,
        title = id,
        mediaCount = media.size,
    )
}

@Composable
private fun rememberBenchmarkDurationStates(
    posts: List<Post>,
    enabled: Boolean,
): Map<MediaDurationKey, MediaDurationState> {
    val scope = rememberCoroutineScope()
    val resources = LocalContext.current.resources
    val workload = remember(posts, enabled) {
        if (enabled) {
            BenchmarkDurationWorkload(
                scope = scope,
                resources = resources,
                initialPosts = posts,
            )
        } else {
            null
        }
    }
    if (workload != null) {
        DisposableEffect(workload) {
            onDispose(workload::close)
        }
        LaunchedEffect(workload) {
            BenchmarkDurationStartSignal.generation.collect { generation ->
                if (generation > 0L) workload.start()
            }
        }
    }
    return workload?.states?.collectAsState()?.value.orEmpty()
}

@Composable
private fun BenchmarkSearchFixture(
    mediaUri: String,
    durationEnrichmentEnabled: Boolean,
) {
    val posts = remember(mediaUri, durationEnrichmentEnabled) {
        benchmarkPosts(
            prefix = "benchmark_search",
            count = SEARCH_POST_COUNT,
            mediaUri = mediaUri,
            durationMs = if (durationEnrichmentEnabled) null else BENCHMARK_MEDIA_DURATION_MS,
        )
    }
    val decisions = rememberBenchmarkDurationStates(posts, durationEnrichmentEnabled)
    val durationStates = remember(posts, decisions) { mediaDurationStates(posts, decisions) }
    val resolvedCount = posts.count { post ->
        post.durationMs != null || durationStates[post] is MediaDurationState.Known
    }
    val statusDescription = when {
        resolvedCount == SEARCH_POST_COUNT -> DURATION_SETTLED_DESCRIPTION
        resolvedCount == 0 -> "Waiting 0/$SEARCH_POST_COUNT"
        else -> "Resolving $resolvedCount/$SEARCH_POST_COUNT"
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (durationEnrichmentEnabled) {
                    Modifier
                        .semantics {
                            testTagsAsResourceId = true
                            contentDescription = statusDescription
                        }
                        .testTag(DURATION_STATUS_TAG)
                } else {
                    Modifier
                },
            ),
    ) {
        BenchmarkSearchGrid(posts, durationStates)
    }
}

@Composable
private fun BenchmarkSearchGrid(posts: List<Post>, durationStates: MediaDurationStates) {
    val gridState = rememberLazyGridState()
    ProvideFeedMotion(gridState) {
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(2),
            modifier = Modifier
                .fillMaxSize()
                .semantics { testTagsAsResourceId = true }
                .testTag(SEARCH_GRID_TAG),
            contentPadding = PaddingValues(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(posts, key = { post -> post.id.sourcePostId }) { post ->
                SearchResultCard(
                    post = post,
                    pixivUgoiraClient = null,
                    acquiredDurationMs = (durationStates[post] as? MediaDurationState.Known)?.durationMs,
                    playbackDiagnosticsEnabled = true,
                    onClick = {},
                )
            }
        }
    }
}

@Composable
private fun BenchmarkViewerFixture(
    mediaUri: String,
    fixturePosts: List<Post>? = null,
) {
    val posts = remember(mediaUri) {
        fixturePosts ?: benchmarkPosts(
            prefix = "benchmark_viewer",
            count = VIEWER_POST_COUNT,
            mediaUri = mediaUri,
            durationMs = BENCHMARK_MEDIA_DURATION_MS,
        )
    }
    var viewerState by remember(posts) {
        mutableStateOf(
            createViewerUiState(
                session = ViewerSessionIdentity("benchmark-viewer-session"),
                posts = posts,
            ),
        )
    }
    val viewerChrome = remember(posts) { mutableStateOf(ViewerChromeState()) }
    val config = remember { ViewerScreenConfig(playbackDiagnosticsEnabled = true) }
    val host = remember(posts) {
        ViewerScreenHost(onAction = { action: ViewerAction ->
            val step = reduceViewer(viewerState, viewerChrome.value, action)
            viewerChrome.value = step.chrome
            viewerState = step.reduction.state
        })
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .semantics { testTagsAsResourceId = true },
    ) {
        ViewerScreen(
            uiState = viewerState,
            chrome = viewerChrome,
            host = host,
            config = config,
        )
    }
}

private fun benchmarkPosts(
    prefix: String,
    count: Int,
    mediaUri: String,
    durationMs: Long?,
): List<Post> {
    return List(count) { index ->
        val media = ImageRef(
            url = mediaUri,
            localPath = null,
            mime = "video/mp4",
            isAnimated = true,
        )
        Post(
            id = PostId(SourceKey.RULE34VIDEO, "${prefix}_$index"),
            preview = ImageRef(url = null, localPath = null, mime = "image/jpeg"),
            full = media,
            media = listOf(media),
            pageUrl = null,
            width = 640,
            height = 360,
            canonicalTags = listOf("benchmark"),
            rawTags = listOf("benchmark"),
            authorName = "Offline fixture",
            createdAtEpochMs = index.toLong(),
            title = "Benchmark video ${index + 1}",
            durationMs = durationMs,
            mediaCount = 1,
        )
    }
}

private const val SEARCH_GRID_TAG = "benchmark_search_grid"
internal const val SEARCH_POST_COUNT = 24
private const val VIEWER_POST_COUNT = 6
private const val CHROME_GALLERY_PAGES = 5
private val CHROME_COLORS = intArrayOf(0xFF2E7D32.toInt(), 0xFF1565C0.toInt(), 0xFFC62828.toInt(), 0xFFF9A825.toInt())
internal const val BENCHMARK_MEDIA_DURATION_MS = 2_000L
