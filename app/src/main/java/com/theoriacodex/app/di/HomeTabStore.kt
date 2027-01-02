package com.theoriacodex.app.di

import com.theoriacodex.app.library.LibrarySectionStore
import com.theoriacodex.data.repository.UiRestoreRepository
import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics

class HomeTabStore(private val store: UiRestoreRepository, private val librarySections: LibrarySectionStore) {
    @Volatile var lastTab: String? = null
        private set

    suspend fun restore() {
        librarySections.restore()
        lastTab = store.getLastTab()
    }

    suspend fun save(route: String) {
        lastTab = route
        runCatchingPreservingCancellation { store.setLastTab(route) }
            .onFailure { Diagnostics.report("navigation", "The open tab could not be saved", it) }
    }
}
