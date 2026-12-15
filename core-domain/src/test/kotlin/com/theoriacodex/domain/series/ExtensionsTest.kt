package com.theoriacodex.domain.series

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionsTest {
    @Test
    fun `the device's languages are on by default (ADR 0007)`() {
        assertEquals(setOf("es", "pt-BR"), defaultLanguages(listOf("en", "es", "pt-BR", "ko"), deviceLanguages = listOf("pt-PT", "es-PR")))
        assertEquals(setOf("zh-Hans", "zh-Hant"), defaultLanguages(listOf("en", "zh-Hans", "zh-Hant"), deviceLanguages = listOf("zh-TW")))
    }

    @Test
    fun `English is on when no source is in a device language (ADR 0007)`() {
        assertEquals(setOf("en"), defaultLanguages(listOf("all", "ja", "en"), deviceLanguages = listOf("de-DE")))
    }

    @Test
    fun `the first source is on when there is no English one either (ADR 0007)`() {
        assertEquals(setOf("ja"), defaultLanguages(listOf("ja", "ko"), deviceLanguages = listOf("de-DE")))
        assertEquals(emptySet<String>(), defaultLanguages(emptyList(), deviceLanguages = listOf("de-DE")))
    }

    @Test
    fun `only a certificate the user turned on is trusted (ADR 0007)`() {
        val choices = ExtensionChoices(trusted = mapOf("a" to "key-1", "unsigned" to ""))

        assertTrue(choices.trusts("a", "key-1"))
        assertFalse(choices.trusts("a", "key-2"))
        assertFalse(choices.trusts("b", "key-1"))
        assertFalse(choices.trusts("a", null))
        assertFalse(choices.trusts("unsigned", ""))
    }

    @Test
    fun `default extension repo health hooks report no updates and no failures`() = runBlocking {
        val repos = object : ExtensionRepos {
            override suspend fun repos(): List<ExtensionRepo> = emptyList()
            override suspend fun add(repos: List<NewExtensionRepo>): Map<String, String> = emptyMap()
            override suspend fun restore(repos: List<ExtensionRepo>): Map<String, String> = emptyMap()
            override suspend fun remove(url: String) = Unit
            override suspend fun available(refresh: Boolean): RepoListing = RepoListing(emptyList())
            override suspend fun install(repo: String, packageName: String): String? = null
            override suspend fun uninstall(id: String) = Unit
        }

        assertEquals(0, repos.updateCount())
        assertFalse(repos.tracksUpdates())
        assertEquals(emptyMap<String, String>(), repos.refreshIfStale(metered = true))
    }
}
