package com.theoriacodex.app.viewer

import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ViewerReturnOwnerTest {
    private val post = PostId(SourceKey.GELBOORU, "owner")
    private val transition = ViewerReturnTransition()

    private fun opened(entryId: String) {
        transition.openedFrom("grid", post = post)
        transition.adopt(entryId)
    }

    @Test fun `a return belongs to the entry that began it (ADR 0220)`() {
        opened("first")
        opened("second")
        transition.begin(post, "second")

        assertNotNull(transition.requestFor("second"))
        assertNull(transition.requestFor("first"))

        transition.release("second")
        assertNull(transition.requestFor("second"))
        assertNull(transition.returningEntryId)
    }

    @Test fun `a reader without an entry id sees any return (ADR 0220)`() {
        opened("first")
        assertNull(transition.requestFor(null))
        transition.begin(post, "first")

        assertEquals(transition.request, transition.requestFor(null))
        assertNotNull(transition.requestFor(null))
    }

    @Test fun `a second entry returning to the same card becomes the owner (ADR 0220)`() {
        opened("first")
        opened("second")
        transition.begin(post, "second")
        val firstReturn = transition.request
        transition.begin(post, "first")

        assertEquals("both Viewers return to the same card", firstReturn, transition.request)
        assertNotNull(transition.requestFor("first"))
        assertNull(transition.requestFor("second"))
    }
}
