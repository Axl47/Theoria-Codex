package com.theoriacodex.app.codex

import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Test

class CodexDragSelectRangeTest {
    private val ids = (0 until 6).map { PostId(SourceKey.GELBOORU, "post$it") }

    @Test fun `painting selects or clears the range from the first post and keeps other selections`() {
        val selection = CodexEditSelection(active = true, selectedPostIds = setOf(ids[5]))
        assertEquals(setOf(ids[1], ids[2], ids[3], ids[5]), selection.painted(setOf(ids[5]), ids, 1, 3, selecting = true).selectedPostIds)
        assertEquals(setOf(ids[0], ids[1], ids[5]), selection.painted(setOf(ids[5]), ids, 1, 0, selecting = true).selectedPostIds)
        val all = ids.toSet()
        assertEquals(setOf(ids[0], ids[4], ids[5]), selection.painted(all, ids, 3, 1, selecting = false).selectedPostIds)
    }
}
