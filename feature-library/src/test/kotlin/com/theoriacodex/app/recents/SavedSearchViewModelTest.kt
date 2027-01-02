package com.theoriacodex.app.recents

import androidx.lifecycle.ViewModelStore
import com.theoriacodex.data.repository.InMemorySavedSearchRepository
import com.theoriacodex.data.repository.RecentSearchEntry
import com.theoriacodex.data.repository.SavedSearchEntry
import com.theoriacodex.data.repository.SavedSearchRepository
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SavedSearchViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val store = ViewModelStore()
    private val repository = InMemorySavedSearchRepository()

    @Before
    fun setUp() { Dispatchers.setMain(dispatcher) }

    @After
    fun tearDown() {
        store.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun `dismissing picker cannot cancel accepted save job and feedback waits for commit`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val gated = object : SavedSearchRepository by repository {
            override suspend fun save(name: String, search: RecentSearchEntry): SavedSearchEntry {
                gate.await()
                return repository.save(name, search)
            }
        }
        val owner = owner(gated)
        val pickerCollector = launch { owner.effects.first() }
        owner.save("Evening", search())
        runCurrent()
        assertTrue(repository.observeSavedSearches().first().isEmpty())
        pickerCollector.cancel()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(search(), repository.observeSavedSearches().first().single().search)
        assertEquals("Search saved.", owner.effects.first())
    }

    @Test
    fun `rename and removal use stable saved search identity`() = runTest {
        val saved = repository.save("Original", search())
        val owner = owner()
        owner.rename(saved.id, "Renamed")
        advanceUntilIdle()
        assertEquals(saved.copy(name = "Renamed"), repository.observeSavedSearches().first().single())
        assertEquals("Saved search renamed.", owner.effects.first())

        owner.remove(saved.id) {}
        advanceUntilIdle()
        assertTrue(repository.observeSavedSearches().first().isEmpty())
    }

    @Test
    fun `undoing a removal puts the saved search back where it was`() = runTest {
        repository.save("First", search())
        val middle = repository.save("Second", search().copy(queryHash = "second", query = search().query.copy(sort = SortMode.POPULAR)))
        repository.save("Third", search().copy(queryHash = "third", query = search().query.withIncludeTermsAsRequired(listOf(SearchTerm("third")))))
        val before = repository.observeSavedSearches().first()
        val owner = owner()
        var restore: (() -> Unit)? = null

        owner.remove(middle.id) { restore = it }
        advanceUntilIdle()
        assertEquals(before - middle, repository.observeSavedSearches().first())

        checkNotNull(restore)()
        advanceUntilIdle()
        assertEquals(before, repository.observeSavedSearches().first())
    }

    @Test
    fun `a saved search that is already gone offers no undo`() = runTest {
        var offered = false
        owner().remove("missing") { offered = true }
        advanceUntilIdle()
        assertFalse(offered)
    }

    @Test
    fun `updating a saved search changes its query, and an unchanged update says nothing (ADR 0218)`() = runTest {
        val edited = repository.save("Edited", search())
        val owner = owner()

        owner.update(edited.id, search().copy(searchedAtEpochMs = 900))
        advanceUntilIdle()
        val night = search().copy(queryHash = "day", query = search().query.withIncludeTermsAsRequired(listOf(SearchTerm("day"))))
        owner.update(edited.id, night)
        advanceUntilIdle()

        assertEquals(edited.copy(search = night), repository.observeSavedSearches().first().single())
        assertEquals("Saved search updated.", owner.effects.first())
    }

    @Test
    fun `an update matching another saved search is refused and changes nothing (ADR 0218)`() = runTest {
        val edited = repository.save("Edited", search())
        val other = repository.save("Other", search().copy(queryHash = "other", query = search().query.copy(sort = SortMode.POPULAR)))
        val owner = owner()

        owner.update(edited.id, other.search)
        advanceUntilIdle()

        assertEquals("“Other” already saves this search.", owner.effects.first())
        assertEquals(search(), repository.observeSavedSearches().first().first { it.id == edited.id }.search)
    }

    @Test
    fun `storage failure reports actionable feedback without publishing a saved search`() = runTest {
        val failing = object : SavedSearchRepository by repository {
            override suspend fun save(name: String, search: RecentSearchEntry): SavedSearchEntry = error("disk unavailable")
        }
        val owner = owner(failing)
        owner.save("Evening", search())
        advanceUntilIdle()

        assertTrue(repository.observeSavedSearches().first().isEmpty())
        assertEquals("Could not update saved searches. Please try again.", owner.effects.first())
    }

    @Test
    fun `saving in place confirms only after the save commits, then the confirmation lapses`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val gated = object : SavedSearchRepository by repository {
            override suspend fun saveUnlessReplayed(name: String, search: RecentSearchEntry): SavedSearchEntry? {
                gate.await()
                return repository.saveUnlessReplayed(name, search)
            }
        }
        val owner = owner(gated)
        owner.saveInPlace("Evening", search())
        runCurrent()
        assertEquals(null, owner.justSavedId.value)

        gate.complete(Unit)
        runCurrent()
        assertEquals(repository.observeSavedSearches().first().single().id, owner.justSavedId.value)
        advanceUntilIdle()
        assertEquals(null, owner.justSavedId.value)
    }

    @Test
    fun `a failed save in place reports the failure and never confirms`() = runTest {
        val full = object : SavedSearchRepository by repository {
            override suspend fun saveUnlessReplayed(name: String, search: RecentSearchEntry): SavedSearchEntry? =
                throw IllegalArgumentException("You can pin up to 200 searches. Remove one before adding another.")
        }
        val owner = owner(full)
        owner.saveInPlace("Evening", search())
        runCurrent()

        assertEquals(null, owner.justSavedId.value)
        assertEquals("You can pin up to 200 searches. Remove one before adding another.", owner.effects.first())
    }

    @Test
    fun `saving in place leaves an already saved search and its name alone`() = runTest {
        val pin = repository.save("Chosen name", search())
        val owner = owner()
        owner.saveInPlace("night -comic", search().copy(queryHash = "hashed-again", searchedAtEpochMs = 200))
        advanceUntilIdle()

        assertEquals(listOf(pin), repository.observeSavedSearches().first())
        assertEquals(null, owner.justSavedId.value)
    }

    private fun owner(source: SavedSearchRepository = repository) = SavedSearchViewModel(source).also {
        store.put("saved-searches", it)
    }

    private fun search() = RecentSearchEntry(
        query = Query(
            mode = QueryMode.Source(SourceKey.PIXIV),
            includeTags = listOf("night"),
            excludeTags = listOf("comic"),
            sort = SortMode.NEWEST,
            dateRange = null,
        ),
        queryHash = "exact-search",
        searchedAtEpochMs = 100,
    )
}
