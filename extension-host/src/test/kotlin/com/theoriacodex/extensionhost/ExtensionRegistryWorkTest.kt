package com.theoriacodex.extensionhost

import androidx.preference.PreferenceScreen
import com.theoriacodex.domain.diagnostics.DiagnosticSink
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.series.ExtensionChoiceStore
import com.theoriacodex.domain.series.ExtensionChoices
import com.theoriacodex.domain.series.ExtensionSetting
import eu.kanade.tachiyomi.source.ConfigurableSource
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionRegistryWorkTest {
    private val store = object : ExtensionChoiceStore {
        var choices = ExtensionChoices(trusted = mapOf("a" to "key-1"))

        override suspend fun choices() = choices

        override suspend fun update(transform: (ExtensionChoices) -> ExtensionChoices) {
            choices = transform(choices)
        }
    }
    private val handed = mutableListOf<Throwable>()

    @Test(timeout = 10_000)
    fun `settings that hang share one limit and hold up no other extension work (ADR 0280)`() = runBlocking {
        val release = CountDownLatch(1)
        val asked = AtomicInteger()
        val reached = CountDownLatch(1)
        val registry = registry(sources = listOf(Configurable(1), Configurable(2), Configurable(3))) {
            asked.incrementAndGet()
            reached.countDown()
            awaitIgnoringInterrupts(release)
            error("Released")
        }
        try {
            registry.sources()
            val started = System.nanoTime()
            val settings = async(Dispatchers.Default) { registry.settings("/a.apk") }
            assertTrue(reached.await(5, TimeUnit.SECONDS))

            val listed = withTimeout(LIMIT_MS / 2) { registry.installed() }

            assertEquals(listOf("a"), listed.map { it.name })
            assertEquals(emptyList<Any>(), settings.await())
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 2 * LIMIT_MS)
            assertEquals(1, asked.get())
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `a fatal error while an extension loads is never handed to the crash handler (ADR 0280)`() = runBlocking {
        val registry = ExtensionRegistry(
            packages = { listOf(extension()) },
            load = { _, _ -> throw OutOfMemoryError("loading") },
            choices = store,
            images = ExtensionImages(),
            settings = { error("No settings") },
            deviceLanguages = { listOf("en") },
            fatal = { handed += it },
        )

        assertEquals("loading", registry.installed().single().problem)
        assertEquals(emptyList<Throwable>(), handed)
    }

    @Test
    fun `a failed load or listing is logged as skipped, and a failed change is left to its caller (ADR 0280, 0319)`() = runBlocking {
        val logged = mutableListOf<String>()
        val before = Diagnostics.install { _, message, _ -> logged += message }
        try {
            val source = Configurable(1)
            val registry = registry(sources = listOf(source)) { error("Broken settings") }
            registry.sources()

            assertThrows(IOException::class.java) {
                runBlocking { registry.change("/a.apk", "custom_mihon_1", ExtensionSetting.Toggle("k", "", null, enabled = true, on = true)) }
            }
            assertEquals(emptyList<String>(), logged)

            registry.settings("/a.apk")
            assertEquals(listOf("Skipped ${source.name} settings"), logged)

            logged.clear()
            ExtensionRegistry(
                packages = { listOf(extension()) },
                load = { _, _ -> error("Broken load") },
                choices = store,
                images = ExtensionImages(),
                settings = { error("No settings") },
                deviceLanguages = { listOf("en") },
            ).installed()
            assertEquals(listOf("Skipped a"), logged)
        } finally {
            Diagnostics.install(before ?: DiagnosticSink { _, _, _ -> })
        }
    }

    private fun registry(sources: List<Any>, settings: (SettingsHook) -> SourceSettings) = ExtensionRegistry(
        packages = { listOf(extension()) },
        load = { extension, host -> sources.flatMap { checkNotNull(extension.kind.adapt(it, host)) } },
        choices = store,
        images = ExtensionImages(),
        settings = settings,
        deviceLanguages = { listOf("en") },
        limitMs = LIMIT_MS,
        fatal = { handed += it },
    )

    private fun extension() = ExtensionPackage(
        packageName = "a", name = "a", versionName = "1.0", versionCode = 1, signer = "key-1", apk = File("/a.apk"),
        origin = ExtensionOrigin.PACKAGE, kind = MihonKind, sourceClasses = listOf(".Source"),
    )

    private class Configurable(id: Long) : StubSource(id, "en"), ConfigurableSource {
        override fun setupPreferenceScreen(screen: PreferenceScreen) = Unit
    }

    private companion object {
        const val LIMIT_MS = 1_000L
    }
}
