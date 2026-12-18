package com.theoriacodex.app.update

import com.theoriacodex.data.repository.checkDocumentDepth
import com.theoriacodex.data.repository.decodeDocumentUtf8
import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.data.storage.decodeEachOrSkip
import com.theoriacodex.sources.http.SourceByteResponse
import com.theoriacodex.sources.http.SourceHttpClient
import com.theoriacodex.sources.http.header
import com.theoriacodex.sources.http.retryAfterMs
import java.io.IOException
import java.net.URI
import java.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement

class GitHubReleaseFeedClient(
    private val owner: String,
    private val repo: String,
    private val assetName: String,
    private val apiBaseUrl: String,
    private val httpClient: SourceHttpClient,
) : UpdateFeedClient {
    override suspend fun fetchReleases(etag: String?): ReleaseFeedResponse {
        var url = "$apiBaseUrl/repos/$owner/$repo/releases?per_page=$PAGE_SIZE&page=1"
        var firstPage = true
        while (true) {
            val validator = etag.takeIf { firstPage }
            val response = httpClient.getBytes(url = url, headers = requestHeaders(validator), maxBodyBytes = MAX_BODY_BYTES)
            when (response.statusCode) {
                HTTP_NOT_MODIFIED -> if (firstPage) return ReleaseFeedResponse.NotModified
                HTTP_FORBIDDEN, HTTP_TOO_MANY_REQUESTS -> return response.throttled()
            }
            if (response.statusCode !in HTTP_OK_RANGE) throw IOException("GitHub update check failed (${response.statusCode})")
            val body = decodeDocumentUtf8(response.body)
            checkDocumentDepth(body)
            val releases = parseMainPrereleaseHistory(body, assetName)
            val next = nextPageUrl(response.headers.header("Link"))
            if (releases.isNotEmpty() || next == null) {
                return ReleaseFeedResponse.Releases(releases, etag = response.headers.header("ETag").takeIf { firstPage })
            }
            if (!sameOrigin(next, url)) throw IOException("GitHub linked the next release page to another origin")
            url = next
            firstPage = false
        }
    }

    private fun requestHeaders(validator: String?): Map<String, String> = buildMap {
        put("Accept", "application/vnd.github+json")
        put("User-Agent", "TheoriaCodexUpdater")
        validator?.let { put("If-None-Match", it) }
    }

    private fun SourceByteResponse.throttled() = ReleaseFeedResponse.Throttled(
        retryAfterSeconds = headers.retryAfterMs(System.currentTimeMillis())?.div(MILLIS_PER_SECOND),
        resetEpochSeconds = headers.header("X-RateLimit-Reset")?.trim()?.toLongOrNull()
            ?.takeIf { headers.header("X-RateLimit-Remaining")?.trim() == "0" },
    )

    companion object {
        private const val PAGE_SIZE = 50
        private const val MILLIS_PER_SECOND = 1_000L
        private const val MAX_BODY_BYTES = 4 * 1024 * 1024
        private const val HTTP_NOT_MODIFIED = 304
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private val HTTP_OK_RANGE = 200..299
        private val nextLink = Regex("""<([^>]+)>\s*;\s*rel="next"""")

        internal fun nextPageUrl(link: String?): String? = link?.let { nextLink.find(it)?.groupValues?.get(1) }

        internal fun sameOrigin(url: String, requestUrl: String): Boolean =
            runCatching { URI(url).origin() == URI(requestUrl).origin() }.getOrDefault(false)

        private fun URI.origin() = Triple(scheme?.lowercase(), host?.lowercase(), port)

        internal fun parseMainPrereleaseHistory(
            jsonBody: String,
            assetName: String,
        ): List<RemoteUpdate> {
            val entries = DurableJson.parseToJsonElement(jsonBody) as? JsonArray
                ?: throw IOException("GitHub release list is not a JSON array")

            return entries.decodeEachOrSkip<GitHubRelease>().mapNotNull { release ->
                if (release.draft || !release.prerelease) return@mapNotNull null

                val tagName = release.tagName.trim()
                val parsedTag = MainReleaseTagParser.parse(
                    tagName = tagName,
                    fallbackCommitSha = release.targetCommitish.trim(),
                ) ?: return@mapNotNull null

                val publishedEpoch = runCatching { Instant.parse(release.publishedAt.trim()).toEpochMilli() }.getOrElse { 0L }

                val asset = release.assets.decodeEachOrSkip<GitHubReleaseAsset>().firstOrNull { it.name?.trim() == assetName } ?: return@mapNotNull null
                val downloadUrl = asset.browserDownloadUrl.trim()
                if (downloadUrl.isBlank()) return@mapNotNull null

                val releaseId = release.id ?: return@mapNotNull null
                RemoteUpdate(
                    releaseId = releaseId,
                    tagName = tagName,
                    versionCode = parsedTag.versionCode,
                    commitShaShort = parsedTag.commitShaShort,
                    assetDownloadUrl = downloadUrl,
                    assetSizeBytes = asset.size,
                    releaseName = release.name?.trim()?.takeIf { it.isNotBlank() },
                    publishedAtEpochMs = publishedEpoch.takeIf { it > 0L },
                    changelogMarkdown = release.body.orEmpty(),
                )
            }.sortedWith(newestReleaseFirst)
        }
    }
}

@Serializable
private class GitHubRelease(
    @SerialName("id")
    val id: Long? = null,
    @SerialName("draft")
    val draft: Boolean = true,
    @SerialName("prerelease")
    val prerelease: Boolean = false,
    @SerialName("tag_name")
    val tagName: String = "",
    @SerialName("target_commitish")
    val targetCommitish: String = "",
    @SerialName("published_at")
    val publishedAt: String = "",
    @SerialName("name")
    val name: String? = null,
    @SerialName("body")
    val body: String? = null,
    @SerialName("assets")
    val assets: List<JsonElement> = emptyList(),
)

@Serializable
private class GitHubReleaseAsset(
    @SerialName("name")
    val name: String? = null,
    @SerialName("browser_download_url")
    val browserDownloadUrl: String = "",
    @SerialName("size")
    val size: Long? = null,
)
