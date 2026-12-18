package com.theoriacodex.app.media

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.data.repository.OfflineMediaStore
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfflineCatalogLoadDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun aFreshStoreLoadsAChapterLibraryAndMatchesAFullScan() = runBlocking<Unit> {
        assumeTrue(
            "Pass -e $OPT_IN true to run the offline catalog bench",
            InstrumentationRegistry.getArguments().getString(OPT_IN) == "true",
        )
        val chapters = InstrumentationRegistry.getArguments().getString(CHAPTERS_ARGUMENT)?.toInt() ?: CHAPTERS
        val directory = File(instrumentation.targetContext.filesDir, "offline-catalog-bench-$chapters")
        if (OfflineMediaStore(directory).load().postCount != chapters) generate(directory, chapters)

        val loads = ArrayList<Long>()
        val scans = ArrayList<Long>()
        repeat(RUNS) {
            val store = OfflineMediaStore(directory)
            val loaded = timed(loads) { store.load() }
            val scanned = timed(scans) { store.refresh(); checkNotNull(store.snapshot.value) }
            assertEquals(loaded, scanned)
            assertEquals(chapters, loaded.postCount)
        }
        val changes = ArrayList<Long>()
        val store = OfflineMediaStore(directory).apply { load() }
        val chapter = PostId(SourceKey.PIXIV, "chapter-0")
        repeat(RUNS) {
            timed(changes) { store.retain(chapter, EXTRA_OWNER) }
            timed(changes) { store.removeOwner(EXTRA_OWNER, chapter) }
        }
        val report = "chapters=$chapters pages=${chapters * PAGES} load_ms=${loads.map(::millis)} " +
            "load_median_ms=${millis(loads.sorted()[RUNS / 2])} scan_ms=${scans.map(::millis)} " +
            "scan_median_ms=${millis(scans.sorted()[RUNS / 2])} change_median_ms=${millis(changes.sorted()[RUNS])}"
        Log.i(TAG, report)
        instrumentation.sendStatus(0, android.os.Bundle().apply { putString("stream", "$TAG $report\n") })
    }

    private suspend fun generate(directory: File, chapters: Int) {
        directory.deleteRecursively()
        val store = OfflineMediaStore(directory)
        val bytes = ByteArray(PAGE_BYTES) { it.toByte() }
        repeat(chapters) { chapter ->
            val pages = List(PAGES) { page -> ImageRef("https://fixture.test/$chapter/$page.png", null, "image/png") }
            val post = Post(
                PostId(SourceKey.PIXIV, "chapter-$chapter"), pages.first(), pages.first(), pages, pageUrl = null,
                width = null, height = null, canonicalTags = emptyList(), rawTags = emptyList(), authorName = null,
                createdAtEpochMs = null, mediaCount = PAGES,
            )
            store.save(post, pages, OWNER) { _, file -> file.writeBytes(bytes); null }
        }
    }

    private inline fun <T> timed(samples: MutableList<Long>, block: () -> T): T {
        val start = System.nanoTime()
        return block().also { samples += System.nanoTime() - start }
    }

    private fun millis(nanos: Long) = "%.1f".format(nanos / 1_000_000.0)

    private companion object {
        const val TAG = "OfflineCatalogBench"
        const val OPT_IN = "offlineCatalogBench"
        const val CHAPTERS_ARGUMENT = "offlineCatalogChapters"
        const val OWNER = "series:fixture"
        const val EXTRA_OWNER = "codex:bench"
        const val CHAPTERS = 300
        const val PAGES = 20
        const val PAGE_BYTES = 4_096
        const val RUNS = 7
    }
}
