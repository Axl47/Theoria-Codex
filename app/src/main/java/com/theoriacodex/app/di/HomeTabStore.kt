package com.theoriacodex.app.di

import com.theoriacodex.app.library.LibrarySectionStore
import com.theoriacodex.data.repository.UiRestoreRepository

class HomeTabStore(private val store: UiRestoreRepository, private val librarySections: LibrarySectionStore) {
    @Volatile var lastTab: String? = null
        private set

    suspend fun restore() {
        librarySections.restore()
        lastTab = store.getLastTab()
    }

    suspend fun save(route: String) {
        lastTab = route
        store.setLastTab(route)
    }
}
