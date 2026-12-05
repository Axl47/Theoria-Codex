package com.theoriacodex.sources.hitomi

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HitomiGalleryManifestStoreTest {
    @Test
    fun `only the last departing consumer cancels a shared load (ADR 0043)`() = runTest {
        val store = store()
        var cancelledCalls = 0
        var cancelled = false
        val cancellingLoader: suspend () -> HitomiGalleryManifest? = {
            cancelledCalls++
            try { awaitCancellation() } finally { cancelled = true }
        }
        val first = launch { store.getOrLoad(1, cancellingLoader) }
        val second = launch { store.getOrLoad(1, cancellingLoader) }
        runCurrent()
        first.cancelAndJoin()
        runCurrent()
        assertEquals(1, cancelledCalls)
        assertFalse(cancelled)
        second.cancelAndJoin()
        runCurrent()
        assertTrue(cancelled)
        assertEquals(0L, store.snapshot().cachedBytes)

        val gate = CompletableDeferred<Unit>()
        var sharedCalls = 0
        val gallery = buildJsonObject { put("id", "42") }
        val sharedLoader: suspend () -> HitomiGalleryManifest? = {
            sharedCalls++
            gate.await()
            HitomiGalleryManifest(gallery, payloadBytes = 256L)
        }
        val dropped = async { store.getOrLoad(42, sharedLoader) }
        val keptA = async { store.getOrLoad(42, sharedLoader) }
        val keptB = async { store.getOrLoad(42, sharedLoader) }
        runCurrent()
        dropped.cancelAndJoin()
        gate.complete(Unit)
        assertSame(gallery, keptA.await())
        assertSame(gallery, keptB.await())
        assertSame(gallery, store.getOrLoad(42) { error("must reuse cached manifest") })
        assertEquals(1, sharedCalls)
    }

    @Test
    fun `a load deadline becomes a provider failure (ADR 0043)`() = runTest {
        val bounded = HitomiGalleryManifestStore(4_096L, 1_000L, { 0L }, loadTimeoutMs = 10L)
        val failure = runCatching { bounded.getOrLoad(2) { awaitCancellation() } }.exceptionOrNull()
        assertTrue(failure is com.theoriacodex.domain.adapter.SourceAdapterException)
    }

    @Test
    fun `successful manifest is reused until ttl then replaced`() = runTest {
        var now = 0L
        var calls = 0
        val store = store(nowMillis = { now })
        suspend fun load(): JsonObject? = store.getOrLoad(7) {
            calls += 1
            HitomiGalleryManifest(
                buildJsonObject { put("generation", calls) },
                payloadBytes = 128L,
            )
        }

        assertEquals(1, load()?.get("generation")?.jsonPrimitive?.int)
        now = 119_999L
        assertEquals(1, load()?.get("generation")?.jsonPrimitive?.int)
        now = 120_001L
        assertEquals(2, load()?.get("generation")?.jsonPrimitive?.int)
        assertEquals(2, calls)
    }

    @Test
    fun `missing and failed manifests never poison the cache (ADR 0043)`() = runTest {
        var missingCalls = 0
        val store = store()

        repeat(2) {
            assertEquals(null, store.getOrLoad(1) { missingCalls += 1; null })
        }
        val failure = runCatching {
            store.getOrLoad(2) { throw IOException("temporary") }
        }.exceptionOrNull()
        val recovered = store.getOrLoad(2) {
            HitomiGalleryManifest(buildJsonObject { put("id", 2) }, 64L)
        }

        assertEquals(2, missingCalls)
        assertTrue(failure is IOException)
        assertEquals(2, recovered?.get("id")?.jsonPrimitive?.int)
    }

    @Test
    fun `byte budget rejects a manifest larger than the entire cache (ADR 0043)`() = runTest {
        var calls = 0
        val store = HitomiGalleryManifestStore(
            maxBytes = 256L,
            ttlMillis = 120_000L,
            nowMillis = { 0L },
        )

        repeat(2) {
            store.getOrLoad(9) {
                calls += 1
                HitomiGalleryManifest(JsonObject(emptyMap()), payloadBytes = 512L)
            }
        }

        assertEquals(2, calls)
        assertEquals(0L, store.snapshot().cachedBytes)
    }

    private fun store(
        nowMillis: () -> Long = { 0L },
    ) = HitomiGalleryManifestStore(
        maxBytes = 4L * 1024L,
        ttlMillis = 120_000L,
        nowMillis = nowMillis,
    )
}
