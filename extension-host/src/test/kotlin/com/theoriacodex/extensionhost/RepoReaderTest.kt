package com.theoriacodex.extensionhost

import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.extensionSourceKey
import com.theoriacodex.domain.series.storedRepoAddress
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Test

class RepoReaderTest {
    private val signingKey = "9add655a78e96c4ec7a53ef89dccb557cb5d767489fac5e785d671a5a75d4da2"

    private val store = resource("store.pb.gz")
    private val animeStore = resource("anime.pb.gz")

    private fun resource(name: String) = checkNotNull(javaClass.getResourceAsStream("/repos/$name")).use { it.readBytes() }

    private val legacyRepo = """{"meta":{"name":"Yūzōnō","shortName":"Yū","website":"https://yuzono.github.io","signingKeyFingerprint":"$signingKey"}}"""
    private val legacyIndex = """[
        {"name":"Aniyomi: AnimeOnsen","pkg":"eu.kanade.tachiyomi.animeextension.all.animeonsen","apk":"aniyomi-all.animeonsen-v16.12.apk",
         "lang":"all","code":12,"version":"16.12","nsfw":0,"torrent":0,"sources":[{"name":"AnimeOnsen","lang":"all","id":"85","baseUrl":"https://a"}]},
        {"name":"Aniyomi: Torrents","pkg":"eu.kanade.tachiyomi.animeextension.en.torrents","apk":"t.apk","lang":"en","code":3,"version":"14.3","nsfw":1,"torrent":1}
    ]"""

    @Test
    fun `a legacy repo is read from its folder, its index address or its repo address alike (ADR 0063)`() = runTest {
        val site = mapOf(
            "https://repo.example/anime/repo.json" to legacyRepo,
            "https://repo.example/anime/index.min.json" to legacyIndex,
        ).mapValues { it.value.encodeToByteArray() }
        for (address in listOf("https://repo.example/anime", "https://repo.example/anime/", "https://repo.example/anime/index.min.json", "https://repo.example/anime/repo.json")) {
            val index = RepoReader.read(storedRepoAddress(address)) { url -> site[url] ?: throw IOException("404 $url") }
            assertEquals("Yūzōnō", index.name)
            assertEquals(signingKey, index.signingKey)
            val onsen = index.extensions.first()
            assertEquals("AnimeOnsen", onsen.name)
            assertEquals("https://repo.example/anime/apk/aniyomi-all.animeonsen-v16.12.apk", onsen.apkUrl)
            assertEquals("https://repo.example/anime/icon/eu.kanade.tachiyomi.animeextension.all.animeonsen.png", onsen.iconUrl)
            assertEquals("16", onsen.libVersion)
            assertEquals(SeriesKind.ANIME, onsen.kind)
            assertEquals(listOf(SeriesKind.ANIME.extensionSourceKey(85)), onsen.sources)
            assertEquals(listOf(false, true), index.extensions.map { it.torrent })
            assertEquals(listOf("en"), index.extensions[1].languages)
        }
        assertEquals("https://repo.example/anime", storedRepoAddress(" https://repo.example/anime/index.min.json "))
        assertEquals("A repo at a site's root", "https://someone.github.io/repo.json", RepoReader.fetchAddress(storedRepoAddress("https://someone.github.io/index.min.json")))
    }

    @Test
    fun `a legacy repo naming a newer index is read from that index, as Keiyoushi's is (ADR 0063)`() = runTest {
        val stub = """{"index_v2":"https://repo.example/store/index.pb","meta":{"name":"Old","website":"w","signingKeyFingerprint":"$signingKey"}}"""
        val site = mapOf(
            "https://repo.example/store/repo.json" to stub.encodeToByteArray(),
            "https://repo.example/store/index.min.json" to """[{"name":"Outdated App","pkg":"x","apk":"x.apk","code":1,"version":"1.4.1"}]""".encodeToByteArray(),
            "https://repo.example/store/index.pb" to store,
        )

        val index = RepoReader.read("https://repo.example/store") { url -> site[url] ?: throw IOException("404 $url") }

        assertEquals("Fixture", index.name)
        assertEquals("The key is compared as lowercase hex", signingKey, index.signingKey)
        assertEquals(
            listOf(IndexedExtension("Achy", "eu.kanade.tachiyomi.extension.all.achy", "https://cdn.example.org/achy-v1.6.1.apk", "1.6", 106001, "1.6.1", listOf("es", "en"), SeriesKind.MANGA, iconUrl = "https://cdn.example.org/achy.png", sources = listOf(1L, 2L).map(SeriesKind.MANGA::extensionSourceKey))),
            index.extensions,
        )
    }

