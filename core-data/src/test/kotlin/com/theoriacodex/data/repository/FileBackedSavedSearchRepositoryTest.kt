package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.FileStoreRecoveryRegistry
import com.theoriacodex.data.storage.SavedSearchSnapshot
import com.theoriacodex.data.storage.SavedSearchSnapshotSerializer
import com.theoriacodex.data.storage.UnsupportedStoreSchemaException
import com.theoriacodex.data.storage.assertStoredFormat
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SearchTermGroup
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

internal class FileBackedSavedSearchRepositoryTest : FileBackedRepositoryTestFixture() {
    @Test
    fun `pin and rename survive restart with exact grouped Multi-Search execution`() = runTest {
        val directory = tempDir("pinned-search-replay")
        val repository = FileBackedSavedSearchRepository(directory, now = { 300 })
        val multi = execution().copy(query = execution().query.withIncludeTermGroups(listOf(
            SearchTermGroup(listOf(SearchTerm("cat"), SearchTerm("dog"))),
            SearchTermGroup.single(SearchTerm("night")),
        )))
        val multiPin = repository.save("  Evening search  ", multi)
        repository.rename(multiPin.id, "Cats or dogs at night")

        val restored = FileBackedSavedSearchRepository(directory).observeSavedSearches().first()

        assertEquals(listOf(SavedSearchEntry(multiPin.id, "Cats or dogs at night", multi, 300)), restored)
    }

    @Test
    fun `saving a search that replays as a pin renames that pin and keeps its stored search (ADR 0218)`() = runTest {
        val repository = FileBackedSavedSearchRepository(tempDir("pin-identity"))
        val first = repository.save("First", execution())
        val renamed = repository.save("Second", execution().copy(queryHash = "rehashed", sources = execution().sources.reversed()))

        assertEquals(first.copy(name = "Second"), renamed)
        assertEquals(listOf(renamed), repository.observeSavedSearches().first())
    }

    @Test
    fun `a removed search comes back in its place, and not beside one that already replays it`() = runTest {
        val repository = FileBackedSavedSearchRepository(tempDir("pin-restore"))
        val saved = listOf("a", "b", "c").map { SavedSearchEntry(it, it, execution().copy(query = execution().query.withIncludeTermGroups(listOf(SearchTermGroup.single(SearchTerm(it))))), 100) }
        repository.replaceAll(saved)
        repository.remove("b")

        repository.restore(saved[1], position = 1)
        repository.restore(saved[1], position = 0)

        assertEquals(saved, repository.observeSavedSearches().first())
    }

    @Test
    fun `duplicate pins stored before the single rule stay as they are, and a save renames the first (ADR 0218)`() = runTest {
        val directory = tempDir("pin-duplicates")
        val older = SavedSearchEntry("older", "Older", execution().copy(queryHash = "older"), 100)
        val newer = SavedSearchEntry("newer", "Newer", execution().copy(sources = execution().sources.reversed()), 200)
        FileBackedSavedSearchRepository(directory).replaceAll(listOf(newer, older))
        val repository = FileBackedSavedSearchRepository(directory)

        repository.save("Renamed", older.search)

        assertEquals(listOf(newer.copy(name = "Renamed"), older), repository.observeSavedSearches().first())
    }

    @Test
    fun `a search that replays like a pin already committed is not pinned again, whatever the caller last saw (ADR 0249)`() = runTest {
        val repository = FileBackedSavedSearchRepository(tempDir("pin-replayed"))
        val unified = execution().copy(kind = RecentSearchKind.UNIFIED, sources = emptyList())
        val recorded = unified.copy(queryHash = "recorded", sources = listOf(SourceKey.PIXIV, SourceKey.GELBOORU))
        val pinned = repository.save("From Search", recorded)

        assertNull(repository.saveUnlessReplayed("From a trail", unified))
        assertEquals(listOf(pinned), repository.observeSavedSearches().first())

        val other = unified.copy(query = unified.query.withIncludeTermGroups(listOf(SearchTermGroup.single(SearchTerm("other")))))
        assertEquals("From a trail", repository.saveUnlessReplayed("From a trail", other)?.name)
        assertEquals(2, repository.observeSavedSearches().first().size)
    }

