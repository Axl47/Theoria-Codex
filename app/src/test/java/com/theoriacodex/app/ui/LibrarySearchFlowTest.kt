package com.theoriacodex.app.ui

import com.theoriacodex.app.codex.LibraryRead
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.CodexRepository
import com.theoriacodex.data.repository.DEFAULT_MAIN_PROFILE_ID
import com.theoriacodex.data.repository.InMemoryCodexRepository
import com.theoriacodex.data.repository.LibraryPost
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.LibraryScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LibrarySearchFlowTest {
    @Test fun `the Library holds one profile's saved and liked posts and follows new Codices (ADR 0244)`() = runTest {
        val repository = InMemoryCodexRepository()
        val other = "second"
        val art = testPost(sourcePostId = "1")
        val liked = testPost(source = SourceKey.IWARA, sourcePostId = "2")
        val foreign = testPost(sourcePostId = "3")
        val later = testPost(source = requireNotNull(SourceKey.parse("custom_example_org")), sourcePostId = "4")
        repository.ensureCodex("art", "Art")
        repository.addItem("art", art)
        repository.ensureCodex(ProfileLibraryIds.likes(DEFAULT_MAIN_PROFILE_ID), "Likes")
        repository.addItem(ProfileLibraryIds.likes(DEFAULT_MAIN_PROFILE_ID), liked)
        repository.ensureCodex(ProfileLibraryIds.codex(other, "x"), "Other")
        repository.addItem(ProfileLibraryIds.codex(other, "x"), foreign)

        val seen = mutableListOf<Set<PostId>>()
        val collecting = launch(UnconfinedTestDispatcher(testScheduler)) {
            libraryFlow(repository, DEFAULT_MAIN_PROFILE_ID).collect { read -> seen += read.ids() }
        }
        assertEquals(setOf(art.id, liked.id), seen.last())

        repository.ensureCodex("new", "New")
        repository.addItem("new", later)
        assertEquals(setOf(art.id, liked.id, later.id), seen.last())
        assertEquals(setOf(foreign.id), libraryFlow(repository, other).first().ids())
        collecting.cancel()
    }

    @Test fun `a Library that could not be read says so and appears once a retry reads it (ADR 0296)`() = runTest {
        val saved = InMemoryCodexRepository()
        val art = testPost(sourcePostId = "1")
        saved.ensureCodex("art", "Art")
        saved.addItem("art", art)
        var failing = true
        val repository = object : CodexRepository by saved {
            override fun observeLibrary(scope: LibraryScope): Flow<List<LibraryPost>> = flow {
                check(!failing) { "disk" }
                emitAll(saved.observeLibrary(scope))
            }
        }

        val seen = mutableListOf<LibraryRead<List<LibraryPost>>>()
        val collecting = launch(UnconfinedTestDispatcher(testScheduler)) { libraryFlow(repository, DEFAULT_MAIN_PROFILE_ID).collect { seen += it } }
        assertEquals(listOf(LibraryRead.Failed), seen)

        failing = false
        advanceTimeBy(1_001)
        assertEquals(setOf(art.id), seen.last().ids())
        collecting.cancel()
    }

    private fun LibraryRead<List<LibraryPost>>.ids(): Set<PostId> = (this as LibraryRead.Ready).value.map { it.post.id }.toSet()
}
