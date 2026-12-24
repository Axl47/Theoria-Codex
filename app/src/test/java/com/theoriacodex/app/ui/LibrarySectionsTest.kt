package com.theoriacodex.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LibrarySectionsTest {
    @Test fun `a saved tab restores and an unknown one opens Search`() {
        assertEquals(TopLevelDestination.Search, restoredHomeTab("search"))
        assertEquals(TopLevelDestination.ForYou, restoredHomeTab("for_you"))
        assertEquals(TopLevelDestination.Library, restoredHomeTab("library"))
        assertEquals(TopLevelDestination.Series, restoredHomeTab("series"))
        assertEquals(TopLevelDestination.Search, restoredHomeTab("downloads"))
        assertEquals(TopLevelDestination.Search, restoredHomeTab(null))
    }
}