    @Test
    fun `bounded library never silently evicts pins and invalid replacement leaves it intact`() = runTest {
        val directory = tempDir("pin-bound")
        val repository = FileBackedSavedSearchRepository(directory)
        val entries = List(MAX_SAVED_SEARCHES) { index ->
            SavedSearchEntry("id-$index", "Search $index", distinctSearch(index), 1)
        }
        repository.replaceAll(entries)

        assertTrue(runCatching { repository.save("Overflow", execution()) }.isFailure)
        assertTrue(runCatching { repository.replaceAll(listOf(entries.first().copy(name = " "))) }.isFailure)
        assertEquals(entries, repository.observeSavedSearches().first())
        assertEquals(entries, FileBackedSavedSearchRepository(directory).observeSavedSearches().first())
    }

    @Test
    fun `backup merge is idempotent preserves other pins and atomically rejects overflow`() = runTest {
        val repository = FileBackedSavedSearchRepository(tempDir("pin-backup"))
        val original = repository.save("Existing", execution())
        val imported = SavedSearchEntry("import-operation:pin", "Imported", execution().copy(queryHash = "imported"), 2)
        repository.merge(listOf(imported))
        repository.merge(listOf(imported.copy(name = "Imported renamed")))
        assertEquals(listOf("Imported renamed", "Existing"), repository.observeSavedSearches().first().map { it.name })
        assertTrue(repository.observeSavedSearches().first().any { it.id == original.id })

        val oversized = List(MAX_SAVED_SEARCHES) { index -> imported.copy(id = "next-import:$index") }
        assertTrue(runCatching { repository.merge(oversized) }.isFailure)
        assertEquals(2, repository.observeSavedSearches().first().size)
    }

    @Test
    fun `an incoming ordinary search replaces the local one with its ID (ADR 0020, 0025)`() = runTest {
        val repository = FileBackedSavedSearchRepository(tempDir("pin-backup-replace"))
        val local = repository.save("Mine", execution())

        val older = local.copy(name = "From the backup", search = execution().copy(queryHash = "imported"), savedAtEpochMs = local.savedAtEpochMs - 1)

        repository.merge(listOf(older))

        assertEquals(listOf("From the backup" to "imported"), repository.observeSavedSearches().first().map { it.name to it.search.queryHash })
    }

    @Test
    fun `a backup's For You pin is imported as source searches (ADR 0020)`() = runTest {
        val repository = FileBackedSavedSearchRepository(tempDir("pin-backup-for-you"), sourceName = { it.id.lowercase() })

        repository.merge(goldenPins())

        assertEquals(goldenPins().withForYouSearchesConverted { it.id.lowercase() }, repository.observeSavedSearches().first())
        assertTrue(repository.observeSavedSearches().first().none { it.search.isRetiredForYouSearch })
    }

    @Test
    fun `a backup's For You pin never replaces the local search with its ID (ADR 0020)`() = runTest {
        val repository = FileBackedSavedSearchRepository(tempDir("pin-backup-for-you-id"), sourceName = { it.id.lowercase() })
        val forYouPin = goldenPins().first { it.search.isRetiredForYouSearch }
        val local = SavedSearchEntry(forYouPin.id, "Mine", execution(), 1)
        repository.replaceAll(listOf(local))

        repository.merge(goldenPins())

        assertEquals(local, repository.observeSavedSearches().first().single { it.id == local.id })
    }

    @Test
    fun `failed file write never publishes a pin or replaces the last durable library`() = runTest {
        val directory = tempDir("pin-write-failure")
        val repository = FileBackedSavedSearchRepository(directory)
        val first = repository.save("First", execution())
        val storage = directory.resolve("pinned_searches.json")
        val previousBytes = storage.readBytes()
        assertTrue(storage.delete())
        assertTrue(storage.mkdir())
        storage.resolve("block-replacement").writeText("occupied")

        assertTrue(runCatching { repository.rename(first.id, "Must not publish") }.isFailure)
        assertEquals(listOf(first), repository.observeSavedSearches().first())
        storage.deleteRecursively()
        storage.writeBytes(previousBytes)
        assertEquals(listOf(first), FileBackedSavedSearchRepository(directory).observeSavedSearches().first())
    }

