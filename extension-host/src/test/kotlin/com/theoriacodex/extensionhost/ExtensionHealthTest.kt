package com.theoriacodex.extensionhost

import com.theoriacodex.domain.series.ExtensionChoiceStore
import com.theoriacodex.domain.series.ExtensionChoices
import com.theoriacodex.domain.series.ExtensionRepo
import com.theoriacodex.domain.series.RepoExtension.Status
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Collections
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionHealthTest {
    private val key = "a".repeat(64)
    private val otherKey = "b".repeat(64)
    private val first = "https://first.example/anime"
    private val second = "https://second.example/anime"

    private val site = mutableMapOf<String, String>()
    private val requests = Collections.synchronizedList(mutableListOf<String>())
    private var offline = false
    private val device = mutableListOf<ExtensionPackage>()
    private var clock = START_MS
    private val noBackup = Files.createTempDirectory("health").toFile()

    private val store = object : ExtensionChoiceStore {
        var choices = ExtensionChoices(repos = listOf(ExtensionRepo(first, "First", key), ExtensionRepo(second, "Second", otherKey)))

        override suspend fun choices() = choices

        override suspend fun update(transform: (ExtensionChoices) -> ExtensionChoices) {
            choices = transform(choices)
        }
    }

    private fun catalog() = ExtensionCatalog(
        choices = store,
        client = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url.toString()
            requests += url
            if (offline) throw IOException("offline")
            val body = site[url]
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (body == null) 404 else 200).message("")
                .body(body.orEmpty().toResponseBody("application/json".toMediaType())).build()
        }.build(),
        kinds = listOf(MihonKind, AniyomiKind),
        packages = { device.toList() },
        read = { null },
        folder = File(noBackup, "extensions"),
        health = File(noBackup, "extension_health.json"),
        now = { clock },
    )

    private fun serve(repo: String, signingKey: String, vararg versions: Pair<String, Long>) {
        site["$repo/repo.json"] = """{"meta":{"name":"Anime","website":"w","signingKeyFingerprint":"$signingKey"}}"""
        site["$repo/index.min.json"] = versions.joinToString(",", "[", "]") { (name, version) ->
            """{"name":"Aniyomi: $name","pkg":"$name","apk":"$name.apk","lang":"en","code":$version,"version":"16.$version","nsfw":0}"""
        }
    }

    private fun installed(name: String, signer: String, version: Long) = ExtensionPackage(
        name, name, "16.$version", version, signer, File("/data/app/$name/base.apk"), ExtensionOrigin.PACKAGE, AniyomiKind, listOf(".Source"), size = 1, modified = 1,
    )

    @Test
    fun `the update count compares the stored repo versions with the device and makes no request (ADR 0292)`() = runTest {
        serve(first, key, "dex" to 5, "kelp" to 4, "reel" to 3)
        serve(second, otherKey, "reel" to 9)
        device += listOf(installed("dex", key, 2), installed("kelp", key, 1), installed("reel", key, 3))
        catalog().available()

        offline = true
        requests.clear()
        val restarted = catalog()
        assertEquals("A higher copy signed with another key is no update", 2, restarted.updateCount())
        device[0] = installed("dex", key, 5)
        assertEquals(1, restarted.updateCount())
        device.removeAll { it.packageName == "kelp" }
        assertEquals(0, restarted.updateCount())
        assertEquals(emptyList<String>(), requests)
    }

    @Test
    fun `stored health is refreshed after a day, on a metered network only after a week, and a failed refresh keeps the state and its age (ADR 0292)`() = runTest {
        serve(first, key, "dex" to 2)
        serve(second, otherKey)
        device += installed("dex", key, 2)
        val catalog = catalog()
        catalog.available()
        serve(first, key, "dex" to 3)
        requests.clear()

        clock += DAY_MS - 1
        catalog.refreshIfStale(metered = false)
        clock += 1
        catalog.refreshIfStale(metered = true)
        assertEquals(emptyList<String>(), requests)

        catalog.refreshIfStale(metered = false)
        assertEquals(1, catalog.updateCount())
        assertTrue(requests.isNotEmpty())

        requests.clear()
        clock += WEEK_MS - 1
        catalog.refreshIfStale(metered = true)
        assertEquals(emptyList<String>(), requests)
        clock += 1
        catalog.refreshIfStale(metered = true)
        assertTrue(requests.isNotEmpty())

        offline = true
        clock += DAY_MS
        catalog.refreshIfStale(metered = false)
        assertEquals(1, catalog.updateCount())
        offline = false
        requests.clear()
        catalog.refreshIfStale(metered = false)
        assertTrue("A failed refresh leaves the stored state as old as it was", requests.isNotEmpty())
    }

    @Test
    fun `a repo that fails while another answers keeps its stored versions and their age, and only its key is read again (ADR 0292)`() = runTest {
        val mirror = "https://mirror.example/anime"
        store.choices = store.choices.copy(repos = store.choices.repos + ExtensionRepo(mirror, "Mirror", key))
        serve(first, key, "dex" to 2)
        serve(mirror, key)
        serve(second, otherKey, "reel" to 1)
        device += listOf(installed("dex", key, 1), installed("reel", otherKey, 1))
        val catalog = catalog()
        catalog.available()

        clock += WEEK_MS
        site -= "$first/index.min.json"
        serve(second, otherKey, "reel" to 2)
        assertEquals(mapOf(first to "Answered 404"), catalog.refreshIfStale(metered = true))
        assertEquals("The answering repo's new version joins the kept one", 2, catalog.updateCount())

        serve(first, key, "dex" to 1)
        requests.clear()
        assertEquals(emptyMap<String, String>(), catalog().refreshIfStale(metered = true))
        assertEquals(setOf(first, mirror), requests.mapTo(HashSet()) { it.substringBeforeLast('/') })
        assertEquals("Once every repo with the key answers, a withdrawn version is gone", 1, catalog().updateCount())

        requests.clear()
        catalog().refreshIfStale(metered = true)
        assertEquals(emptyList<String>(), requests)
    }

    @Test
    fun `a background refresh names every repo it could not read and why (ADR 0292)`() = runTest {
        serve(first, otherKey, "dex" to 2)
        site["$second/repo.json"] = "{not json"
        site["$second/index.min.json"] = "{not json"

        val problems = catalog().refreshIfStale(metered = false)

        assertEquals(setOf(first, second), problems.keys)
        assertTrue(problems.getValue(first).startsWith("Now signed with another key"))
        assertEquals("Not an extension repo", problems.getValue(second))
    }

    @Test
    fun `updates are tracked once a repo is added and an installed or private extension is on the device (ADR 0292)`() = runTest {
        val catalog = catalog()
        assertFalse(catalog.tracksUpdates())
        device += installed("dex", key, 1).copy(origin = ExtensionOrigin.FILE)
        assertFalse("A debug file extension gets no update", catalog.tracksUpdates())
        device += installed("kelp", key, 1)
        assertTrue(catalog.tracksUpdates())
        store.choices = ExtensionChoices()
        assertFalse(catalog.tracksUpdates())
    }

    @Test
    fun `a health file that cannot be read counts no update until the next index read (ADR 0292)`() = runTest {
        File(noBackup, "extension_health.json").writeText("{not json")
        serve(first, key, "dex" to 5)
        serve(second, otherKey)
        device += installed("dex", key, 2)
        val catalog = catalog()

        assertEquals(0, catalog.updateCount())
        catalog.available()
        assertEquals(1, catalog.updateCount())
    }

    @Test
    fun `every repo's copy of a package is offered while the store lists the first, and an update counts from a repo signed like the device's copy (ADR 0063, 0292)`() = runTest {
        serve(first, key, "dex" to 3)
        serve(second, otherKey, "dex" to 2)
        device += installed("dex", otherKey, 1)
        val catalog = catalog()

        val listing = catalog.available()

        assertEquals(listOf(first to Status.OTHER_KEY), listing.extensions.map { it.repo to it.status })
        assertEquals(listOf(first to Status.OTHER_KEY, second to Status.UPDATE), listing.offers.map { it.repo to it.status })
        assertEquals(1, catalog.updateCount())
    }
}

private const val START_MS = 1_800_000_000_000L
private const val DAY_MS = 24L * 60 * 60 * 1000
private const val WEEK_MS = 7 * DAY_MS
