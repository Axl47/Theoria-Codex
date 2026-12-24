package com.theoriacodex.app.ui

import com.theoriacodex.app.library.LibrarySection

internal fun restoredHomeTab(stored: String?): TopLevelDestination =
    TopLevelDestination.entries.firstOrNull { it.route == stored } ?: TopLevelDestination.Search

internal fun TheoriaShell.goToLibrary(section: LibrarySection) {
    data.librarySections.select(section)
    navigation.goToTab(TopLevelDestination.Library)
}