    @Test
    fun `semantic corruption is quarantined before recovering an empty library (ADR 0038)`() = runTest {
        val directory = tempDir("pin-corruption")
        val storage = directory.resolve("pinned_searches.json")
        storage.writeText(goldenPinnedSearchesFile().replace("\"pin-multi\"", "\"pin-fyp\""))
        val original = storage.readBytes()
        val recovery = FileStoreRecoveryRegistry()

        val repository = FileBackedSavedSearchRepository(directory, recoveryRegistry = recovery)

        assertTrue(repository.observeSavedSearches().first().isEmpty())
        assertFalse(storage.exists())
        assertTrue(File(recovery.recoveries.value.single().backupPath!!).readBytes().contentEquals(original))
    }

    @Test
    fun `a file from a newer build is refused and left in place (ADR 0038)`() = runTest {
        val directory = tempDir("pin-newer")
        val storage = directory.resolve("pinned_searches.json")
        val newer = """{"schemaVersion":2,"searches":{"shape":"unknown to this build"}}"""
        storage.writeText(newer)
        val recovery = FileStoreRecoveryRegistry()

        assertThrows(UnsupportedStoreSchemaException::class.java) {
            FileBackedSavedSearchRepository(directory, recoveryRegistry = recovery)
        }

        assertEquals(newer, storage.readText())
        assertTrue(recovery.recoveries.value.isEmpty())
    }

    @Test
    fun `a file the Gson store wrote loads with its For You pin as source searches, rewritten once (ADR 0020)`() = runTest {
        val directory = tempDir("pin-golden")
        val storage = directory.resolve("pinned_searches.json")
        storage.writeText(goldenPinnedSearchesFile())
        val open = { FileBackedSavedSearchRepository(directory, sourceName = { it.id.lowercase() }) }

        val loaded = open().observeSavedSearches().first()

        assertEquals(goldenPins().withForYouSearchesConverted { it.id.lowercase() }, loaded)
        assertEquals(listOf("For 'you' = 猫 · gelbooru", "For 'you' = 猫 · pixiv", "Cats & dogs <night>"), loaded.map { it.name })
        assertFalse(storage.readText().contains("FYP"))
        val rewritten = storage.readText()
        assertEquals(loaded, open().observeSavedSearches().first())
        assertEquals(rewritten, storage.readText())
    }

    @Test
    fun `the pinned searches golden pins every stored key`() {
        assertStoredFormat(SavedSearchSnapshotSerializer, goldenPinnedSearchesFile() to SavedSearchSnapshot(goldenPins()))
    }

    @Test
    fun `concurrent saves and removal serialize without losing pins`() = runTest {
        val directory = tempDir("pin-concurrency")
        val repository = FileBackedSavedSearchRepository(directory)
        coroutineScope {
            repeat(12) { index ->
                launch(Dispatchers.Default) { repository.save("Search $index", distinctSearch(index)) }
            }
        }
        val entries = repository.observeSavedSearches().first()
        repository.remove(entries.first().id)

        assertEquals(11, repository.observeSavedSearches().first().size)
        assertEquals(entries.drop(1), FileBackedSavedSearchRepository(directory).observeSavedSearches().first())
    }

    @Test
    fun `update replaces only the search, keeps id name date and place, and survives restart (ADR 0218)`() = runTest {
        val directory = tempDir("pin-update")
        val repository = FileBackedSavedSearchRepository(directory, now = { 300 })
        val older = repository.save("Older", distinctSearch(0))
        val edited = repository.save("Edited", execution())
        val newer = execution().copy(query = execution().query.withIncludeTermsAsRequired(listOf(SearchTerm("night"))), queryHash = "night")

        assertTrue(repository.update(edited.id, newer))

        val expected = listOf(edited.copy(search = newer), older)
        assertEquals(expected, repository.observeSavedSearches().first())
        assertEquals(expected, FileBackedSavedSearchRepository(directory).observeSavedSearches().first())
    }