    @Test
    fun `an anime store is read from its own address, with its torrent flag where a manga store has sources (ADR 0063)`() = runTest {
        val index = RepoReader.read("https://repo.example/anime/index.pb") { url -> if (url.endsWith("index.pb")) animeStore else throw IOException("404 $url") }
        assertEquals("Anime fixture", index.name)
        assertEquals(
            listOf(
                IndexedExtension("Onsen", "eu.kanade.tachiyomi.animeextension.all.onsen", "https://cdn.example.org/onsen-v16.12.apk", "16", 12, "16.12", listOf("all"), SeriesKind.ANIME, sources = listOf(SeriesKind.ANIME.extensionSourceKey(3))),
                IndexedExtension("Torrents", "eu.kanade.tachiyomi.animeextension.all.torrents", "https://cdn.example.org/t-v14.6.apk", "14", 6, "14.6", listOf("all"), SeriesKind.ANIME, torrent = true, sources = listOf(SeriesKind.ANIME.extensionSourceKey(4))),
            ),
            index.extensions,
        )
        val plain = RepoReader.read("https://repo.example/plain/index.pb") { url -> if (url.endsWith("index.pb")) resource("anime-plain.pb.gz") else throw IOException("404 $url") }
        assertEquals(listOf(SeriesKind.ANIME to listOf("all")), plain.extensions.map { it.kind to it.languages })
    }

    @Test
    fun `a legacy repo naming a newer index that cannot be read fails instead of reading the stub list (ADR 0063)`() = runTest {
        val repo = """{"index_v2":"https://repo.example/anime/index.pb","meta":{"name":"Stub","website":"w","signingKeyFingerprint":"$signingKey"}}"""
        val site = mapOf("https://repo.example/anime/repo.json" to repo, "https://repo.example/anime/index.min.json" to legacyIndex).mapValues { it.value.encodeToByteArray() }

        assertFailsWith<IOException> { RepoReader.read("https://repo.example/anime") { url -> site[url] ?: throw IOException("404 $url") } }
    }

    @Test
    fun `a manga store whose extensions list no sources is still read as manga (ADR 0063)`() = runTest {
        val index = RepoReader.read("https://repo.example/quiet/index.pb") { url -> if (url.endsWith("index.pb")) resource("quiet.pb.gz") else throw IOException("404 $url") }
        assertEquals(listOf(SeriesKind.MANGA to "1.6"), index.extensions.map { it.kind to it.libVersion })
    }

    @Test
    fun `a list of extensions at an address that is no index min json is refused`() = runTest {
        val failure = assertFailsWith<SerializationException> {
            RepoReader.read("https://repo.example/anime/index.json") { legacyIndex.encodeToByteArray() }
        }

        assertEquals("A list of extensions, not a repo", failure.message)
    }

    @Test
    fun `an index min json address read as given goes through the repo json beside it`() = runTest {
        val site = mapOf("https://repo.example/anime/repo.json" to legacyRepo, "https://repo.example/anime/index.min.json" to legacyIndex)
        val requested = mutableListOf<String>()

        val index = RepoReader.read("https://repo.example/anime/index.min.json") { url ->
            requested += url
            site[url]?.encodeToByteArray() ?: throw IOException("404 $url")
        }

        assertEquals("Yūzōnō", index.name)
        assertEquals(2, index.extensions.size)
        assertEquals(listOf("index.min.json", "repo.json", "index.min.json"), requested.map { it.substringAfterLast('/') })
    }

    @Test
    fun `an HTML error page served as a repo fails instead of reading as a repo`() = runTest {
        assertFailsWith<IllegalArgumentException> {
            RepoReader.read("https://repo.example/anime/repo.json") { "<!DOCTYPE html><title>404</title>".encodeToByteArray() }
        }
    }

    @Test
    fun `repos naming each other as their newer index are followed once`() = runTest {
        fun stub(next: String) = """{"index_v2":"$next","meta":{"name":"Loop","signingKeyFingerprint":"$signingKey"}}"""
        val first = "https://a.example/repo.json"
        val second = "https://b.example/anime/repo.json"
        val site = mapOf(first to stub(second), second to stub(first), "https://b.example/anime/index.min.json" to legacyIndex)
        val requested = mutableListOf<String>()

        val index = RepoReader.read(first) { url ->
            requested += url
            site[url]?.encodeToByteArray() ?: throw IOException("404 $url")
        }

        assertEquals(listOf(first, second, "https://b.example/anime/index.min.json"), requested)
        assertEquals("https://b.example/anime/apk/aniyomi-all.animeonsen-v16.12.apk", index.extensions.first().apkUrl)
    }

    @Test
    fun `a gzipped index that unpacks past the size limit is refused`() = runTest {
        val packed = ByteArrayOutputStream().also { output ->
            GZIPOutputStream(output).use { it.write(ByteArray(MAX_INDEX_BYTES.toInt() + 1)) }
        }.toByteArray()

        val failure = assertFailsWith<RepoProblem> { RepoReader.read("https://repo.example/store/index.pb") { packed } }

        assertEquals(TOO_LARGE, failure.message)
    }

    @Test
    fun `the kinds run the interface versions repos state`() {
        assertEquals(listOf(true, false), listOf("1.6", "1.4").map(MihonKind::runs))
        assertEquals(listOf(true, true, false), listOf("14", "16", "15").map(AniyomiKind::runs))
    }
}
