package com.theoriacodex.app.screenshots

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.theoriacodex.app.series.SeriesTabScreen
import com.theoriacodex.app.series.SeriesTabViewModel
import com.theoriacodex.app.series.StoredOnly
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.ui.theme.TheoriaNightTheme
import com.theoriacodex.data.repository.DownloadScheduler
import com.theoriacodex.data.repository.FakeSeriesTransport
import com.theoriacodex.data.repository.FollowedCheck
import com.theoriacodex.data.repository.FollowedSeries
import com.theoriacodex.data.repository.OfflineMediaStore
import com.theoriacodex.data.repository.SeriesDownloadQueue
import com.theoriacodex.data.repository.SeriesDownloads
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.data.repository.WaitsForWifi
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.EntryMedia
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesCovers
import com.theoriacodex.domain.series.SeriesEntries
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesFilter
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.SeriesPage
import com.theoriacodex.domain.series.SeriesSource
import com.theoriacodex.domain.series.extensionSourceKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w411dp-h914dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SeriesDownloadsScreenshotTest {
    @get:Rule val compose = createComposeRule()

    @get:Rule val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val titles = listOf("Moss Lane", "Salt Road", "Fern Gate", "Quiet Harbor", "Dune Step", "Paper Lantern", "Kelp Row", "Ash Tower", "Pine Walk")
        .mapIndexed { index, title -> SeriesId(kindOf(title).extensionSourceKey(index + 1L), "/$index") to title }.toMap()
    private val repository = object : SeriesRepository by StoredOnly(StoredSeries(Series(titles.keys.first(), "Moss Lane")), emptyList()) {
        private val followed = titles.map { (id, title) -> FollowedSeries(Series(id, title), unreadCount = 3, followedAtEpochMs = 0, started = true) }

        override fun observeFollowed() = flowOf(followed)

        override fun observeHasFollowed() = flowOf(true)

        override suspend fun series(id: SeriesId) = StoredSeries(Series(id, titles.getValue(id)))

        override suspend fun entries(id: SeriesId) = (1..60).map {
            StoredSeriesEntry(SeriesEntry("$it", "${if (kindOf(titles.getValue(id)) == SeriesKind.ANIME) "Episode" else "Chapter"} $it"), it, firstSeenAtEpochMs = 0)
        }

        override suspend fun storedEntries(id: SeriesId) = entries(id)

        override suspend fun listedEntry(id: SeriesId, address: String) = entries(id).first { it.entry.address == address }

        override suspend fun storedEntry(id: SeriesId, address: String) = listedEntry(id, address)
    }

    @After fun stop() = runBlocking { scope.coroutineContext.job.cancelAndJoin() }

    @Test fun `series downloads`() {
        show()
        compose.onRoot().captureRoboImage("series_downloads_ring.png")

        compose.onNodeWithContentDescription("Downloads").performClick()
        compose.waitUntilSettled(TIMEOUT) { compose.onAllNodesWithText("Cancel all").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        captureScreenRoboImage("series_downloads_sheet.png")
    }

    @Config(qualifiers = "w384dp-h600dp-xxhdpi")
    @Test fun `series downloads beside the collapsed search`() {
        show()
        compose.onRoot().performTouchInput { swipeUp() }
        compose.onRoot().performTouchInput { swipeDown() }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("series_downloads_ring_collapsed.png")
    }

    private fun show() {
        val (moss, salt, fern) = titles.keys.toList()
        val downloads = SeriesDownloads(
            store = OfflineMediaStore(folder.newFolder()),
            queueFile = folder.root.resolve("queue.json"),
            repository = repository,
            source = { key -> TwoPages(key).takeIf { key != fern.source } },
            covers = SeriesCovers { null },
            transport = FakeSeriesTransport().apply { answer = { url -> if (url.endsWith("39/2")) awaitCancellation() } },
            scheduler = object : DownloadScheduler {
                override suspend fun schedule(automatic: Boolean) = Unit

                override suspend fun ensureScheduled(automatic: Boolean) = Unit
            },
            deleteAfterReading = { false },
        )
        val queue = SeriesDownloadQueue(downloads, repository, flowOf(Unit), flowOf(WaitsForWifi(automatic = true)), scope)
        runBlocking {
            downloads.download(moss, listOf("37", "38", "39", "40", "41"))
            downloads.download(fern, listOf("3", "4"))
            downloads.download(salt, listOf("12"), automatic = true)
            scope.launch { downloads.drain(automatic = false) }
            queue.progress.first { it?.fraction == 0.5f && it.done == 2 }
        }
        val viewModel = SeriesTabViewModel(repository, { emptyList() }, downloadQueue = queue) { _, _ -> FollowedCheck(emptyList(), checked = 0) }
        compose.setContent {
            TheoriaNightTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    SeriesTabScreen(viewModel, onOpenSeries = {}, onOpenExtensions = {}, onOpenSettings = {})
                }
            }
        }
        compose.waitUntilSettled { viewModel.content.value.following != null }
        compose.waitUntilSettled(TIMEOUT) { compose.onAllNodesWithContentDescription("Downloads").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    private class TwoPages(override val key: SourceKey) : SeriesSource {
        override val name = "Fixture"
        override val language = "en"

        override suspend fun popular(page: Int) = SeriesPage(emptyList(), hasNextPage = false)

        override suspend fun search(text: String, page: Int, filters: List<SeriesFilter>) = popular(page)

        override suspend fun details(series: Series) = series

        override suspend fun entries(series: Series, stored: List<SeriesEntry>) = SeriesEntries(emptyList())

        override suspend fun media(entry: SeriesEntry) =
            EntryMedia.Pages((1..2).map { ImageRef(url = "https://pages.test/${entry.address}/$it", localPath = null, mime = null) })
    }

    private companion object {
        const val TIMEOUT = 10_000L

        fun kindOf(title: String) = if (title == "Fern Gate") SeriesKind.ANIME else SeriesKind.MANGA
    }
}
