package com.theoriacodex.app.update

import android.content.Context
import android.content.ContextWrapper
import com.theoriacodex.sources.http.SourceByteRange
import com.theoriacodex.sources.http.SourceByteResponse
import com.theoriacodex.sources.http.SourceHttpClient
import java.io.File
import kotlinx.coroutines.CoroutineScope

internal class FakeUpdateStateStore : UpdateStateStore {
    var snapshot = UpdateStateSnapshot()
    var transactionCount = 0

    override suspend fun snapshot(): UpdateStateSnapshot = snapshot

    override suspend fun update(transform: (UpdateStateSnapshot) -> UpdateStateSnapshot) {
        transactionCount += 1
        snapshot = transform(snapshot)
    }
}

internal class ScriptedFeed : UpdateFeedClient {
    val etags = mutableListOf<String?>()
    val queued = ArrayDeque<suspend () -> ReleaseFeedResponse>()
    var answer: suspend () -> ReleaseFeedResponse = { ReleaseFeedResponse.Releases(emptyList(), etag = null) }
    val calls: Int get() = etags.size

    fun serve(vararg releases: RemoteUpdate, etag: String? = null) {
        answer = { ReleaseFeedResponse.Releases(releases.toList(), etag) }
    }

    override suspend fun fetchReleases(etag: String?): ReleaseFeedResponse {
        etags += etag
        return (queued.removeFirstOrNull() ?: answer)()
    }
}

internal fun sampleRemote(releaseId: Long, versionCode: Int, publishedAtEpochMs: Long? = null) = RemoteUpdate(
    releaseId = releaseId,
    tagName = "v0.0.$versionCode",
    versionCode = versionCode,
    commitShaShort = "abc1234",
    assetDownloadUrl = "https://example.com/theoria-codex-main.apk",
    assetSizeBytes = 123L,
    publishedAtEpochMs = publishedAtEpochMs,
)

internal fun testUpdater(
    scope: CoroutineScope,
    feedClient: UpdateFeedClient,
    stateStore: UpdateStateStore,
    nowProvider: () -> Long,
    installedVersionCode: () -> Int,
    context: Context = ContextWrapper(null),
    installer: ApkInstaller = object : ApkInstaller {
        override fun launchInstaller(apkFile: File): Result<Unit> = Result.success(Unit)
    },
) = AppUpdater(
    context = context,
    feedClient = feedClient,
    downloadManager = ApkDownloadManager(context, outputFileName = "theoria-codex-main.apk"),
    validator = ApkUpdateValidator(context),
    installer = installer,
    stateStore = stateStore,
    scope = scope,
    installedVersionCodeProvider = installedVersionCode,
    nowProvider = nowProvider,
)

internal const val FIRST_PAGE = "https://api.github.com/repos/owner/repo/releases?per_page=50&page=1"

internal class PagedHttp(private val pages: Map<String, suspend () -> SourceByteResponse>) : SourceHttpClient {
    val urls = mutableListOf<String>()
    val headers = mutableListOf<Map<String, String>>()

    override suspend fun get(url: String, query: Map<String, String>, headers: Map<String, String>) =
        error("bounded bytes expected")

    override suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String>) =
        error("unexpected POST")

    override suspend fun getBytes(
        url: String,
        query: Map<String, String>,
        headers: Map<String, String>,
        range: SourceByteRange?,
        maxBodyBytes: Int,
    ): SourceByteResponse {
        check(maxBodyBytes == 4 * 1024 * 1024) { "release list cap changed to $maxBodyBytes" }
        urls += url
        this.headers += headers
        return pages.getValue(url)()
    }
}

internal fun page(status: Int, body: String = "", vararg headers: Pair<String, String>) =
    SourceByteResponse(status, body.toByteArray(), headers.associate { (name, value) -> name to listOf(value) })

internal fun releaseJson(id: Long, tag: String) =
    """{"id":$id,"tag_name":"$tag","target_commitish":"abcdef0","draft":false,"prerelease":true,""" +
        """"published_at":"2026-02-24T20:00:00Z","assets":[{"name":"app.apk","browser_download_url":"https://example.test/$id.apk","size":1}]}"""
