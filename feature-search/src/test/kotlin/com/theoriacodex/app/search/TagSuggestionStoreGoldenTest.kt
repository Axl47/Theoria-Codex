package com.theoriacodex.app.search

import com.theoriacodex.domain.adapter.TagKind
import com.theoriacodex.data.storage.FileStoreRecoveryRegistry
import com.theoriacodex.data.storage.assertStoredFormat
import com.theoriacodex.domain.adapter.FacetedSearchScope
import com.theoriacodex.domain.adapter.FacetedTagSuggestion
import com.theoriacodex.domain.adapter.TagSuggestion
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TagSuggestionStoreGoldenTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `a Gson-written cache loads every suggestion (ADR 0034)`() = runTest {
        withStore("gson-written.json") { store ->
            assertEquals(
                listOf(
                    TagSuggestion("a=b", "artist", 3),
                    TagSuggestion("tom_&_jerry's", "general", 12, "Tom & Jerry <cut>"),
                ),
                store.get(SourceKey.GELBOORU, 10),
            )
            assertEquals(listOf(TagSuggestion("a=b", "artist", 3)), store.getTrending(SourceKey.GELBOORU, 10))
            assertEquals(
                listOf(FacetedTagSuggestion("風景", SearchFacet.TAG, null, 99, "landscape")),
                store.getFaceted(SourceKey.PIXIV, 10, FacetedSearchScope.All),
            )
        }
    }

    @Test
    fun `a sparse legacy cache keeps what Gson kept (ADR 0034)`() = runTest {
        withStore("legacy.json") { store ->
            assertEquals(listOf(TagSuggestion("legacy", "trending", 9)), store.get(SourceKey.GELBOORU, 10))
            assertEquals(null, store.kind(SourceKey.GELBOORU, "legacy"))
            assertEquals(emptyList<TagSuggestion>(), store.get(SourceKey.DANBOORU, 10))
        }
    }

    @Test
    fun `the full cache holds every stored key (ADR 0034)`() {
        val full = TagStoreSnapshot(
            mapOf("GELBOORU" to listOf(TagStoreEntry("a & b", "ARTIST", "artist", "artist", 3, "A <b>", listOf("SEEN", "TRENDING")))),
            mapOf("GELBOORU" to 1_700_000_000_000L),
        )
        val kinds = TagStoreSnapshot(
            mapOf("GELBOORU" to listOf(TagStoreEntry("wlop", "TAG", null, "tag_count_lookup", 822584, null, listOf("COUNT_LOOKUP"), kind = "ARTIST"))),
            emptyMap(),
        )
        assertStoredFormat(golden("full.json") to full, golden("tag-kind.json") to kinds)
    }

    @Test
    fun `a count answer's tag kind is saved and read back, and a later suggestion without one keeps it (ADR 0034, 0326)`() = runTest {
        withStore("tag-kind.json") { store ->
            assertEquals(TagKind.ARTIST, store.kind(SourceKey.GELBOORU, "wlop"))
            store.put(SourceKey.GELBOORU, listOf(TagSuggestion("wlop", "tag", 822590)), TagSuggestionOrigin.AUTOCOMPLETE)
            store.put(SourceKey.GELBOORU, listOf(TagSuggestion("sky", "tag_count_lookup", 40, kind = TagKind.GENERAL)), TagSuggestionOrigin.COUNT_LOOKUP)
            assertEquals(TagKind.ARTIST, store.kind(SourceKey.GELBOORU, "wlop"))
            assertEquals(TagKind.GENERAL, store.kind(SourceKey.GELBOORU, "sky"))
        }
    }

    @Test
    fun `a cache with the old series flag keeps its counts and asks for the kind again (ADR 0034, 0326)`() = runTest {
        withStore("series-flag.json") { store ->
            assertEquals(822584, store.getCount(SourceKey.GELBOORU, "touhou"))
            assertEquals(null, store.kind(SourceKey.GELBOORU, "touhou"))
        }
    }

    private fun golden(name: String) = checkNotNull(javaClass.getResource("/golden/tag-suggestions/$name")).readText()

    private suspend fun withStore(golden: String, block: (FileBackedTagSuggestionStore) -> Unit) {
        val file = tempFolder.newFolder().resolve("tag_suggestions.json")
        file.writeText(golden(golden))
        val recoveries = FileStoreRecoveryRegistry()
        val store = FileBackedTagSuggestionStore(file, recoveryRegistry = recoveries)
        try {
            store.awaitLoaded()
            block(store)
            assertTrue(recoveries.recoveries.value.isEmpty())
        } finally {
            store.close()
        }
    }
}
