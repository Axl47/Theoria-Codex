package com.theoriacodex.app.ui.routes

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.appshell.AppShellViewModel
import com.theoriacodex.app.appshell.ViewerSessionRetentionViewModel
import com.theoriacodex.app.fixtures.JourneyAppContainer
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.ui.TheoriaAppContent
import com.theoriacodex.app.ui.TopLevelDestination
import com.theoriacodex.app.update.RemoteUpdate
import com.theoriacodex.app.update.UpdateFeedClient
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class EntryWithoutUpdaterTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temporary = TemporaryFolder()

    @Test fun `the app opens on its saved tab and takes a link while the update check never answers (ADR 0236)`() {
        val feed = SilentFeed()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val show = mutableStateOf(true)
        var owners: ViewModelStoreOwner? = null
        var shellOwner: AppShellViewModel? = null
        var linkHandedOff = false
        val graph = runBlocking(Dispatchers.IO) {
            JourneyAppContainer(ApplicationProvider.getApplicationContext(), temporary.newFolder(), emptyMap(), scope, feed = feed, updaterEnabled = true)
                .also { it.data.uiRestoreRepository.setLastTab(TopLevelDestination.Library.route) }
                .also { it.awaitReady() }
        }
        try {
            compose.setContent {
                val owner = LocalViewModelStoreOwner.current
                SideEffect { owners = owner }
                if (show.value) {
                    val appShell = viewModel<AppShellViewModel>()
                    SideEffect { shellOwner = appShell }
                    TheoriaAppContent(
                        graph, viewModel<ViewerSessionRetentionViewModel>(), appShell,
                        incomingUri = Uri.parse("https://example.test/post/1"),
                        onIncomingUriConsumed = { linkHandedOff = true },
                    )
                }
            }
            compose.waitUntilSettled(15_000) {
                feed.calls.get() > 0 && compose.onAllNodesWithContentDescription("Library").fetchSemanticsNodes().isNotEmpty()
            }
            assertFalse("the update check finished", feed.cancelled.get())
            compose.onNodeWithContentDescription("Library").assertIsSelected()
            assertTrue(linkHandedOff)
            compose.waitUntilSettled(5_000) { shellOwner?.state?.value?.pendingIncomingUri == null }
            assertNull(shellOwner?.state?.value?.startup?.choice)
            assertEquals(TopLevelDestination.Library.route, runBlocking { graph.data.uiRestoreRepository.getLastTab() })
            assertFalse("the update check finished", feed.cancelled.get())
        } finally {
            compose.runOnIdle { show.value = false; owners?.viewModelStore?.clear() }
            runBlocking(Dispatchers.IO) { graph.shutdown() }
            scope.cancel()
        }
    }

    private class SilentFeed : UpdateFeedClient {
        val calls = AtomicInteger()
        val cancelled = AtomicBoolean()
        override suspend fun latestMainPrerelease(): Result<RemoteUpdate?> {
            calls.incrementAndGet()
            try {
                awaitCancellation()
            } finally {
                cancelled.set(true)
            }
        }
        override suspend fun mainPrereleaseHistory(limit: Int): Result<List<RemoteUpdate>> = Result.success(emptyList())
    }
}
