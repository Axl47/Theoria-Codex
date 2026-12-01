package com.theoriacodex.app.update

import android.content.Context
import android.content.ContextWrapper
import com.theoriacodex.sources.http.SourceByteRange
import com.theoriacodex.sources.http.SourceByteResponse
import com.theoriacodex.sources.http.SourceHttpClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope

internal class FakeUpdateStateStore : UpdateStateStore {
    var snapshot = UpdateStateSnapshot()
    var transactionCount = 0
    var failWrites = false
    var failedWrites = 0
    var beforeWrite: suspend () -> Unit = {}
    var onTransform: (Job, UpdateStateSnapshot, UpdateStateSnapshot) -> Unit = { _, _, _ -> }
    var duringWrite: suspend () -> Unit = {}
    var afterWrite: (UpdateStateSnapshot, UpdateStateSnapshot) -> Unit = { _, _ -> }
    var afterRead: () -> Unit = {}
    private val writing = Mutex()

    override suspend fun snapshot(): UpdateStateSnapshot = writing.withLock { snapshot }.also { afterRead() }

    override suspend fun update(transform: (UpdateStateSnapshot) -> UpdateStateSnapshot) {
        beforeWrite()
        writing.withLock {
            if (failWrites) {
                failedWrites += 1
                throw IOException("Update state could not be written")
            }
            transactionCount += 1
            val before = snapshot
            val next = transform(before)
            onTransform(currentCoroutineContext().job, before, next)
            withContext(NonCancellable) { duringWrite() }
            snapshot = next
            afterWrite(before, next)
        }
    }
}

internal class FilesContext(private val root: File) : ContextWrapper(null) {
    override fun getFilesDir(): File = root
}

internal fun File.updateFiles(): List<String> = resolve("theoria_codex/updates").list().orEmpty().sorted()

internal fun File.updateFile(name: String): File =
    resolve("theoria_codex/updates").apply { mkdirs() }.resolve(name)

internal fun apkBytes(release: RemoteUpdate) = "apk ${release.releaseId} ${release.versionCode}"

internal val writingTransport = ApkTransport { release, target, _ -> target.writeText(apkBytes(release)) }

internal class FakeValidator : ApkValidator {
    val inspected = mutableListOf<File>()
    var rejection: String? = null
    var beforeAnswer: suspend () -> Unit = {}

    override suspend fun validate(apkFile: File, expectedVersionCode: Int): Result<Unit> {
        inspected += apkFile
        beforeAnswer()
        val reason = rejection ?: "Downloaded update is invalid".takeUnless { apkFile.isFile }
        return reason?.let { Result.failure(IOException(it)) } ?: Result.success(Unit)
    }
}

internal class SteppedDispatcher : CoroutineDispatcher() {
    private val tasks = ArrayDeque<Runnable>()
    val isIdle: Boolean get() = tasks.isEmpty()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        tasks.add(block)
    }

    fun step() = tasks.removeFirst().run()

    fun drain() {
        while (!isIdle) step()
    }
}

internal class FakeInstaller : ApkInstaller {
    var presentable = true
    var permitted = true
    var launchFailure: Throwable? = null
    var settingsFailure: Throwable? = null
    var onLaunch: (File) -> Unit = {}
    var onCanPresent: () -> Unit = {}
    val launched = mutableListOf<File>()
    var prepared = 0
    var settingsOpened = 0

    override fun canPresent(): Boolean {
        onCanPresent()
        return presentable
    }

    override fun hasInstallPermission(): Boolean = permitted

    override fun prepareInstaller(apkFile: File): () -> Unit {
        prepared += 1
        return {
            onLaunch(apkFile)
            launchFailure?.let { throw it }
            launched += apkFile
        }
    }

    override fun openPermissionSettings() {
        settingsFailure?.let { throw it }
        settingsOpened += 1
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
    files: File,
    transport: ApkTransport = writingTransport,
    validator: ApkValidator = FakeValidator(),
    io: CoroutineContext? = null,
    move: (File, File) -> Unit = ::moveAtomically,
): AppUpdater {
    val context = FilesContext(files)
    val dispatcher: CoroutineContext = checkNotNull(scope.coroutineContext[ContinuationInterceptor])
    return AppUpdater(
        context = context,
        feedClient = feedClient,
        downloadManager = ApkDownloadManager(context, LEGACY_APK, transport, io = io ?: dispatcher, move = move),
        validator = validator,
        stateStore = stateStore,
        scope = scope,
        installedVersionCodeProvider = installedVersionCode,
        nowProvider = nowProvider,
        io = io ?: dispatcher,
        main = dispatcher,
    )
}

internal const val LEGACY_APK = "theoria-codex-main.apk"

internal suspend fun AppUpdater.installAndAwait(key: UpdateKey, installer: ApkInstaller): Boolean =
    coroutineScope { install(key, installer, this) }

internal class UpdateHarness(val files: File) {
    val feed = ScriptedFeed()
    val store = FakeUpdateStateStore()
    val validator = FakeValidator()
    val installer = FakeInstaller()
    val transfers = mutableListOf<RemoteUpdate>()
    var transport = ApkTransport { release, target, _ ->
        transfers += release
        target.writeText(apkBytes(release))
    }
    var installed = 10
    val installedAnswers = ArrayDeque<Int>()
    var onPublish: () -> Unit = {}
    var now = 1_000_000L
    val release = sampleRemote(releaseId = 100L, versionCode = 11)
    val newer = sampleRemote(releaseId = 101L, versionCode = 12)

    fun updater(scope: CoroutineScope, io: CoroutineContext? = null) = testUpdater(
        scope = scope,
        feedClient = feed,
        stateStore = store,
        nowProvider = { now },
        installedVersionCode = { installedAnswers.removeFirstOrNull() ?: installed },
        files = files,
        transport = { release, target, onProgress -> transport.fetch(release, target, onProgress) },
        validator = validator,
        io = io,
        move = { staged, target ->
            onPublish()
            moveAtomically(staged, target)
        },
    )

    fun publish(vararg releases: RemoteUpdate) {
        feed.serve(*releases)
        store.snapshot = store.snapshot.copy(releaseFeedCache = ReleaseFeedCache(releases.toList()))
    }

    fun apk(release: RemoteUpdate): File = files.updateFile(apkName(release))

    fun apkName(release: RemoteUpdate) = "update-${release.releaseId}-${release.versionCode}.apk"

    fun pendingTarget(): UpdateKey? {
        val releaseId = store.snapshot.pendingInstallReleaseId ?: return null
        return UpdateKey(releaseId, checkNotNull(store.snapshot.pendingInstallVersionCode))
    }
}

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
