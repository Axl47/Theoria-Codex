package com.theoriacodex.app.update

import java.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReleaseFeedClientTest {
    @Test
    fun `releases are read from the API origin the build names (ADR 0237)`() = runTest {
        val url = "http://127.0.0.1:8765/repos/owner/repo/releases?per_page=50&page=1"
        val http = PagedHttp(mapOf(url to { page(200, "[]") }))

        client(http, "http://127.0.0.1:8765").fetchReleases(etag = null)

        assertEquals(listOf(url), http.urls)
    }

    @Test
    fun `tag parser extracts version code from semver tag`() {
        val parsed = MainReleaseTagParser.parse(
            tagName = "v0.1.11",
            fallbackCommitSha = "1234567890abcdef1234567890abcdef12345678",
        )

        checkNotNull(parsed)
        assertEquals(1_500_000_111, parsed.versionCode)
        assertEquals("1234567", parsed.commitShaShort)
    }

    @Test
    fun `tag parser rejects malformed tags`() {
        assertNull(MainReleaseTagParser.parse("1.2.3"))
        assertNull(MainReleaseTagParser.parse("v1.2"))
        assertNull(MainReleaseTagParser.parse("v1.100.2"))
    }

    @Test
    fun `release parser picks newest prerelease with fixed asset`() {
        val json = mixedReleaseJson()

        val remote = GitHubReleaseFeedClient.parseMainPrereleaseHistory(
            jsonBody = json,
            assetName = "theoria-codex-main.apk",
        ).firstOrNull()

        checkNotNull(remote)
        assertEquals(2L, remote.releaseId)
        assertEquals(1_500_010_031, remote.versionCode)
        assertEquals("bbbbbbb", remote.commitShaShort)
        assertEquals("https://example.com/b.apk", remote.assetDownloadUrl)
        assertEquals(456L, remote.assetSizeBytes)
        assertEquals("Main build vc12031 (bbbbbbb)", remote.releaseName)
        assertNotNull(remote.publishedAtEpochMs)
        assertEquals(2, remote.changelogSections.size)
        assertEquals("Highlights", remote.changelogSections[0].title)
        assertEquals("Improved startup updater prompt", remote.changelogSections[0].bullets.first())
        assertEquals("Fixes", remote.changelogSections[1].title)
        assertEquals("Fixed 404 release URL edge case", remote.changelogSections[1].bullets.first())
    }

    @Test
    fun `release history parser returns sorted prerelease history`() {
        val json = releaseHistoryJson()

        val history = GitHubReleaseFeedClient.parseMainPrereleaseHistory(
            jsonBody = json,
            assetName = "theoria-codex-main.apk",
        )

        assertEquals(2, history.size)
        assertEquals(11L, history[0].releaseId)
        assertEquals(1_500_010_009, history[0].versionCode)
        assertEquals(10L, history[1].releaseId)
        assertEquals(1_500_010_008, history[1].versionCode)
    }

    @Test
    fun `release parser returns null when fixed asset missing`() {
        val json =
            """
            [
              {
                "id": 1,
                "tag_name": "v1.0.30",
                "target_commitish": "aaaaaaa",
                "draft": false,
                "prerelease": true,
                "published_at": "2026-02-24T20:00:00Z",
                "assets": [
                  {
                    "name": "other.apk",
                    "browser_download_url": "https://example.com/other.apk"
                  }
                ]
              }
            ]
            """.trimIndent()

        val remote = GitHubReleaseFeedClient.parseMainPrereleaseHistory(
            jsonBody = json,
            assetName = "theoria-codex-main.apk",
        ).firstOrNull()

        assertNull(remote)
    }

    @Test
    fun `release parser accepts semver tag naming`() {
        val json =
            """
            [
              {
                "id": 88,
                "tag_name": "v0.1.11",
                "target_commitish": "89abcdef0123456789abcdef0123456789abcdef",
                "draft": false,
                "prerelease": true,
                "published_at": "2026-02-25T20:00:00Z",
                "assets": [
                  {
                    "name": "theoria-codex-main.apk",
                    "browser_download_url": "https://example.com/main.apk",
                    "size": 777
                  }
                ]
              }
            ]
            """.trimIndent()

        val remote = GitHubReleaseFeedClient.parseMainPrereleaseHistory(
            jsonBody = json,
            assetName = "theoria-codex-main.apk",
        ).firstOrNull()

        checkNotNull(remote)
        assertEquals(88L, remote.releaseId)
        assertEquals(1_500_000_111, remote.versionCode)
        assertEquals("89abcde", remote.commitShaShort)
        assertEquals("https://example.com/main.apk", remote.assetDownloadUrl)
    }

    @Test
    fun `release parser skips a malformed release or asset and keeps the good release`() {
        val json = """
            [
              "not a release",
              {"id": {"bad": true}, "tag_name": "v1.0.10", "target_commitish": "ccccccc", "draft": false, "prerelease": true},
              {
                "id": 11,
                "tag_name": "v1.0.9",
                "target_commitish": "bbbbbbb",
                "draft": false,
                "prerelease": true,
                "assets": [
                  7,
                  {"name": "theoria-codex-main.apk", "size": "not a size"},
                  {"name": "theoria-codex-main.apk", "browser_download_url": "https://example.com/11.apk", "size": 101}
                ]
              }
            ]
        """.trimIndent()

        val history = GitHubReleaseFeedClient.parseMainPrereleaseHistory(json, "theoria-codex-main.apk")

        assertEquals(listOf(11L), history.map { it.releaseId })
        assertEquals("https://example.com/11.apk", history.single().assetDownloadUrl)
    }

    @Test
    fun `a malformed list envelope fails while an empty list is a valid answer (ADR 0237)`() {
        assertThrows(IOException::class.java) { GitHubReleaseFeedClient.parseMainPrereleaseHistory("{}", "app.apk") }
        assertThrows(SerializationException::class.java) { GitHubReleaseFeedClient.parseMainPrereleaseHistory("[", "app.apk") }
        assertEquals(emptyList<RemoteUpdate>(), GitHubReleaseFeedClient.parseMainPrereleaseHistory("[]", "app.apk"))
    }

    @Test
    fun `the first page is asked for with the cached ETag and answers 304 or a fresh list with its ETag (ADR 0237)`() = runTest {
        val notModified = PagedHttp(mapOf(FIRST_PAGE to { page(304) }))
        assertEquals(ReleaseFeedResponse.NotModified, client(notModified).fetchReleases("\"v1\""))
        assertEquals("\"v1\"", notModified.headers.single()["If-None-Match"])

        val fresh = PagedHttp(mapOf(FIRST_PAGE to { page(200, "[${releaseJson(5L, "v1.0.5")}]", "ETag" to "\"v2\"") }))
        val answer = client(fresh).fetchReleases(etag = null) as ReleaseFeedResponse.Releases
        assertEquals(listOf(5L), answer.releases.map { it.releaseId })
        assertEquals("\"v2\"", answer.etag)
        assertFalse("If-None-Match" in fresh.headers.single())
    }

    @Test
    fun `403 and 429 report the server's retry hints and count the reset only once the quota is spent (ADR 0237)`() = runTest {
        val spent = PagedHttp(
            mapOf(FIRST_PAGE to { page(403, "", "Retry-After" to "120", "X-RateLimit-Remaining" to "0", "X-RateLimit-Reset" to "1800000000") }),
        )
        assertEquals(ReleaseFeedResponse.Throttled(120L, 1_800_000_000L), client(spent).fetchReleases(null))

        val secondary = PagedHttp(mapOf(FIRST_PAGE to { page(429, "", "X-RateLimit-Remaining" to "12", "X-RateLimit-Reset" to "1800000000") }))
        assertEquals(ReleaseFeedResponse.Throttled(null, null), client(secondary).fetchReleases(null))
    }

    @Test
    fun `a crowded first page is followed to the first page with an app release and drops the page-one ETag (ADR 0237)`() = runTest {
        val second = "https://api.github.com/repositories/1/releases?per_page=50&page=2"
        val third = "https://api.github.com/repositories/1/releases?per_page=50&page=3"
        val http = PagedHttp(
            mapOf(
                FIRST_PAGE to { page(200, "[${releaseJson(1L, "models-vision-1")}]", "ETag" to "\"p1\"", "Link" to "<$second>; rel=\"next\", <$third>; rel=\"last\"") },
                second to { page(200, "[${releaseJson(2L, "v1.0.2")}]", "Link" to "<$third>; rel=\"next\"") },
            ),
        )

        val answer = client(http).fetchReleases("\"p1\"")

        assertEquals(ReleaseFeedResponse.Releases(listOf(sampleRelease(2L, "v1.0.2")), etag = null), answer)
        assertEquals(listOf(FIRST_PAGE, second), http.urls)
        assertFalse("If-None-Match" in http.headers[1])
    }

    @Test
    fun `a crowded search that reaches the end of the list is a complete empty answer (ADR 0237)`() = runTest {
        val second = "https://api.github.com/repositories/1/releases?per_page=50&page=2"
        val http = PagedHttp(
            mapOf(
                FIRST_PAGE to { page(200, "[${releaseJson(1L, "models-vision-1")}]", "ETag" to "\"p1\"", "Link" to "<$second>; rel=\"next\"") },
                second to { page(200, "[${releaseJson(2L, "models-vision-2")}]") },
            ),
        )

        assertEquals(ReleaseFeedResponse.Releases(emptyList(), etag = null), client(http).fetchReleases(null))
    }

    @Test
    fun `a next page on another origin fails instead of caching an empty answer (ADR 0237)`() = runTest {
        val http = PagedHttp(
            mapOf(FIRST_PAGE to { page(200, "[${releaseJson(1L, "models-vision-1")}]", "Link" to "<https://evil.test/releases?page=2>; rel=\"next\"") }),
        )

        assertThrows(IOException::class.java) { runBlocking { client(http).fetchReleases(null) } }
        assertEquals(listOf(FIRST_PAGE), http.urls)
    }

    @Test
    fun `changelog parser falls back to generic section when headings missing`() {
        val sections = ReleaseChangelogParser.parse(
            """
            Startup update prompt now asks for confirmation.
            Added remind-later behavior.
            """.trimIndent()
        )

        assertEquals(1, sections.size)
        assertEquals("Changelog", sections.first().title)
        assertTrue(sections.first().bullets.isNotEmpty())
    }

    @Test
    fun `changelog parser skips empty sections with none placeholder`() {
        val sections = ReleaseChangelogParser.parse(
            """
            ## Improvements
            - None in this build.

            ## Fixes
            - Fixed crash when retrying update
            """.trimIndent()
        )

        assertEquals(1, sections.size)
        assertEquals("Fixes", sections.first().title)
        assertEquals("Fixed crash when retrying update", sections.first().bullets.first())
    }

    private fun client(http: PagedHttp, origin: String = "https://api.github.com") =
        GitHubReleaseFeedClient("owner", "repo", "app.apk", origin, http)

    private fun sampleRelease(id: Long, tag: String) = RemoteUpdate(
        releaseId = id,
        tagName = tag,
        versionCode = checkNotNull(MainReleaseTagParser.parse(tag)).versionCode,
        commitShaShort = "abcdef0",
        assetDownloadUrl = "https://example.test/$id.apk",
        assetSizeBytes = 1L,
        publishedAtEpochMs = 1_771_963_200_000L,
    )

    private fun mixedReleaseJson(): String =
        """
        [
          {
            "id": 1,
            "tag_name": "v1.0.30",
            "target_commitish": "aaaaaaa",
            "draft": false,
            "prerelease": true,
            "published_at": "2026-02-24T20:00:00Z",
            "assets": [
              {
                "name": "theoria-codex-main.apk",
                "browser_download_url": "https://example.com/a.apk",
                "size": 123
              }
            ]
          },
          {
            "id": 2,
            "name": "Main build vc12031 (bbbbbbb)",
            "tag_name": "v1.0.31",
            "target_commitish": "bbbbbbb",
            "draft": false,
            "prerelease": true,
            "published_at": "2026-02-25T20:00:00Z",
            "body": "## Highlights\n- Improved startup updater prompt\n\n## Fixes\n- Fixed 404 release URL edge case",
            "assets": [
              {
                "name": "theoria-codex-main.apk",
                "browser_download_url": "https://example.com/b.apk",
                "size": 456
              }
            ]
          },
          {
            "id": 3,
            "tag_name": "v1.0.32",
            "target_commitish": "ccccccc",
            "draft": false,
            "prerelease": false,
            "published_at": "2026-02-26T20:00:00Z",
            "assets": [
              {
                "name": "theoria-codex-main.apk",
                "browser_download_url": "https://example.com/c.apk",
                "size": 789
              }
            ]
          }
        ]
        """.trimIndent()


    private fun releaseHistoryJson(): String =
        """
        [
          {
            "id": 10,
            "name": "Main Build vc100...8",
            "tag_name": "v1.0.8",
            "target_commitish": "aaaaaaa",
            "draft": false,
            "prerelease": true,
            "published_at": "2026-02-20T20:00:00Z",
            "body": "## Fixes\n- Older fix",
            "assets": [
              {
                "name": "theoria-codex-main.apk",
                "browser_download_url": "https://example.com/10.apk",
                "size": 100
              }
            ]
          },
          {
            "id": 11,
            "name": "Main Build vc100...9",
            "tag_name": "v1.0.9",
            "target_commitish": "bbbbbbb",
            "draft": false,
            "prerelease": true,
            "published_at": "2026-02-21T20:00:00Z",
            "body": "## New\n- Added X",
            "assets": [
              {
                "name": "theoria-codex-main.apk",
                "browser_download_url": "https://example.com/11.apk",
                "size": 101
              }
            ]
          },
          {
            "id": 12,
            "name": "Main Build vc101...0",
            "tag_name": "v1.0.10",
            "target_commitish": "ccccccc",
            "draft": true,
            "prerelease": true,
            "published_at": "2026-02-22T20:00:00Z",
            "assets": [
              {
                "name": "theoria-codex-main.apk",
                "browser_download_url": "https://example.com/12.apk",
                "size": 102
              }
            ]
          }
        ]
        """.trimIndent()
}
