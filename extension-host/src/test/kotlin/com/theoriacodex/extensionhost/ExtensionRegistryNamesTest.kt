package com.theoriacodex.extensionhost

import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.ExtensionChoiceStore
import com.theoriacodex.domain.series.ExtensionChoices
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ExtensionRegistryNamesTest {
    private var onDevice = emptyList<ExtensionPackage>()
    private var sourcesOf: (ExtensionPackage) -> List<Any> = { emptyList() }
    private val store = object : ExtensionChoiceStore {
        var choices = ExtensionChoices(owners = mapOf("custom_mihon_9" to "eu.kanade.tachiyomi.extension.en.gonesite"))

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
    fun `every source an extension offers is named, kept after the extension is gone, and renamed by a later load (ADR 0063)`() = runBlocking {
        val first = extension("a", signer = "key-1")
        onDevice = listOf(first)
        sourcesOf = { listOf(Named(1, "en", "Site A"), Named(2, "ko", "Site A Korea")) }
        registry.setOn(first.id, "key-1", true)
        registry.sources()

        assertEquals(mapOf("custom_mihon_1" to "Site A", "custom_mihon_2" to "Site A Korea"), store.choices.names)

        onDevice = listOf(first.copy(versionCode = 2))
        sourcesOf = { listOf(Named(1, "en", "Site A Renamed")) }
        registry.installed()
        onDevice = emptyList()
        registry.installed()

        assertEquals(
            mapOf("custom_mihon_1" to "Site A Renamed", "custom_mihon_2" to "Site A Korea", "custom_mihon_9" to "gonesite"),
            registry.availability().names.mapKeys { it.key.id },
        )
    }

    @Test
    fun `a name from an imported backup fills a gap and never replaces one the device learned (ADR 0063)`() {
        val learned = ExtensionChoices(owners = mapOf("custom_mihon_1" to "file:a.apk:eu.kanade.tachiyomi.extension.all.sitea"), names = mapOf("custom_mihon_2" to "Site B"))

        val imported = learned.withNamesIfAbsent(
            mapOf(key("custom_mihon_1") to "Site A", key("custom_mihon_2") to "Old B", key("custom_mihon_3") to " "),
        )

        assertEquals(mapOf("custom_mihon_1" to "sitea", "custom_mihon_2" to "Site B"), learned.sourceNames().mapKeys { it.key.id })
        assertEquals(mapOf("custom_mihon_1" to "Site A", "custom_mihon_2" to "Site B"), imported.sourceNames().mapKeys { it.key.id })
    }

    private fun key(id: String) = SourceKey.parseOrThrow(id)

    private class Named(id: Long, lang: String, override val name: String) : StubSource(id, lang)
}
