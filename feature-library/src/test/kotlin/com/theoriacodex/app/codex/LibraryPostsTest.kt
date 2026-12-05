package com.theoriacodex.app.codex

import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.LibraryPost
import com.theoriacodex.domain.model.SourceKey
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryPostsTest {
    private val rows = listOf(
        row(SourceKey.PIXIV, "1", first = 10, last = 50),
        row(SourceKey.DANBOORU, "2", first = 20, last = 30),
        row(SourceKey.IWARA, "3", first = 5, last = 40),
        row(SourceKey.PIXIV, "4", first = 20, last = 30),
        row(SourceKey.DANBOORU, "1", first = 20, last = 30),
    )

    @Test fun `newest first uses each post's latest save and oldest first its earliest (ADR 0244)`() {
        assertEquals(listOf("PIXIV:1", "IWARA:3", "PIXIV:4", "DANBOORU:1", "DANBOORU:2"), ids(CodexSortMode.NEWEST_SAVED))
        assertEquals(listOf("IWARA:3", "PIXIV:1", "PIXIV:4", "DANBOORU:1", "DANBOORU:2"), ids(CodexSortMode.OLDEST_SAVED))
    }

    @Test fun `by source groups sources then newest save inside each`() {
        assertEquals(listOf("PIXIV:1", "PIXIV:4", "DANBOORU:1", "DANBOORU:2", "IWARA:3"), ids(CodexSortMode.BY_SOURCE))
    }

    @Test fun `refining sorts start from newest saved`() {
        assertEquals(ids(CodexSortMode.NEWEST_SAVED), ids(CodexSortMode.MOST_PAGES))
    }

    private fun ids(sort: CodexSortMode) = libraryPosts(rows, sort).map { "${it.id.source}:${it.id.sourcePostId}" }

    private fun row(source: SourceKey, id: String, first: Long, last: Long) =
        LibraryPost(testPost(source = source, sourcePostId = id), first, last)
}
