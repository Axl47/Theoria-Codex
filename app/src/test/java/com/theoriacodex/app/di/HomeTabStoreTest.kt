package com.theoriacodex.app.di

import com.theoriacodex.app.library.LibrarySectionStore
import com.theoriacodex.data.repository.InMemoryUiRestoreRepository
import com.theoriacodex.data.repository.UiRestoreRepository
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeTabStoreTest {
    @Test fun `a tab that cannot be saved is still the last tab and does not end the app`() = runTest {
        val full = object : UiRestoreRepository by InMemoryUiRestoreRepository() {
            override suspend fun setLastTab(route: String) = throw IOException("No space left on device")
        }
        val tabs = HomeTabStore(full, LibrarySectionStore(full))
        tabs.save("library")
        assertEquals("library", tabs.lastTab)
    }
}
