package com.theoriacodex.app.codex

import com.theoriacodex.app.codex.transfer.CodexImportResult
import com.theoriacodex.app.codex.transfer.feedbackMessage
import org.junit.Assert.assertEquals
import org.junit.Test

class PostCountTest {
    @Test fun `one post is singular`() {
        assertEquals(listOf("0 posts", "1 post", "2 posts"), listOf(0, 1, 2).map(::postCount))
    }

    @Test fun `importing one post says so`() {
        assertEquals("Imported 1 post", CodexImportResult.Success("a", imported = 1, skipped = 0).feedbackMessage())
    }
}
