package com.theoriacodex.app.journeys

import android.app.UiAutomation
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.domain.model.SourceKey
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Test

class FeedErrorAnnouncementJourneyTest : AppJourneyFixture() {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val changes = CopyOnWriteArrayList<ContentChange>()

    @Test
    fun aSearchErrorReachesAccessibilityAsALiveRegionChange() {
        openRecentSearch(RECENT_SEARCH)
        awaitFirstCard()
        assertAnnounced("Could not load results") {
            activate(compose.onNodeWithContentDescription("Search source: Pixiv"))
            activate(compose.onNodeWithContentDescription("Gelbooru"))
        }
    }

    @Test
    fun aForYouErrorReachesAccessibilityAsALiveRegionChange() {
        launch()
        assertAnnounced("Couldn't load posts") { tab("For You") }
    }

    @Test
    fun aCreatorErrorReachesAccessibilityAsALiveRegionChange() {
        openRecentSearch(RECENT_SEARCH)
        longPress(awaitFirstCard())
        assertAnnounced("Fixture source unavailable") { activate(compose.onNodeWithContentDescription("Open Journey artist's profile")) }
    }

    private fun awaitFirstCard() = compose.onNodeWithTag(searchCardTestTag(posts.getValue(SourceKey.PIXIV).first().id))
        .also { card -> waitFor("the first search card is displayed") { card.isDisplayed() } }

    private fun assertAnnounced(message: String, showError: () -> Unit) {
        val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val accessibility = instrumentation.targetContext.getSystemService(AccessibilityManager::class.java)
        waitFor("accessibility is on") { accessibility.isEnabled }
        sendAccessibilityEvents(true)
        automation.setOnAccessibilityEventListener { event ->
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                event.source?.let { changes += ContentChange(it.liveRegion, it.allText()) }
            }
        }
        container.registry.failingSources = posts.keys
        try {
            showError()
            waitFor("a live region change says \"$message\"", diagnostics = { changes.joinToString("\n") }) {
                changes.any { it.liveRegion == View.ACCESSIBILITY_LIVE_REGION_POLITE && message in it.text }
            }
        } finally {
            automation.setOnAccessibilityEventListener(null)
            sendAccessibilityEvents(false)
        }
    }

    private fun sendAccessibilityEvents(send: Boolean) {
        val roots = compose.onAllNodes(isRoot()).fetchSemanticsNodes().mapNotNull { it.root }
        compose.runOnUiThread { roots.forEach { it.forceAccessibilityForTesting(send) } }
    }

    private fun AccessibilityNodeInfo.allText(): String =
        (listOf(text, contentDescription) + (0 until childCount).map { getChild(it)?.allText() }).filterNot { it.isNullOrBlank() }.joinToString(" ")

    private data class ContentChange(val liveRegion: Int, val text: String)

    private companion object {
        const val RECENT_SEARCH = "journey:feed-error"
    }
}
