package com.theoriacodex.app.ui.routes

import androidx.compose.runtime.snapshots.Snapshot
import com.theoriacodex.app.ui.backstack.AppBackStack
import com.theoriacodex.app.ui.backstack.AppScreen
import com.theoriacodex.app.testing.TestScreenHost
import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.di.DataDependencies
import com.theoriacodex.app.fixtures.JourneyAppContainer
import com.theoriacodex.app.fixtures.tearDownJourney
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.data.repository.SettingsRepository
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.Codex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DestinationFirstFrameTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val graph by lazy {
        runBlocking(Dispatchers.IO) {
            JourneyAppContainer(ApplicationProvider.getApplicationContext(), temporary.newFolder(), emptyMap(), scope).also { container ->
                container.awaitReady()
                container.content.ensureCodex("kept", "Kept Codex")
            }
        }
    }

    private val show = mutableStateOf(true)

    @After fun cleanup() = compose.tearDownJourney(graph, scope) { show.value = false }

    private fun onlyFirstSettingsSubscriptionAnswers(): DataDependencies {
        val subscriptions = AtomicInteger()
        val settings = object : SettingsRepository by graph.data.settingsRepository {
            override fun observeSettings(): Flow<AppSettings> = flow {
                if (subscriptions.incrementAndGet() > 1) awaitCancellation()
                emitAll(graph.data.settingsRepository.observeSettings())
            }
        }
        return graph.data.copy(settingsRepository = settings)
    }

    private fun assertAppearsAtOnce(text: String, navigate: () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.runOnIdle(navigate)
        Snapshot.sendApplyNotifications()
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        compose.onNodeWithText(text).assertExists()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    @Test fun `a new destination has shared browsing state on its first frames`() {
        val data = onlyFirstSettingsSubscriptionAnswers()
        val navigation = AppBackStack()
        compose.setContent {
            if (show.value) TestScreenHost(navigation) { entry ->
                BrowsingDestinationStateBoundary(data, graph.sources) { Text(if (entry.screen == AppScreen.Home) "home ready" else "viewer ready") }
            }
        }
        compose.waitUntilSettled(10_000) { compose.onAllNodes(hasTextReady("home ready")).fetchSemanticsNodes().isNotEmpty() }
        assertAppearsAtOnce("viewer ready") { navigation.push(AppScreen.Viewer) }
    }

    @Test fun `a Codex is loading rather than missing until it answers, and is kept after returning from the Viewer`() {
        val release = CompletableDeferred<Unit>()
        val subscriptions = AtomicInteger()
        val codices = object : CodexRepository by graph.content {
            override fun observeCodex(codexId: String): Flow<Codex?> = flow {
                release.await()
                if (subscriptions.incrementAndGet() > 1) awaitCancellation()
                emitAll(graph.content.observeCodex(codexId))
            }
        }
        val data = graph.data.copy(codexRepository = codices)
        val navigation = AppBackStack()
        compose.setContent {
            if (show.value) TestScreenHost(navigation) {
                if (it.screen == AppScreen.Viewer) return@TestScreenHost Text("viewer")
                CodexDetailDestinationStateBoundary("kept", CodexSortMode.NEWEST_SAVED, data, graph.sources, graph.features, FeedFabRestoreState()) { state ->
                    Text(if (state.loading) "still loading" else state.codex?.name ?: "codex missing")
                }
            }
        }
        compose.waitUntilSettled(10_000) { compose.onAllNodes(hasTextReady("still loading")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("codex missing").assertDoesNotExist()
        release.complete(Unit)
        compose.waitUntilSettled(10_000) { compose.onAllNodes(hasTextReady("Kept Codex")).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { navigation.push(AppScreen.Viewer) }
        compose.waitForIdle()
        assertAppearsAtOnce("Kept Codex") { navigation.pop() }
    }

    @Test fun `a Codex shows its name while its posts are still being read`() {
        val codices = object : CodexRepository by graph.content {
            override fun observeCodexPosts(codexId: String, sort: CodexSortMode): Flow<List<Post>> = flow { awaitCancellation() }
        }
        val data = graph.data.copy(codexRepository = codices)
        compose.setContent {
            if (show.value) TestScreenHost(AppBackStack()) {
                CodexDetailDestinationStateBoundary("kept", CodexSortMode.NEWEST_SAVED, data, graph.sources, graph.features, FeedFabRestoreState()) { state ->
                    Text("${state.codex?.name} ${state.loading}")
                }
            }
        }
        compose.waitUntilSettled(10_000) { compose.onAllNodes(hasTextReady("Kept Codex true")).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun hasTextReady(text: String) = androidx.compose.ui.test.hasText(text)
}
