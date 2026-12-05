package com.theoriacodex.app.ui

import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.LibraryPost
import com.theoriacodex.data.repository.RecommendationProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

class LibrarySearchViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val profiles = listOf(RecommendationProfile("main", "Main"), RecommendationProfile("second", "Second"))
    private val settings = MutableStateFlow(AppSettings(recommendationProfiles = profiles, activeProfileId = "second"))
    private val sorts = MutableStateFlow(CodexSortMode.NEWEST_SAVED)
    private val older = testPost(sourcePostId = "older")
    private val newer = testPost(sourcePostId = "newer")
    private val rows = MutableStateFlow(listOf(LibraryPost(older, 1, 1), LibraryPost(newer, 2, 2)))
    private val known = MutableStateFlow<(List<Post>) -> Map<PostId, Long>> { emptyMap() }
    private val synchronized = mutableListOf<List<Post>>()

    @Before fun setUp() = Dispatchers.setMain(dispatcher)

    @After fun tearDown() = Dispatchers.resetMain()

    private fun library() = LibrarySearchViewModel("second", settings, sorts, rows, known, { posts, _ -> synchronized += posts }, dispatcher)

    @Test fun `Library search state stays current with no screen collecting, so a returning screen starts from it (ADR 0243)`() {
        val library = library()
        assertEquals(LibraryAccess(open = true, resolveDurations = settings.value.contentFilters.resolveUnknownAnimatedDurations), library.access.value)
        assertEquals(listOf(newer, older), library.posts.value)

        val saved = testPost(sourcePostId = "saved")
        rows.value += LibraryPost(saved, 3, 3)
        assertEquals(listOf(saved, newer, older), library.posts.value)
        assertEquals(listOf(saved, newer, older), synchronized.last())
        sorts.value = CodexSortMode.OLDEST_SAVED
        assertEquals(CodexSortMode.OLDEST_SAVED, library.sortMode.value)
        assertEquals(listOf(older, newer, saved), library.posts.value)
    }

    @Test fun `durations that settle while the Viewer covers Library reorder Length, and an unchanged set does not re-sort (ADR 0243)`() {
        sorts.value = CodexSortMode.LONGEST
        val library = library()
        val unsorted = library.posts.value
        known.value = { mapOf(older.id to 20_000L, newer.id to 10_000L) }
        val sorted = library.posts.value
        assertEquals(listOf(older, newer), sorted)
        known.value = { mapOf(older.id to 20_000L, newer.id to 10_000L) }
        assertSame(sorted, library.posts.value)
        assertEquals(listOf(newer, older), unsorted)
    }

    @Test fun `Library search waits for stored settings and leaves when another profile becomes active (ADR 0243)`() {
        val pending = MutableStateFlow<AppSettings?>(null)
        val library = LibrarySearchViewModel("second", pending.filterNotNull(), sorts, rows, known, { _, _ -> }, dispatcher)
        assertNull(library.access.value)
        pending.value = AppSettings(recommendationProfiles = profiles, activeProfileId = "second")
        assertEquals(true, library.access.value?.open)
        pending.value = AppSettings(recommendationProfiles = profiles, activeProfileId = "main")
        assertEquals(false, library.access.value?.open)
    }
}
