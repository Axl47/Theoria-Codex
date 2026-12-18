package com.theoriacodex.domain.links

import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.source.SiteAddress
import com.theoriacodex.domain.source.SiteAddressParse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class TheoriaShareLinkTest {
    private val manga = SourceKey.parseOrThrow("custom_mihon_123")
    private val anime = SourceKey.parseOrThrow("custom_aniyomi_456")

    private val mangaLink = TheoriaShareLink.Series(
        source = manga,
        address = "/manga/one piece",
        title = "One Piece: Café & Co",
        entryAddress = "/chapter/2",
        entryNumber = 2f,
        page = 4,
        webUrl = "https://example.org/manga/one-piece",
    )
    private val mangaVector = "https://theoria.axor.dev/open/#v=1&t=series&src=custom_mihon_123" +
        "&addr=%2Fmanga%2Fone%20piece&title=One%20Piece%3A%20Caf%C3%A9%20%26%20Co&entry=%2Fchapter%2F2" +
        "&num=2&page=4&web=https%3A%2F%2Fexample.org%2Fmanga%2Fone-piece"

    private val animeLink = TheoriaShareLink.Series(
        source = anime,
        address = "/anime/frieren",
        title = "Frieren",
        entryAddress = "/ep/5",
        entryNumber = 5.5f,
        positionSeconds = 862,
    )
    private val animeVector = "https://theoria.axor.dev/open/#v=1&t=series&src=custom_aniyomi_456" +
        "&addr=%2Fanime%2Ffrieren&title=Frieren&entry=%2Fep%2F5&num=5.5&at=862"

    private val repoVector = "https://theoria.axor.dev/open/#v=1&t=repo" +
        "&url=https%3A%2F%2Fraw.githubusercontent.com%2Fkeiyoushi%2Fextensions%2Frepo"
    private val repoLink = TheoriaShareLink.ExtensionRepo("https://raw.githubusercontent.com/keiyoushi/extensions/repo")

    @Test
    fun `canonical vectors encode exactly and parse back (ADR 0240)`() {
        assertEquals(mangaVector, TheoriaShareLinks.encode(mangaLink))
        assertEquals(animeVector, TheoriaShareLinks.encode(animeLink))
        assertEquals(repoVector, TheoriaShareLinks.encode(repoLink))
        assertMatched(mangaLink, mangaVector)
        assertMatched(animeLink, animeVector)
        assertMatched(repoLink, repoVector)
    }

    @Test
    fun `repo urls are normalized to their stored address`() {
        val link = TheoriaShareLink.ExtensionRepo(" https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.min.json ")

        assertEquals(repoVector, TheoriaShareLinks.encode(link))
        assertMatched(repoLink, "https://theoria.axor.dev/open/#v=1&t=repo&url=https%3A%2F%2Fraw.githubusercontent.com%2Fkeiyoushi%2Fextensions%2Frepo%2F")
        assertMatched(repoLink, "https://theoria.axor.dev/open/#v=1&t=repo&url=HTTPS%3A%2F%2Fraw.githubusercontent.com%2Fkeiyoushi%2Fextensions%2Frepo")
    }

    @Test
    fun `a series is normalized for sharing so a link is always encodable (ADR 0240)`() {
        val normalized = TheoriaShareLinks.normalizeSeriesForShare(
            mangaLink.copy(title = " \u0007${"a".repeat(511)}\uD83D\uDE00", entryAddress = "/c\r1", webUrl = "javascript:alert(1)"),
        )

        assertEquals("a".repeat(511), normalized.title)
        assertNull(normalized.entryAddress)
        assertNull(normalized.webUrl)
        assertEquals("Series", TheoriaShareLinks.normalizeSeriesForShare(mangaLink.copy(title = "\n ")).title)
        assertEquals(mangaLink, TheoriaShareLinks.normalizeSeriesForShare(mangaLink))
    }

    @Test
    fun `encode drops optional fields that do not fit the series`() {
        val link = TheoriaShareLink.Series(
            source = anime,
            address = "a",
            title = "t",
            entryNumber = Float.NaN,
            page = 3,
            positionSeconds = -1,
            webUrl = "javascript:alert(1)",
        )
        val manga = TheoriaShareLink.Series(manga, "a", "t", entryNumber = -1f, page = 0, positionSeconds = 30)
        val base = "https://theoria.axor.dev/open/#v=1&t=series"

        assertEquals("$base&src=custom_aniyomi_456&addr=a&title=t", TheoriaShareLinks.encode(link))
        assertEquals("$base&src=custom_mihon_123&addr=a&title=t", TheoriaShareLinks.encode(manga))
    }

    @Test
    fun `encode rejects links the app could not open`() {
        listOf(
            TheoriaShareLink.Series(SourceKey.PIXIV, "a", "t"),
            TheoriaShareLink.Series(manga, " ", "t"),
            TheoriaShareLink.Series(manga, "a", ""),
            TheoriaShareLink.Series(manga, "a", "x".repeat(513)),
            TheoriaShareLink.Series(manga, "a", "t", entryAddress = ""),
            TheoriaShareLink.ExtensionRepo("ftp://example.org/repo"),
            TheoriaShareLink.ExtensionRepo("https://user@example.org/repo"),
            TheoriaShareLink.ExtensionRepo("http://example.org/repo"),
            TheoriaShareLink.Series(manga, "//evil.example/x", "t"),
            TheoriaShareLink.Series(manga, "@evil.example", "t"),
            TheoriaShareLink.Series(manga, "a\\b", "t"),
            TheoriaShareLink.Series(manga, "https://user@evil.example/x", "t"),
        ).forEach { link ->
            assertThrows(IllegalArgumentException::class.java) { TheoriaShareLinks.encode(link) }
        }
    }

    @Test
    fun `app scheme, query fallback, trailing slash and case-insensitive host all match`() {
        val params = mangaVector.substringAfter('#')

        listOf(
            "theoriacodex://open#$params",
            "theoriacodex://open/#$params",
            "theoriacodex://open?$params",
            "TheoriaCodex://OPEN?$params",
            "https://theoria.axor.dev/open#$params",
            "https://theoria.axor.dev/open/#$params",
            "HTTPS://Theoria.Axor.Dev/open?$params",
            "https://theoria.axor.dev/open?v=2#$params",
        ).forEach { assertMatched(mangaLink, it) }
    }

    @Test
    fun `other urls are not share links`() {
        listOf(
            "",
            "not a uri",
            "http://theoria.axor.dev/open#v=1&t=repo&url=https%3A%2F%2Fexample.org",
            "https://theoria.axor.dev.evil.example/open#v=1",
            "https://theoria.axor.dev:8443/open#v=1",
            "https://theoria.axor.dev/other#v=1",
            "https://theoria.axor.dev/open/extra#v=1",
            "https://www.pixiv.net/en/artworks/123",
            "https://danbooru.donmai.us/posts/1",
            "theoriacodex://pixiv-auth/callback?code=abc",
            "theoriacodex://series",
            "theoriacodex://open/series#v=1",
        ).forEach { assertEquals(it, TheoriaShareLinkParse.NotAShareLink, TheoriaShareLinks.parse(it)) }
    }

    @Test
    fun `newer versions and unknown types ask for an update (ADR 0240)`() {
        listOf(
            "v=2&t=series",
            "v=99999999999999999999999&t=repo",
            "v=2",
            "v=1&t=collection&id=7",
        ).forEach { assertEquals(it, TheoriaShareLinkParse.UnsupportedVersion, parseParams(it)) }
    }

    @Test
    fun `malformed or unsafe links are invalid`() {
        listOf(
            "",
            "t=series&src=custom_mihon_1&addr=a&title=t",
            "v=0&t=repo&url=https%3A%2F%2Fexample.org",
            "v=one&t=repo&url=https%3A%2F%2Fexample.org",
            "v=1",
            "v=1&t=%20",
            "v=1&t=repo",
            "v=1&t=repo&url=javascript%3Aalert(1)",
            "v=1&t=repo&url=https%3A%2F%2Fuser%40example.org",
            "v=1&t=repo&url=https%3A%2F%2F",
            "v=1&v=1&t=repo&url=https%3A%2F%2Fexample.org",
            "v=1&t=series&src=PIXIV&addr=a&title=t",
            "v=1&t=series&src=custom_mihon_x&addr=a&title=t",
            "v=1&t=series&src=custom_mihon_1&title=t",
            "v=1&t=series&src=custom_mihon_1&addr=a&title=%20",
            "v=1&t=series&src=custom_mihon_1&addr=a&title=a%2",
            "v=1&t=series&src=custom_mihon_1&addr=a&title=a%00b",
            "v=1&t=series&src=custom_mihon_1&addr=a&title=a%7Fb",
            "v=1&t=series&src=custom_mihon_1&addr=a&title=${"x".repeat(513)}",
            "v=1&t=series&src=custom_mihon_1&addr=${"x".repeat(2049)}&title=t",
            "v=1&t=series&src=custom_mihon_1&addr=a&title=t&entry=",
            "v=1&t=series&src=custom_mihon_1&addr=a&title=t&entry=%0A",
            "v=1&t=series&src=custom_mihon_1&addr=a&title=t&entry=%2Fs1%0D%2Fe1",
            "v=1&t=series&src=custom_mihon_1&addr=a&title=t&num=-1",
            "v=1&t=series&src=custom_mihon_1&addr=a&title=t&num=NaN",
            "v=1&t=series&src=custom_mihon_1&addr=a&title=t&num=1e3",
            "v=1&t=series&src=custom_mihon_1&addr=a&title=t&page=0",
            "v=1&t=series&src=custom_mihon_1&addr=a&title=t&page=100001",
            "v=1&t=series&src=custom_aniyomi_1&addr=a&title=t&at=86401",
            "v=1&t=series&src=custom_aniyomi_1&addr=a&title=t&at=-5",
            "v=1&t=repo&url=http%3A%2F%2Fexample.org%2Frepo",
            "v=1&t=series&src=custom_mihon_${"1".repeat(90)}&addr=a&title=t",
            "v=1&t=series&src=custom_mihon_1&addr=%2F%2Fevil.example%2Fx&title=t",
            "v=1&t=series&src=custom_mihon_1&addr=%40evil.example&title=t",
            "v=1&t=series&src=custom_mihon_1&addr=a%5Cb&title=t",
            "v=1&t=series&src=custom_mihon_1&addr=ftp%3A%2F%2Fexample.org%2Fx&title=t",
            "v=1&t=series&src=custom_mihon_1&addr=https%3A%2F%2Fuser%40evil.example%2Fx&title=t",
            "v=1&t=repo&url=https%3A%2F%2Fb%C3%BCcher.example%2Frepo",
        ).forEach { assertEquals(it, TheoriaShareLinkParse.Invalid, parseParams(it)) }
    }

    @Test
    fun `an entry address keeps the line feed that joins a season to its episode (ADR 0240)`() {
        val seasonal = TheoriaShareLink.Series(anime, "/anime/1", "Anime", "/s2\n/e1", 1f, positionSeconds = 90)

        assertEquals(seasonal, TheoriaShareLinks.normalizeSeriesForShare(seasonal))
        assertEquals(TheoriaShareLinkParse.Matched(seasonal), TheoriaShareLinks.parse(TheoriaShareLinks.encode(seasonal)))
    }

    @Test
    fun `positions for the other kind, bad web links and unknown keys are ignored`() {
        assertMatched(
            TheoriaShareLink.Series(manga, "a b", "t", page = 100_000),
            parseUri("v=1&t=series&src=custom_mihon_123&addr=a+b&title=t&page=100000&at=x&web=javascript%3Ax&future=1"),
        )
        assertMatched(
            TheoriaShareLink.Series(anime, "a", "t", positionSeconds = 0, webUrl = "http://example.org/a"),
            parseUri("v=1&t=series&src=custom_aniyomi_456&addr=a&title=t&page=-3&at=0&web=http%3A%2F%2Fexample.org%2Fa"),
        )
    }

    @Test
    fun `unknown keys are skipped without validating their values (ADR 0240)`() {
        assertMatched(
            TheoriaShareLink.Series(manga, "https://example.org/m/1", "t"),
            parseUri("v=1&t=series&src=custom_mihon_123&addr=https%3A%2F%2Fexample.org%2Fm%2F1&title=t&next=%E0%A4&next=%00&bad%=%"),
        )
    }

    @Test
    fun `a relative address may carry a web address after its path (ADR 0240)`() {
        assertMatched(
            TheoriaShareLink.Series(manga, "/series?ref=https://example.test", "t"),
            parseUri("v=1&t=series&src=custom_mihon_123&addr=%2Fseries%3Fref%3Dhttps%3A%2F%2Fexample.test&title=t"),
        )
    }

    private fun parseParams(params: String): TheoriaShareLinkParse = TheoriaShareLinks.parse(parseUri(params))

    private fun parseUri(params: String): String = "https://theoria.axor.dev/open/#$params"

    @Test
    fun `a custom site link carries only its canonical https address (ADR 0243)`() {
        val address = (SiteAddress.parse("https://Booru.Example.org:8443/sub/posts?page=2&api_key=secret") as SiteAddressParse.Valid).address
        val vector = "https://theoria.axor.dev/open/#v=1&t=site&url=https%3A%2F%2Fbooru.example.org%3A8443%2Fsub"

        assertEquals(vector, TheoriaShareLinks.encode(TheoriaShareLink.CustomSite(address)))
        assertMatched(TheoriaShareLink.CustomSite(address), vector)
        assertMatched(TheoriaShareLink.CustomSite(address), "theoriacodex://open/#v=1&t=site&url=https%3A%2F%2Fbooru.example.org%3A8443%2Fsub&key=x&user=y&ua=z")
        listOf(
            "booru.example.org",
            "http%3A%2F%2Fbooru.example.org",
            "https%3A%2F%2Fme%40booru.example.org",
            "https%3A%2F%2F%5B%3A%3A1%5D",
            "https%3A%2F%2Fbooru.example.org%0A",
            "https%3A%2F%2Fbooru.example.org%2Fa%C2%85b",
            "",
        ).forEach { assertEquals(it, TheoriaShareLinkParse.Invalid, parseParams("v=1&t=site&url=$it")) }
        assertEquals(TheoriaShareLinkParse.UnsupportedVersion, parseParams("v=2&t=site&url=https%3A%2F%2Fbooru.example.org"))
        assertEquals(vector, TheoriaShareLinks.customSiteShareUrl("https://booru.example.org:8443/sub"))
        assertNull(TheoriaShareLinks.customSiteShareUrl("https://booru.example.org/a\u0085b"))
    }

    @Test
    fun `shared titles lose direction overrides as well as control characters (ADR 0243)`() {
        assertEquals("a b", TheoriaShareLinks.normalizeSeriesForShare(mangaLink.copy(title = "a\u202Eb\u2066")).title)
    }

    private fun assertMatched(expected: TheoriaShareLink, uri: String) {
        assertEquals(uri, TheoriaShareLinkParse.Matched(expected), TheoriaShareLinks.parse(uri))
    }
}
