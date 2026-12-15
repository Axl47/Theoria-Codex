package com.theoriacodex.extensionhost

import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesId
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AbandonedCacheWriteTest {
    @Test(timeout = 10_000)
    fun `a call its caller gave up on changes nothing the source is handed later, and a later answer does (ADR 0280)`() = runBlocking {
        val source = DetailsSource()
        val lane = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(2))
        val series = MihonSeriesSource(source, HostServices(ExtensionImages(), calls = lane))
        val shown = Series(SeriesId(series.key, "/m/1"), "Manga")

        assertNull(withTimeoutOrNull(200) { series.details(shown) })
        source.release.countDown()
        withTimeout(5_000) { lane.coroutineContext.job.children.toList().joinAll() }
        series.details(shown)
        series.details(shown)

        assertEquals(listOf(null, null, "answered"), source.handed)
    }

    private class DetailsSource : StubSource(1, "en") {
        val release = CountDownLatch(1)
        val handed = mutableListOf<String?>()

        override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean): SMangaUpdate {
            handed += manga.description
            if (handed.size == 1) awaitIgnoringInterrupts(release)
            val description = if (handed.size == 1) "abandoned" else "answered"
            return SMangaUpdate(SManga.create().apply { this.description = description }, emptyList())
        }
    }
}
