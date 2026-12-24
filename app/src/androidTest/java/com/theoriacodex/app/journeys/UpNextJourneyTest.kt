package com.theoriacodex.app.journeys

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.theoriacodex.app.search.searchCardTestTag
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Test

class UpNextJourneyTest : AppJourneyFixture() {
    @Test
    fun theQueueIsReorderedAndARemovalUndoneFromAPostMenu_adr_0260() {
        openRecentSearch(RECENT_SEARCH)
        menu(0, "Add to queue")
        menu(1, "Add to queue")
        menu(2, "Play next")
        queueIs(2, 0, 1)

        menu(1, "Up next")
        click("Move 3 of 3 to front")
        queueIs(1, 2, 0)
        click("Move 1 of 3 to end")
        queueIs(2, 0, 1)
        click("Remove 2 of 3")
        queueIs(2, 1)
        activate(compose.onNodeWithText("Undo"))
        queueIs(2, 0, 1)
        click("Close Up next")

        menu(3, "Up next · 3")
        click("Close Up next")
    }

    @Test
    fun theViewerAndATrailOverItShareTheQueueThroughTheirChip_adr_0260() {
        openRecentSearch(CHIP_SEARCH)
        val queue = container.features.viewerQueue
        posts.getValue(SourceKey.GELBOORU).takeLast(2).forEach(queue::add)
        activate(card(0))
        val opened = id(0).sourcePostId
        chipReads("Up next · 2")
        activate(chip())
        waitFor("Up next is open") { sheetClose().isDisplayed() }
        pressSystemBack()
        waitFor("Back closes only the sheet") { !sheetClose().isDisplayed() && chip().isDisplayed() && selectedPost() == opened }

        activate(compose.onNodeWithTag("viewer-trail-chip-tag:green"))
        waitFor("the trail opens", timeoutMillis = 15_000) { compose.onNodeWithTag("viewer-trail-path").isDisplayed() }
        chipReads("Up next · 2")
        activate(chip())
        click("Remove 1 of 2")
        click("Remove 1 of 1")
        waitFor("the queue is empty") { queue.entries.value.isEmpty() && compose.onNodeWithText("Nothing queued").isDisplayed() }
        activate(compose.onNodeWithText("Undo"))
        waitFor("Undo queues the last post again") { queue.entries.value.size == 1 }
        click("Close Up next")
        chipReads("Up next · 1")

        activate(compose.onNodeWithContentDescription("Back"))
        waitFor("Back returns to the first Viewer") { !compose.onNodeWithTag("viewer-trail-path").isDisplayed() && selectedPost() == opened }
        chipReads("Up next · 1")
        activate(compose.onNodeWithContentDescription("Open post ${posts.getValue(SourceKey.GELBOORU).last().id.sourcePostId}"))
        waitFor("playing the last queued post takes the chip away") {
            queue.entries.value.isEmpty() && !chip().isDisplayed() && compose.onNodeWithTag("viewer-trail-add").isDisplayed()
        }
    }

    private fun chip() = compose.onNodeWithTag("viewer-up-next")

    private fun chipReads(label: String) = waitFor("the chip reads $label") { chip().isDisplayed() && hasText(label).matches(chip().fetchSemanticsNode()) }

    private fun sheetClose() = compose.onNodeWithContentDescription("Close Up next")

    private fun card(index: Int) = compose.onNodeWithTag(searchCardTestTag(id(index))).also { card ->
        waitFor("result $index is displayed") { card.isDisplayed() }
    }

    private fun menu(index: Int, action: String) {
        longPress(card(index))
        activate(compose.onNodeWithText(action))
    }

    private fun click(description: String) = activate(compose.onNodeWithContentDescription(description))

    private fun queueIs(vararg indices: Int) = waitFor("the queue is ${indices.toList()}") {
        container.features.viewerQueue.entries.value.map { it.post.id } == indices.map(::id)
    }

    private fun id(index: Int): PostId = posts.getValue(SourceKey.PIXIV)[index].id

    private companion object {
        const val RECENT_SEARCH = "journey:up-next"
        const val CHIP_SEARCH = "journey:up-next-chip"
    }
}
