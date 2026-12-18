package com.theoriacodex.sources.hitomi

import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.sources.http.SourceByteRange
import com.theoriacodex.sources.http.SourceByteResponse
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.SourceHttpResponse
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HitomiNozomiReaderTest {
    private val answers = mutableMapOf<String, SourceByteResponse>()
    private val indexes = mutableMapOf<String, IntArray>()
    private var requests = 0
    private var now = 0L
    private var gate: CompletableDeferred<Unit>? = null
    private var failing = false
    private val reader = HitomiNozomiReader(
        httpClient = object : SourceHttpClient {
            override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
                error("unused")

            override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>): SourceHttpResponse =
                error("unused")

            override suspend fun getBytes(
                url: String,
                query: Map<String, String>,
                headers: Map<String, String>,
                range: SourceByteRange?,
                maxBodyBytes: Int,
            ): SourceByteResponse {
                requests += 1
                gate?.await()
                if (failing) throw IOException("offline")
                val ids = indexes[url] ?: return answers.getValue(url)
                val start = (requireNotNull(range).startInclusive / Int.SIZE_BYTES).toInt()
                val end = ((range.endInclusive + 1) / Int.SIZE_BYTES).toInt().coerceAtMost(ids.size)
                return partial(start * Int.SIZE_BYTES, ids.size * Int.SIZE_BYTES, *ids.copyOfRange(start, end))
            }
        },
        knownSizeCacheMaxBytes = 1_024,
        membershipCacheMaxBytes = HitomiSourceAdapter.DEFAULT_MEMBERSHIP_CACHE_BYTES,
        nowMillis = { now },
    )

    @Test
    fun `a whole index takes a 206 only from byte zero, complete and within its limit, and a missing one is empty (ADR 0043)`() = runTest {
        answers["404"] = SourceByteResponse(404, ByteArray(0))
        answers["416"] = SourceByteResponse(416, ByteArray(0))
        answers["whole"] = partial(0, 12, 7, 8, 9)
        answers["offset"] = partial(4, 12, 8, 9)
        answers["short"] = partial(0, 12, 7, 8)
        answers["unranged"] = partialWithRange(null, 7, 8, 9)
        answers["untotalled"] = partialWithRange("bytes 0-11/*", 7, 8, 9)

        assertArrayEquals(IntArray(0), reader.membershipFor(index("404"), startsSearch = true))
        assertArrayEquals(IntArray(0), reader.membershipFor(index("416"), startsSearch = true))
        assertArrayEquals(intArrayOf(7, 8, 9), reader.membershipFor(index("whole"), startsSearch = true))
        assertEquals(SourceFailureReason.PARSE, failureOf { reader.membershipFor(index("offset"), startsSearch = true) })
        assertEquals(SourceFailureReason.PARSE, failureOf { reader.membershipFor(index("short"), startsSearch = true) })
        assertEquals(SourceFailureReason.PARSE, failureOf { reader.membershipFor(index("unranged"), startsSearch = true) })
        assertEquals(SourceFailureReason.PARSE, failureOf { reader.membershipFor(index("untotalled"), startsSearch = true) })
        assertArrayEquals(IntArray(0), reader.readCompleteNozomi(index("404"), maxGalleryIds = 3).ids)
        assertArrayEquals(IntArray(0), reader.readCompleteNozomi(index("416"), maxGalleryIds = 3).ids)
        assertArrayEquals(intArrayOf(7, 8, 9), reader.readCompleteNozomi(index("whole"), maxGalleryIds = 3).ids)
        assertEquals(SourceFailureReason.PARSE, failureOf { reader.readCompleteNozomi(index("whole"), maxGalleryIds = 2) })
    }

    @Test
    fun `two filters of two million ids each are downloaded once, and a larger one asks for another search (ADR 0043)`() = runTest {
        indexes["first"] = IntArray(2_000_000) { it + 1 }
        indexes["second"] = IntArray(2_000_000) { it + 1 }
        indexes["larger"] = IntArray(2_000_001) { it + 1 }

        repeat(2) {
            assertEquals(2_000_000, reader.membershipFor(index("first"), startsSearch = true).size)
            assertEquals(2_000_000, reader.membershipFor(index("second"), startsSearch = true).size)
        }

        assertEquals(2, requests)
        val failure = runCatching { reader.membershipFor(index("larger"), startsSearch = true) }.exceptionOrNull()
        assertEquals("A tag in this search is too common to filter by. Remove your broadest tag and try again.", failure?.message)
    }

    @Test
    fun `overlapping searches share one filter download and a departing one does not stop it (ADR 0043)`() = runTest {
        indexes["filter"] = intArrayOf(1, 2)
        gate = CompletableDeferred()
        val first = async { reader.membershipFor(index("filter"), startsSearch = true) }
        val second = async { reader.membershipFor(index("filter"), startsSearch = true) }
        runCurrent()
        first.cancel()
        requireNotNull(gate).complete(Unit)

        assertArrayEquals(intArrayOf(1, 2), second.await())
        assertEquals(1, requests)
    }

    @Test
    fun `no order of searches, pages, waits and failures gives a new search an old filter (ADR 0043)`() = runTest {
        repeat(200) { seed ->
            val random = Random(seed)
            val urls = listOf("a$seed", "b$seed")
            val uploads = mutableMapOf<String, Int>()
            val uploadedAt = mutableMapOf<String, MutableList<Long>>()
            val read = mutableSetOf<String>()
            fun upload(url: String) {
                val next = (uploads[url] ?: 0) + 1
                uploads[url] = next
                uploadedAt.getOrPut(url, ::mutableListOf) += now
                indexes[url] = IntArray(next) { it + 1 }
            }
            urls.forEach(::upload)
            repeat(40) { step ->
                val url = urls.random(random)
                when (random.nextInt(5)) {
                    0 -> now += random.nextLong(10 * 60 * 1_000L)
                    1 -> upload(url)
                    else -> {
                        failing = random.nextInt(6) == 0
                        val startsSearch = random.nextBoolean()
                        val before = requests
                        val ids = runCatching { reader.membershipFor(index(url), startsSearch) }.getOrNull()
                        val where = "seed $seed step $step"
                        assertTrue(where, ids != null || failing)
                        if (!startsSearch && url in read) assertEquals(where, before, requests)
                        if (ids != null) {
                            read += url
                            val oldest = uploadedAt.getValue(url).indexOfLast { it <= now - 5 * 60 * 1_000L } + 1
                            if (startsSearch) assertTrue(where, ids.size >= oldest)
                        }
                    }
                }
            }
        }
        failing = false
    }

    @Test
    fun `a page of the primary index takes a 206 only from the requested offset, and a missing one is empty (ADR 0043)`() = runTest {
        answers["requested"] = partial(8, 16, 3, 4)
        answers["start"] = partial(0, 16, 1, 2)
        answers["unranged"] = partialWithRange(null, 3, 4)
        answers["404"] = SourceByteResponse(404, ByteArray(0))
        answers["416"] = SourceByteResponse(416, ByteArray(0))

        assertArrayEquals(intArrayOf(3, 4), reader.readPrimaryRange(index("requested"), firstIdIndex = 2, idCount = 2).ids)
        assertEquals(SourceFailureReason.PARSE, failureOf { reader.readPrimaryRange(index("start"), firstIdIndex = 2, idCount = 2) })
        assertEquals(SourceFailureReason.PARSE, failureOf { reader.readPrimaryRange(index("unranged"), firstIdIndex = 2, idCount = 2) })
        for (missing in listOf("404", "416")) {
            val page = reader.readPrimaryRange(index(missing), firstIdIndex = 2, idCount = 2)
            assertArrayEquals(missing, IntArray(0), page.ids)
            assertTrue(missing, page.exhausted)
        }
    }

    @Test
    fun `a filtered search reads a sparse page in one request and the next page continues after its last match (ADR 0043)`() = runTest {
        val newestFirst = IntArray(5_000) { 5_000 - it }
        val everyTwentieth = newestFirst.filter { it % 20 == 0 }
        indexes["primary"] = newestFirst

        val first = scan(offset = 0, secondary = everyTwentieth)
        assertEquals(1, requests)
        val second = scan(offset = first.nextOffset, secondary = everyTwentieth)

        assertEquals(2, requests)
        assertEquals(everyTwentieth.take(50), first.ids.toList() + second.ids.toList())
        assertEquals(481L, first.nextOffset)
    }

    @Test
    fun `a search without matches stops after ten thousand ids (ADR 0043)`() = runTest {
        indexes["primary"] = IntArray(30_000) { 30_000 - it }

        val scan = scan(offset = 0, secondary = listOf(99_999))

        assertEquals(10_000, scan.scannedIds)
        assertEquals(10_000L, scan.nextOffset)
        assertEquals(false, scan.exhausted)
        assertEquals(5, requests)
    }

    private suspend fun scan(offset: Long, secondary: List<Int>) =
        reader.scanMatchingIds(index("primary"), offset, pageSize = 25, listOf(secondary.sorted().toIntArray()), emptyList())

    private fun index(url: String) = CompiledIndex(key = url, term = null, newestUrl = url, sortedUrl = url)

    private fun partial(startByte: Int, totalBytes: Int, vararg ids: Int): SourceByteResponse =
        partialWithRange("bytes $startByte-${startByte + ids.size * Int.SIZE_BYTES - 1}/$totalBytes", *ids)

    private fun partialWithRange(range: String?, vararg ids: Int): SourceByteResponse {
        val body = ByteBuffer.allocate(ids.size * Int.SIZE_BYTES).apply { ids.forEach(::putInt) }.array()
        return SourceByteResponse(206, body, range?.let { mapOf("Content-Range" to listOf(it)) }.orEmpty())
    }

    private suspend fun failureOf(read: suspend () -> Any): SourceFailureReason? =
        (runCatching { read() }.exceptionOrNull() as? SourceAdapterException)?.reason
}
