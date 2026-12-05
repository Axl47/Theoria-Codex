package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.FileStoreRecoveryRegistry
import com.theoriacodex.data.testing.RecordingIoDispatcher
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

internal class FileBackedQueryRepositoryTest : FileBackedRepositoryTestFixture() {
    @Test
    fun `query repository persists applied query using its injected IO lane`() = runTest {
        val dir = tempDir("query-store-")
        val query = Query(
            mode = QueryMode.Source(SourceKey.PIXIV),
            includeTerms = listOf(
                SearchTerm(value = "landscape"),
                SearchTerm(
                    value = "najar",
                    facet = SearchFacet.ARTIST,
                    sourceNamespace = "artist",
                ),
            ),
            excludeTerms = listOf(
                SearchTerm(
                    value = "english",
                    facet = SearchFacet.LANGUAGE,
                    sourceNamespace = "language",
                ),
            ),
            sort = SortMode.NEWEST,
            dateRange = null,
            minScore = 10,
        )
        RecordingIoDispatcher("repository-file-io").use { dispatcher ->
            val first = FileBackedQueryRepository(dir, ioDispatcher = dispatcher)
            val dispatchesAfterInit = dispatcher.executionThreadNames.size

            first.upsertAppliedQuery("source:PIXIV", query)

            assertTrue(dispatchesAfterInit > 0)
            assertTrue(dispatcher.executionThreadNames.size > dispatchesAfterInit)
            assertTrue(dispatcher.executionThreadNames.all { name -> name == "repository-file-io" })
        }

        val second = FileBackedQueryRepository(dir)
        assertEquals(query, second.observeAppliedQuery("source:PIXIV").first())
    }

    @Test
    fun `verified query quarantine is rediscovered after process restart (ADR 0032)`() = runTest {
        val dir = tempDir("legacy-json-recovery-restart-")
        val original = "{broken-query".toByteArray()
        dir.resolve("query_store.json").writeBytes(original)
        val firstProcess = FileStoreRecoveryRegistry()
        FileBackedQueryRepository(dir, recoveryRegistry = firstProcess)
        val quarantine = File(firstProcess.recoveries.value.single().backupPath!!)

        val restartedProcess = FileStoreRecoveryRegistry()
        FileBackedQueryRepository(dir, recoveryRegistry = restartedProcess)

        val rediscovered = restartedProcess.recoveries.value.single()
        assertEquals("Saved searches", rediscovered.logicalStore)
        assertEquals(quarantine.absolutePath, rediscovered.backupPath)
        assertEquals(original.size.toLong(), rediscovered.byteCount)
        assertTrue(quarantine.readBytes().contentEquals(original))
    }

    @Test
    fun `file-backed repository serializes concurrent mutations before persistence`() = runTest {
        val dir = tempDir("query-concurrent-writes-")
        val repository = FileBackedQueryRepository(dir)

        coroutineScope {
            repeat(24) { index ->
                launch(Dispatchers.Default) {
                    repository.upsertAppliedQuery("query-$index", sampleQuery(listOf("tag-$index")))
                }
            }
        }

        val reconstructed = FileBackedQueryRepository(dir)
        repeat(24) { index ->
            assertEquals(
                listOf("tag-$index"),
                reconstructed.observeAppliedQuery("query-$index").first()?.includeTags,
            )
        }
    }

    @Test
    fun `query repository falls back when persisted source or sort is unknown (ADR 0038)`() = runTest {
        val dir = tempDir("query-unknown-enums-")
        dir.resolve("query_store.json").writeText(
            """
            {
              "queries": {
                "source:REMOVED_SOURCE": {
                  "modeType": "source",
                  "modeSource": "REMOVED_SOURCE",
                  "includeTags": ["landscape"],
                  "excludeTags": ["comic"],
                  "sort": "REMOVED_SORT",
                  "dateFromEpochMs": 100,
                  "dateToEpochMs": 200,
                  "minScore": 10
                }
              },
              "scrollOffsets": {
                "qhash": 320
              }
            }
            """.trimIndent(),
        )

        val repository = FileBackedQueryRepository(dir)
        val loaded = repository.observeAppliedQuery("source:REMOVED_SOURCE").first()

        assertEquals(QueryMode.Unified, loaded?.mode)
        assertEquals(SortMode.TOP, loaded?.sort)
        assertEquals(listOf("landscape"), loaded?.includeTags)
        assertEquals(listOf(SearchTerm(value = "landscape")), loaded?.includeTerms)
        assertTrue(dir.resolve("query_store.json").readText().contains("scrollOffsets"))
    }

    @Test
    fun `query repository distinguishes absent typed terms from explicit empty terms`() = runTest {
        val dir = tempDir("query-null-vs-empty-terms-")
        dir.resolve("query_store.json").writeText(
            requireNotNull(javaClass.getResource("/queries/legacy-and-typed-terms.json")).readText(),
        )

        val repository = FileBackedQueryRepository(dir)
        val legacy = repository.observeAppliedQuery("legacy").first()
        val typedEmpty = repository.observeAppliedQuery("typed-empty").first()
        val typedMalformed = repository.observeAppliedQuery("typed-malformed").first()

        assertEquals(listOf(SearchTerm(value = "legacy include")), legacy?.includeTerms)
        assertEquals(listOf(SearchTerm(value = "legacy exclude")), legacy?.excludeTerms)
        assertEquals(emptyList<SearchTerm>(), typedEmpty?.includeTerms)
        assertEquals(emptyList<SearchTerm>(), typedEmpty?.excludeTerms)
        assertEquals(
            listOf(
                SearchTerm(value = "missing"),
                SearchTerm(value = "blank"),
                SearchTerm(value = "najar", facet = SearchFacet.ARTIST, sourceNamespace = "artist"),
            ),
            typedMalformed?.includeTerms,
        )
        assertEquals(emptyList<SearchTerm>(), typedMalformed?.excludeTerms)
    }
}
