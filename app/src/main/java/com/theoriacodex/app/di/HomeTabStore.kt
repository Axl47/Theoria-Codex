package com.theoriacodex.app.di

import com.theoriacodex.app.library.LibrarySection
import com.theoriacodex.app.library.LibrarySectionStore
import com.theoriacodex.data.repository.UiRestoreRepository

internal val legacyTabSections = mapOf("recents" to LibrarySection.History, "codex" to LibrarySection.Codices, "settings" to null)

class HomeTabStore(private val store: UiRestoreRepository, private val librarySections: LibrarySectionStore) {
    @Volatile var lastTab: String? = null
        private set

    suspend fun restore() {
        val stored = store.getLastTab()
        librarySections.restore(legacyTabSections[stored])
        lastTab = stored
    }

    suspend fun save(route: String) {
        lastTab = route
        store.setLastTab(route)
    }
}
