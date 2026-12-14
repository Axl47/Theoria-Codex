package com.theoriacodex.app.search

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.theoriacodex.app.search.state.SearchSourceScope
import com.theoriacodex.app.source.displayName
import com.theoriacodex.app.ui.LocalNetworkOnline
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.orchestration.SourceRunState
import com.theoriacodex.domain.orchestration.SourceRunStatus
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SearchSourceFailureSheetTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val retried = mutableListOf<SourceKey>()
    private var accountsOpened = 0
    private val online = MutableStateFlow(true)
    private val opener = "Search source: Unified, 3 sources, 1 of 3 succeeded"

    @Test
    fun eachFailedSourceOffersItsOwnRecovery() {
        show()
        composeRule.onNodeWithContentDescription(opener).performClick()
        composeRule.onNodeWithText("${SourceKey.GELBOORU.displayName()} timed out").assertExists()
        composeRule.onNodeWithContentDescription("Source accounts: ${SourceKey.PIXIV.displayName()}").assertExists()
        composeRule.onNodeWithContentDescription("Retry: ${SourceKey.GELBOORU.displayName()}").performClick()
        composeRule.onNodeWithText("Sources").assertDoesNotExist()

        composeRule.onNodeWithContentDescription(opener).performClick()
        composeRule.onNodeWithContentDescription("Source accounts: ${SourceKey.PIXIV.displayName()}").performClick()
        composeRule.runOnIdle {
            assertEquals(listOf(SourceKey.GELBOORU), retried)
            assertEquals(1, accountsOpened)
        }
    }

    @Test
    fun anOfflineFailureWaitsForTheConnectionInsteadOfOfferingRetry() {
        online.value = false
        show()
        composeRule.onNodeWithContentDescription(opener).performClick()
        composeRule.onNodeWithText("Offline, retries when you reconnect").assertExists()
        composeRule.onNodeWithContentDescription("Retry: ${SourceKey.GELBOORU.displayName()}").assertDoesNotExist()
    }

    private fun show() {
        val sources = listOf(SourceKey.PIXIV, SourceKey.GELBOORU, SourceKey.AIBOORU)
        val failures = listOf(
            SourceRunStatus(SourceKey.PIXIV, SourceRunState.FAILED, failureReason = SourceFailureReason.AUTH_EXPIRED),
            SourceRunStatus(SourceKey.GELBOORU, SourceRunState.FAILED, failureReason = SourceFailureReason.TIMED_OUT),
        )
        composeRule.setContent {
            CompositionLocalProvider(LocalNetworkOnline provides online) {
                MaterialTheme {
                    SearchSourcePicker(
                        draftSourceScope = SearchSourceScope.GlobalUnified,
                        sources = sources,
                        unifiedSources = sources.toSet(),
                        onModeSelected = {},
                        onSourcesSelected = {},
                        onTemporarySourceToggled = {},
                        outcome = SearchSourceOutcome(succeeded = 1, failures = failures),
                        recovery = SearchSourceRecovery(
                            retryEnabled = true,
                            onRetrySource = { retried += it },
                            onOpenAccounts = { accountsOpened++ },
                        ),
                    )
                }
            }
        }
    }
}