    @Test
    fun `update to the same search changes nothing and to another pin's search is refused (ADR 0218)`() = runTest {
        val repository = FileBackedSavedSearchRepository(tempDir("pin-update-identity"))
        val other = repository.save("Other", execution().copy(queryHash = "other", sources = listOf(SourceKey.PIXIV, SourceKey.AIBOORU)))
        val edited = repository.save("Edited", execution())
        val before = repository.observeSavedSearches().first()

        assertFalse(repository.update(edited.id, execution().copy(searchedAtEpochMs = 900, queryHash = "rehashed")))
        val refusal = runCatching { repository.update(edited.id, other.search.copy(queryHash = "rehashed")) }.exceptionOrNull()
        assertEquals("“Other” already saves this search.", (refusal as IllegalArgumentException).message)
        assertEquals(before, repository.observeSavedSearches().first())
    }

    @Test
    fun `searches replay alike whatever their stored hash or source order, and Unified ones whatever sources Recents recorded (ADR 0218)`() {
        val unified = execution().copy(kind = RecentSearchKind.UNIFIED, sources = emptyList())
        assertTrue(unified.replaysAs(unified.copy(queryHash = "older", sources = listOf(SourceKey.PIXIV, SourceKey.GELBOORU))))
        assertTrue(execution().replaysAs(execution().copy(queryHash = "older")))
        assertTrue(execution().replaysAs(execution().copy(sources = execution().sources.reversed())))
        assertFalse(execution().replaysAs(execution().copy(sources = listOf(SourceKey.PIXIV, SourceKey.AIBOORU))))
        assertFalse(execution().replaysAs(unified))
    }

    @Test
    fun `the replay key keeps term order and spelling, and reads the same between versions (ADR 0306)`() {
        fun including(vararg tags: String) = RecentSearchEntry(
            Query.newest(SourceKey.PIXIV).withIncludeTermsAsRequired(tags.map { SearchTerm(it) }), "h", 1,
        )
        val search = including("a", "B")

        assertEquals(KEY_OF_A_AND_B, search.replayKey())
        assertFalse(including("B", "a").replayKey() == search.replayKey())
        assertFalse(including("a", "b").replayKey() == search.replayKey())
    }

    private fun distinctSearch(index: Int) = execution().copy(
        query = execution().query.withIncludeTermsAsRequired(listOf(SearchTerm("term-$index"))),
        queryHash = "query-$index",
    )

    private fun execution() = RecentSearchEntry(
        query = sampleQuery().copy(mode = QueryMode.Unified),
        queryHash = "multi-search",
        searchedAtEpochMs = 100,
        kind = RecentSearchKind.MULTI_SEARCH,
        sources = listOf(SourceKey.GELBOORU, SourceKey.PIXIV),
    )
}

private const val KEY_OF_A_AND_B = "aed3838712fa1183695fa610ae4a143bbebd9280c058013cbc54955fdb5d321a"

internal fun goldenPinnedSearchesFile(): String = checkNotNull(
    FileBackedSavedSearchRepositoryTest::class.java.classLoader.getResource("golden/pinned-searches/gson-written.json"),
).readText()

internal fun goldenPins(): List<SavedSearchEntry> {
    val tricky = "a&b=c<d>'e"
    val query = Query(
        QueryMode.Unified,
        listOf(
            SearchTermGroup(listOf(SearchTerm("cat"), SearchTerm(tricky))),
            SearchTermGroup.single(SearchTerm("night", SearchFacet.ARTIST, "artist")),
        ),
        listOf(SearchTerm("<x>")), SortMode.NEWEST, null,
    )
    val multi = RecentSearchEntry(query, "multi-hash", 100, RecentSearchKind.MULTI_SEARCH, listOf(SourceKey.GELBOORU, SourceKey.PIXIV))
    val fyp = multi.copy(
        queryHash = "for_you:seed",
        kind = RecentSearchKind.UNIFIED,
        sourceTags = mapOf(SourceKey.GELBOORU to listOf(tricky), SourceKey.PIXIV to listOf("猫", "夜")),
    )
    return listOf(SavedSearchEntry("pin-fyp", "For 'you' = 猫", fyp, 300), SavedSearchEntry("pin-multi", "Cats & dogs <night>", multi, 300))
}
