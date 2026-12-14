package com.theoriacodex.app.journeys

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

    private fun menu(index: Int, action: String) {
        val card = compose.onNodeWithTag(searchCardTestTag(id(index)))
        waitFor("result $index is displayed") { card.isDisplayed() }
        longPress(card)
        activate(compose.onNodeWithText(action))
    }

    private fun click(description: String) = activate(compose.onNodeWithContentDescription(description))

    private fun queueIs(vararg indices: Int) = waitFor("the queue is ${indices.toList()}") {
        container.features.viewerQueue.entries.value.map { it.post.id } == indices.map(::id)
    }

    private fun id(index: Int): PostId = posts.getValue(SourceKey.PIXIV)[index].id

    private companion object {
        const val RECENT_SEARCH = "journey:up-next"
    }
}
