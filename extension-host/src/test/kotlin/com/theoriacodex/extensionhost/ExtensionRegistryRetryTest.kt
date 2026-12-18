package com.theoriacodex.extensionhost

import com.theoriacodex.domain.series.ExtensionChoiceStore
import com.theoriacodex.domain.series.ExtensionChoices
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionRegistryRetryTest {
    private var apk = File("/a.apk")
    private val loads = mutableListOf<String>()
    private var sourcesOf: () -> List<Any> = { listOf(StubSource(1, "en")) }
    private val store = object : ExtensionChoiceStore {
        var choices = ExtensionChoices()

        override suspend fun choices() = choices

        override suspend fun update(transform: (ExtensionChoices) -> ExtensionChoices) {
            choices = transform(choices)
        }
    }
    private val registry = registry()

    private fun registry() = ExtensionRegistry(
        packages = {
            listOf(
                ExtensionPackage(
                    packageName = "a", name = "a", versionName = "1.0", versionCode = 1, signer = "key-1", apk = apk,
                    origin = ExtensionOrigin.PACKAGE, kind = MihonKind, sourceClasses = listOf(".Source"),
                ),
            )
        },
        load = { extension, host ->
            loads += extension.apk.path
            sourcesOf().flatMap { checkNotNull(extension.kind.adapt(it, host)) }
        },
        choices = store,
        images = ExtensionImages(),
        settings = { error("No source here has settings") },
        deviceLanguages = { listOf("en-US") },
        limitMs = 500,
    )

    @Test
    fun `a load that ran out of time is tried once more when the extensions are listed (ADR 0062)`() = runBlocking {
        store.choices = ExtensionChoices(trusted = mapOf("a" to "key-1"))
        var slow = true
        sourcesOf = { if (slow) throw TimeoutException("Slow") else listOf(StubSource(1, "en")) }
        assertEquals(emptyList<Any>(), registry.sources())
        slow = false
        registry.recheck()
        assertEquals(1, loads.size)

        assertEquals(listOf<String?>(null), registry.installed().map { it.problem })

        assertEquals(1, registry.sources().size)
        registry.installed()
        assertEquals(2, loads.size)
    }

    @Test
    fun `a retry left midway is still the one retry (ADR 0062)`() = runBlocking {
        store.choices = ExtensionChoices(trusted = mapOf("a" to "key-1"))
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
        var attempts = 0
        sourcesOf = {
            if (attempts++ == 0) throw TimeoutException("Slow")
            reached.countDown()
            release.await()
            emptyList()
        }
        registry.sources()
        val listing = launch(Dispatchers.Default) { registry.installed() }
        assertTrue(reached.await(5, TimeUnit.SECONDS))
        listing.cancelAndJoin()

        assertEquals(listOf<String?>("Slow"), registry.installed().map { it.problem })
        assertEquals(2, loads.size)
        release.countDown()
    }

    @Test
    fun `however extensions are listed and switched, a timed out load is retried only once (ADR 0062)`() = runBlocking {
        repeat(200) { seed ->
            val random = Random(seed)
            val path = "/$seed.apk"
            val registry = registry()
            apk = File(path)
            store.choices = ExtensionChoices()
            var slow = true
            sourcesOf = { if (slow) throw TimeoutException("Slow") else listOf(StubSource(1, "en")) }
            var on = false
            var listed = false
            var cached: Boolean? = null
            var retried = false
            var expected = 0
            fun load() {
                if (!on || cached != null) return
                cached = !slow
                expected++
            }
            loads.clear()
            repeat(12) { step ->
                when (random.nextInt(6)) {
                    0 -> slow = !slow
                    1 -> {
                        on = true
                        if (cached == false) cached = null
                        registry.setOn(path, "key-1", true)
                        load()
                        listed = true
                    }
                    2 -> {
                        on = false
                        registry.setOn(path, "key-1", false)
                        listed = true
                    }
                    3 -> {
                        registry.recheck()
                        if (listed) load()
                    }
                    4 -> {
                        registry.sources()
                        load()
                        listed = true
                    }
                    else -> {
                        if (on && cached == false && !retried) {
                            retried = true
                            cached = null
                        }
                        registry.installed()
                        load()
                        listed = true
                    }
                }
                assertEquals("seed $seed step $step", expected, loads.size)
            }
        }
    }
}
