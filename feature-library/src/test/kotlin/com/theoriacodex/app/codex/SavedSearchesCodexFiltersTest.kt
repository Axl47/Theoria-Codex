package com.theoriacodex.app.codex

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.app.ui.undo.LocalUndoSlot
import com.theoriacodex.app.ui.undo.UndoSlot
import com.theoriacodex.data.repository.FeedFabRestoreState
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class SavedSearchesCodexFiltersTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `include exclude all and named search management retain stable pin identities`() {
        val entries = mutableStateOf(listOf(entry("a", "First"), entry("b", "Second")))
        val state = mutableStateOf(FeedFabRestoreState())
        var renamed: Pair<String, String>? = null
        var removed: String? = null
        compose.setContent { MaterialTheme { Column {
            SavedSearchesCodexFilters(entries.value, state.value, { state.value = it },
                SavedSearchActions({ id, name -> renamed = id to name }, { id, _ -> removed = id }, {}))
        } } }
        compose.onNodeWithContentDescription("Include First").assertIsOn().performClick()
        compose.onNodeWithContentDescription("Include First").assertIsOff()
        compose.onNodeWithContentDescription("Include Second").assertIsOn()
        compose.onNodeWithText("Exclude all").performClick()
        compose.runOnIdle { assertEquals(setOf("a", "b"), state.value.excludedSavedSearches.toSet()) }
        compose.onNodeWithText("Include all").performClick()
        compose.onNodeWithContentDescription("Include Second").assertIsOn()
        compose.onNodeWithText("Find saved search").performTextReplacement("Second")
        compose.onNodeWithContentDescription("Include First").assertDoesNotExist()
        compose.onNodeWithContentDescription("Rename Second").performClick()
        compose.onNodeWithText("Name").performTextReplacement("Renamed")
        compose.onNodeWithText("Save").performClick()
        compose.runOnIdle { assertEquals("b" to "Renamed", renamed) }
        compose.onNodeWithContentDescription("Remove Second").performClick()
        compose.runOnIdle { assertEquals("b", removed) }
    }

    @Test fun `removing a saved search offers Undo by name, and Undo puts it back`() {
        val undo = UndoSlot()
        var removed: String? = null
        var restores = 0
        compose.setContent { CompositionLocalProvider(LocalUndoSlot provides undo) { MaterialTheme { Column {
            SavedSearchesCodexFilters(listOf(entry("a", "First"), entry("b", "Second")), FeedFabRestoreState(), {},
                SavedSearchActions({ _, _ -> }, { id, onRemoved -> removed = id; onRemoved { restores++ } }, {}))
        } } } }
        compose.onNodeWithContentDescription("Remove Second").performClick()
        compose.runOnIdle { assertEquals("b", removed) }
        compose.onNodeWithText("Removed Second").assertExists()
        compose.onNodeWithText("Undo").performClick()
        compose.waitUntilSettled { restores == 1 }
        compose.onNodeWithText("Removed Second").assertDoesNotExist()
    }

    @Test fun `the rename dialog's Edit search hands over that saved search and keeps a name typed first (ADR 0218)`() {
        val entries = listOf(entry("a", "First"), entry("b", "Second"))
        val renamed = mutableListOf<Pair<String, String>>()
        val edited = mutableListOf<SavedSearchEntry>()
        compose.setContent { MaterialTheme { Column {
            SavedSearchesCodexFilters(entries, FeedFabRestoreState(), {}, SavedSearchActions({ id, name -> renamed += id to name }, { _, _ -> }, { edited += it }))
        } } }
        compose.onNodeWithContentDescription("Rename Second").performClick()
        compose.onNodeWithText("Edit search").performClick()
        compose.onNodeWithText("Edit search").assertDoesNotExist()
        compose.onNodeWithContentDescription("Rename First").performClick()
        compose.onNodeWithText("Name").performTextReplacement("Evening")
        compose.onNodeWithText("Edit search").performClick()
        compose.runOnIdle {
            assertEquals(listOf(entries[1], entries[0]), edited)
            assertEquals(listOf("a" to "Evening"), renamed)
        }
    }

    private fun entry(id: String, name: String) = SavedSearchEntry(id, name, RecentSearchEntry(
        Query(QueryMode.Unified, listOf("tag"), emptyList(), SortMode.NEWEST, null), id, 1,
    ), 1)
}
