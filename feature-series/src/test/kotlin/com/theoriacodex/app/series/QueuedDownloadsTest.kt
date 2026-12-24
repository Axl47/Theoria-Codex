package com.theoriacodex.app.series

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.ui.components.SETTINGS_LABEL
import com.theoriacodex.data.repository.DownloadHold
import com.theoriacodex.data.repository.QueueProgress
import com.theoriacodex.data.repository.QueuedEntry
import com.theoriacodex.data.repository.QueuedRun
import com.theoriacodex.data.repository.SeriesDownloadQueue
import com.theoriacodex.data.repository.SeriesDownloads
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.data.repository.WaitsForWifi
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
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
@Config(application = Application::class, qualifiers = "w411dp-h914dp-xxhdpi")
class QueuedDownloadsTest {
    @get:Rule val compose = createComposeRule()

    @get:Rule val folder = TemporaryFolder()

    private val moss = SeriesId(SourceKey.parseOrThrow("custom_mihon_1"), "/moss")
    private val salt = SeriesId(SourceKey.parseOrThrow("custom_aniyomi_2"), "/salt")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After fun stop() = runBlocking { scope.coroutineContext.job.cancelAndJoin() }

    @Test
    fun theRingSaysHowManyAreDoneWithoutRecomposingWhatHoldsIt() {
        val progress = MutableStateFlow<QueueProgress?>(QueueProgress(3, 12, 0f))
        var compositions = 0
        compose.setContent {
            MaterialTheme {
                SideEffect { compositions++ }
                rememberDownloadRing(progress) {}?.invoke()
            }
        }
        val ring = compose.onNodeWithContentDescription(DOWNLOADS)
        ring.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "3 of 12 done"))

        (1..50).forEach { step ->
            progress.value = QueueProgress(3, 12, step / 50f)
            compose.waitForIdle()
        }
        assertEquals(1, compositions)

        progress.value = QueueProgress(4, 12, null)
        ring.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "4 of 12 done"))
        progress.value = null
        ring.assertDoesNotExist()
    }

    @Test
    fun theRingAppearsWithoutMovingTheGearOrTheCollapsedSearch() {
        val downloads = testDownloads(folder, names, Dispatchers.IO)
        show(downloads)
        val gear = compose.onNodeWithContentDescription(SETTINGS_LABEL)
        val gearBefore = gear.getUnclippedBoundsInRoot()
        runBlocking { downloads.download(moss, listOf("/m1")) }
        awaitRing()
        assertEquals(gearBefore, gear.getUnclippedBoundsInRoot())
        runBlocking { downloads.cancelAll() }
        compose.waitUntilSettled(TIMEOUT) { ringCount() == 0 }

        compose.onRoot().performTouchInput { swipeUp() }
        compose.waitForIdle()
        val search = compose.onNodeWithContentDescription("Expand Search")
        val collapsed = search.getUnclippedBoundsInRoot() to gear.getUnclippedBoundsInRoot()
        runBlocking { downloads.download(moss, listOf("/m1")) }
        awaitRing()
        compose.onRoot().performTouchInput { swipeDown(endY = centerY + 200) }
        compose.waitForIdle()

        assertEquals(collapsed, search.getUnclippedBoundsInRoot() to gear.getUnclippedBoundsInRoot())
        val ring = compose.onNodeWithContentDescription(DOWNLOADS).getUnclippedBoundsInRoot()
        val browse = compose.onNodeWithTag(seriesViewTag(SeriesView.BROWSE)).getUnclippedBoundsInRoot()
        assert(browse.right <= ring.left) { "$browse is under $ring" }
    }

    @Test
    fun theRingAppearsInTheOldSearchBarWithoutMovingTheGear() {
        val downloads = testDownloads(folder, names, Dispatchers.IO)
        show(downloads, oldSearchBar = true)
        val gear = compose.onNodeWithContentDescription(SETTINGS_LABEL)
        val before = gear.getUnclippedBoundsInRoot()
        runBlocking { downloads.download(moss, listOf("/m1")) }
        awaitRing()
        assertEquals(before, gear.getUnclippedBoundsInRoot())
    }

    @Test
    fun anOpenSheetIsStillOpenAfterTheScreenIsRebuilt() {
        val downloads = testDownloads(folder, names, Dispatchers.IO)
        runBlocking { downloads.download(moss, listOf("/m1")) }
        val restoration = StateRestorationTester(compose)
        val tab = tab(downloads)
        restoration.setContent { tab() }
        openSheet()

        restoration.emulateSavedInstanceStateRestore()

        compose.onNodeWithText("Cancel all").assertIsDisplayed()
    }

    @Test
    fun aSheetAtItsTopStaysThereWhenTheFirstSeriesMovesToTheEnd() {
        fun run(id: SeriesId, title: String, hold: DownloadHold?) =
            QueuedRun(id, title, waitsForWifi = false, (1..20).map { QueuedEntry("/$it", "$title $it", fetching = false, hold.takeIf { _ -> it == 1 }) })
        val runs = mutableStateOf(listOf(run(moss, "Moss", null), run(salt, "Salt", null)))
        compose.setContent { MaterialTheme { DownloadsSheet(runs.value, { null }, DownloadsSheetActions({}, { _, _ -> }, {}, {})) } }
        compose.onNodeWithText("Moss 1").assertIsDisplayed()

        runs.value = listOf(run(salt, "Salt", null), run(moss, "Moss", DownloadHold.RETRYING))
        compose.waitForIdle()

        compose.onNodeWithText("Salt 1").assertIsDisplayed()
        compose.onNodeWithText("Moss 1").assertDoesNotExist()
    }

    @Test
    fun theSheetCancelsOneOrAllAndClosesForGoodOnceNothingIsQueued() {
        val downloads = testDownloads(folder, names, Dispatchers.IO)
        runBlocking {
            downloads.download(moss, listOf("/m1", "/m2"))
            downloads.download(salt, listOf("/s1"))
        }
        val opened = mutableListOf<SeriesId>()
        show(downloads, opened::add)
        openSheet()

        compose.onNodeWithContentDescription("Cancel Chapter 1").performClick()
        compose.waitUntilSettled(TIMEOUT) { compose.onAllNodesWithText("Chapter 1").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Chapter 2").assertIsDisplayed()
        compose.onNodeWithText("Salt Road").performClick()
        compose.waitForIdle()
        assertEquals(listOf(salt), opened)
        compose.onNodeWithText("Cancel all").assertDoesNotExist()

        openSheet()
        compose.onNodeWithText("Cancel all").performClick()
        compose.waitUntilSettled(TIMEOUT) { compose.onAllNodesWithText("Cancel all").fetchSemanticsNodes().isEmpty() }
        runBlocking { downloads.download(moss, listOf("/m1")) }
        awaitRing()
        compose.onNodeWithText("Cancel all").assertDoesNotExist()
    }

    @Test
    fun aLongQueueKeepsItsPlaceWhenDownloadsFinishAndWhenTheScreenIsRebuilt() {
        val all = (1..300).map { QueuedEntry("/m$it", "Chapter $it", fetching = it == 1, hold = null) }
        val runs = mutableStateOf(listOf(QueuedRun(moss, "Moss Lane", waitsForWifi = false, all)))
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MaterialTheme { DownloadsSheet(runs.value, { 0.5f }, DownloadsSheetActions({}, { _, _ -> }, {}, {})) }
        }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Chapter 200"))
        compose.onNodeWithText("Chapter 200").assertIsDisplayed()

        runs.value = listOf(runs.value.single().copy(entries = all.drop(5)))
        compose.waitForIdle()
        compose.onNodeWithText("Chapter 200").assertIsDisplayed()

        val before = compose.onNodeWithText("Chapter 200").getUnclippedBoundsInRoot()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertEquals(before, compose.onNodeWithText("Chapter 200").getUnclippedBoundsInRoot())
    }

    @Test
    fun waitingForWifiIsSaidOnceAndHeldEntriesSayWhy() {
        val runs = listOf(
            QueuedRun(moss, "Moss Lane", waitsForWifi = false, listOf(QueuedEntry("/m1", "Chapter 1", fetching = false, hold = DownloadHold.RETRYING))),
            QueuedRun(moss, "Moss Lane", waitsForWifi = true, listOf(QueuedEntry("/m2", "Chapter 2", fetching = false, hold = null))),
            QueuedRun(salt, "Salt Road", waitsForWifi = true, listOf(QueuedEntry("/s1", "Episode 1", fetching = false, hold = null))),
            QueuedRun(salt, "Salt Road", waitsForWifi = false, listOf(QueuedEntry("/s2", "Episode 2", fetching = false, hold = DownloadHold.SOURCE_OFF))),
        )
        compose.setContent { MaterialTheme { DownloadsSheet(runs, { null }, DownloadsSheetActions({}, { _, _ -> }, {}, {})) } }

        compose.onNodeWithText("Waiting for Wi-Fi").assertIsDisplayed()
        compose.onNodeWithText("Retrying").assertIsDisplayed()
        compose.onNodeWithText("Extension off").assertIsDisplayed()
        val tops = listOf("Chapter 1", "Waiting for Wi-Fi", "Chapter 2", "Episode 1", "Episode 2").map { compose.onNodeWithText(it).getUnclippedBoundsInRoot().top }
        assertEquals(tops.sorted(), tops)
    }

    private fun show(downloads: SeriesDownloads, onOpenSeries: (SeriesId) -> Unit = {}, oldSearchBar: Boolean = false) {
        val tab = tab(downloads, onOpenSeries, oldSearchBar)
        compose.setContent { tab() }
        compose.waitForIdle()
    }

    private fun tab(downloads: SeriesDownloads, onOpenSeries: (SeriesId) -> Unit = {}, oldSearchBar: Boolean = false): @Composable () -> Unit {
        val sources = listOf(FakeSeriesSource("custom_mihon_1", "Paper Lantern", "en", count = 40))
        val queue = SeriesDownloadQueue(downloads, names, flowOf(Unit), flowOf(WaitsForWifi()), scope)
        val viewModel = SeriesTabViewModel(names, { sources }, downloadQueue = queue) { _, _ -> NOTHING_CHECKED }
        return {
            MaterialTheme { SeriesTabScreen(viewModel, onOpenSeries = onOpenSeries, onOpenExtensions = {}, onOpenSettings = {}, oldSearchBar = oldSearchBar) }
        }
    }

    private fun openSheet() {
        awaitRing()
        compose.onNodeWithContentDescription(DOWNLOADS).performClick()
        compose.waitUntilSettled(TIMEOUT) { compose.onAllNodesWithText("Cancel all").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun awaitRing() = compose.waitUntilSettled(TIMEOUT) { ringCount() == 1 }

    private fun ringCount() = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription)).fetchSemanticsNodes()
        .count { it.config[SemanticsProperties.StateDescription].endsWith("done") }

    private val names = object : SeriesRepository by NothingStored {
        override suspend fun series(id: SeriesId) = StoredSeries(Series(id, if (id == moss) "Moss Lane" else "Salt Road"))

        override suspend fun storedEntries(id: SeriesId) = when (id) {
            moss -> listOf(SeriesEntry("/m1", "Chapter 1"), SeriesEntry("/m2", "Chapter 2"))
            else -> listOf(SeriesEntry("/s1", "Episode 1"))
        }.mapIndexed { order, entry -> StoredSeriesEntry(entry, order, firstSeenAtEpochMs = 0) }
    }

    private companion object {
        const val TIMEOUT = 10_000L
    }
}
