package com.theoriacodex.extensionhost

import com.theoriacodex.domain.series.ExtensionChoiceStore
import com.theoriacodex.domain.series.ExtensionChoices
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionRegistryLanguagesTest {
    private var onDevice = emptyList<ExtensionPackage>()
    private var sourcesOf: (ExtensionPackage) -> List<Any> = { emptyList() }
    private val store = object : ExtensionChoiceStore {
        var choices = ExtensionChoices()

        override suspend fun choices() = choices

        override suspend fun update(transform: (ExtensionChoices) -> ExtensionChoices) {
            choices = transform(choices)
        }
    }
    private val registry = ExtensionRegistry(
        packages = { onDevice },
        load = { extension, host -> sourcesOf(extension).flatMap { checkNotNull(extension.kind.adapt(it, host)) } },
        choices = store,
        images = ExtensionImages(),
        settings = { error("No source here has settings") },
        deviceLanguages = { listOf("en-US") },
    )

    @Test
    fun `saved reading languages decide what a newly turned on extension offers and leave the installed ones alone (ADR 0301)`() = runBlocking {
        onDevice = listOf(extension("a", signer = "key-1"), extension("b", signer = "key-1"))
        sourcesOf = {
            val first = if (it.packageName == "a") 1L else 4L
            listOf(StubSource(first, "en"), StubSource(first + 1, "es"), StubSource(first + 2, "ko"))
        }
        registry.setOn("/a.apk", "key-1", true)

        registry.setReadingLanguages(setOf("es", "ko"))
        registry.setOn("/b.apk", "key-1", true)

        assertEquals(setOf("es", "ko"), registry.readingLanguages())
        assertEquals(listOf("custom_mihon_1", "custom_mihon_5", "custom_mihon_6"), registry.sources().map { it.key.id })
        registry.setLanguage("/b.apk", "en", true)
        assertEquals(setOf("en", "es", "ko"), store.choices.languages["b"])

        registry.setReadingLanguages(emptySet())
        assertEquals(listOf("custom_mihon_1", "custom_mihon_4", "custom_mihon_5", "custom_mihon_6"), registry.sources().map { it.key.id })
    }

    @Test
    fun `every copy of an extension that is on keeps its languages, and one turned off starts from the new set (ADR 0301)`() = runBlocking {
        val installed = extension("a", signer = "key-1")
        val file = extension("a", signer = "key-1", apk = "/debug/a.apk", origin = ExtensionOrigin.FILE)
        onDevice = listOf(installed, file, extension("b", signer = "key-1"))
        sourcesOf = {
            when {
                it.packageName == "b" -> listOf(StubSource(7, "en"), StubSource(8, "es"))
                it.origin == ExtensionOrigin.FILE -> listOf(StubSource(2, "es"))
                else -> listOf(StubSource(1, "en"))
            }
        }
        registry.setOn(installed.id, "key-1", true)
        registry.setOn(file.id, "key-1", true)
        registry.setOn("/b.apk", "key-1", true)
        registry.setOn("/b.apk", "key-1", false)

        registry.setReadingLanguages(setOf("es"))
        registry.setOn("/b.apk", "key-1", true)

        assertEquals(listOf("custom_mihon_1", "custom_mihon_2", "custom_mihon_8"), registry.sources().map { it.key.id })
    }

    @Test
    fun `an extension that fails to load while the languages are saved keeps the ones it had (ADR 0301)`() = runBlocking {
        onDevice = listOf(extension("a", signer = "key-1"))
        sourcesOf = { error("Broken") }
        registry.setOn("/a.apk", "key-1", true)

        registry.setReadingLanguages(setOf("es"))
        sourcesOf = { listOf(StubSource(1, "en"), StubSource(2, "es")) }
        registry.setOn("/a.apk", "key-1", true)

        assertEquals(listOf("custom_mihon_1"), registry.sources().map { it.key.id })
        assertTrue(store.choices.languages.isEmpty())
    }
}
