package com.theoriacodex.app.library

import com.theoriacodex.data.repository.InMemoryUiRestoreRepository
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarySectionStoreTest {
    @Test fun `a chosen section survives a restart`() = runTest {
        val disk = InMemoryUiRestoreRepository()
        LibrarySectionStore(disk, this).select(LibrarySection.History)
        advanceUntilIdle()

        val restarted = LibrarySectionStore(disk, this)
        restarted.restore()
        assertEquals(LibrarySection.History, restarted.section.value)
    }

    @Test fun `rapid choices persist the last one`() = runTest {
        val disk = InMemoryUiRestoreRepository()
        val store = LibrarySectionStore(disk, this)
        store.select(LibrarySection.Saved)
        store.select(LibrarySection.History)
        advanceUntilIdle()
        assertEquals(LibrarySection.History.name, disk.getLibrarySection())
    }

    @Test fun `unknown stored names keep the default`() = runTest {
        val disk = InMemoryUiRestoreRepository().apply { setLibrarySection("Recents") }
        val store = LibrarySectionStore(disk, this)
        store.restore()
        assertEquals(LibrarySection.Codices, store.section.value)
    }
}
