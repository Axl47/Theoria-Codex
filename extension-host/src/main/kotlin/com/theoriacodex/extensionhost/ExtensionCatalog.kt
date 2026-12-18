package com.theoriacodex.extensionhost

import com.theoriacodex.domain.coroutines.runCatchingPreservingCancellation
import com.theoriacodex.domain.diagnostics.Diagnostics
import com.theoriacodex.domain.series.ExtensionChoiceStore
import com.theoriacodex.domain.series.ExtensionRepo
import com.theoriacodex.domain.series.ExtensionRepos
import com.theoriacodex.domain.series.NewExtensionRepo
import com.theoriacodex.domain.series.RepoExtension
import com.theoriacodex.domain.series.RepoListing
import com.theoriacodex.domain.series.storedRepoAddress
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.awaitSuccess
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

class ExtensionCatalog(
    private val choices: ExtensionChoiceStore,
    client: OkHttpClient,
    private val kinds: List<ExtensionKind>,
    private val packages: () -> List<ExtensionPackage>,
    private val read: (File) -> ExtensionPackage?,
    private val folder: File,
    health: File,
    private val onChanged: suspend () -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) : ExtensionRepos {
    private val client = client.newBuilder().followSslRedirects(false).build()

    private val health = ExtensionHealth(health)

    private val indexes = ConcurrentHashMap<String, Fetched>()

    private val installing = Mutex()

    private val reading = ConcurrentHashMap<String, Mutex>()

    private val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    override val changes: Flow<Unit> = changed

    override suspend fun repos(): List<ExtensionRepo> = choices.choices().repos

    override suspend fun add(repos: List<NewExtensionRepo>): Map<String, String> = withContext(Dispatchers.IO) {
        val problems = LinkedHashMap<String, String>()
        for (new in repos) {
            val url = storedRepoAddress(new.url)
            if (repos().any { it.url == url }) continue
            runCatchingPreservingCancellation { addOne(url, new.signingKey) }.onFailure { problems[new.url] = describe(it) }
        }
        changed.tryEmit(Unit)
        problems
    }

    override suspend fun restore(repos: List<ExtensionRepo>): Map<String, String> {
        val problems = LinkedHashMap<String, String>()
        val accepted = LinkedHashMap<String, ExtensionRepo>()
        for (repo in repos) {
            val url = storedRepoAddress(repo.url)
            val key = repo.signingKey.lowercase()
            when {
                !isHttps(url) -> problems[repo.url] = NOT_HTTPS
                !key.matches(FINGERPRINT) -> problems[repo.url] = "Names no signing key"
                else -> accepted.putIfAbsent(url, ExtensionRepo(url, repo.name.ifBlank { url }, key))
            }
        }
        choices.update { current ->
            val held = current.repos.mapTo(HashSet()) { it.url }
            current.copy(repos = current.repos + accepted.values.filter { it.url !in held })
        }
        changed.tryEmit(Unit)
        return problems
    }

    private suspend fun addOne(url: String, knownKey: String?) {
        if (!isHttps(url)) throw RepoProblem(NOT_HTTPS)
        val index = RepoReader.read(url, ::get)
        if (!index.signingKey.matches(FINGERPRINT)) throw RepoProblem("Names no signing key")
        if (knownKey != null && !knownKey.equals(index.signingKey, ignoreCase = true)) throw RepoProblem("Now signed with another key")
        saving {
            choices.update { current ->
                if (current.repos.any { it.url == url }) current
                else current.copy(repos = current.repos + ExtensionRepo(url, index.name.ifBlank { url }, index.signingKey))
            }
        }
        indexes[url] = Fetched(index, now())
    }

    override suspend fun remove(url: String) {
        choices.update { current -> current.copy(repos = current.repos.filterNot { it.url == url }) }
        indexes -= url
        changed.tryEmit(Unit)
    }

    override suspend fun available(refresh: Boolean): RepoListing = listing(repos(), refresh)

    private suspend fun listing(repos: List<ExtensionRepo>, refresh: Boolean): RepoListing = withContext(Dispatchers.IO) {
        val read = coroutineScope {
            repos.map { repo -> async { repo to runCatchingPreservingCancellation { index(repo, refresh) } } }.awaitAll()
        }
        val onDevice = onDevice()
        val offers = read.flatMap { (repo, fetched) -> fetched.getOrNull()?.let { offered(repo, it.index, onDevice) }.orEmpty() }
        val problems = read.mapNotNull { (repo, fetched) -> fetched.exceptionOrNull()?.let { repo.url to describe(it) } }.toMap()
        val updated = remember(read, onDevice)
        RepoListing(offers.distinctBy(RepoExtension::packageName), problems, offers).also { if (refresh || updated) changed.tryEmit(Unit) }
    }

    override suspend fun updateCount(): Int = withContext(Dispatchers.IO) {
        val latest = health.read().latest
        onDevice().values.count { installed -> latest[installed.packageName]?.let { it.signer == installed.signer && it.versionCode > installed.versionCode } == true }
    }

    override suspend fun tracksUpdates(): Boolean = withContext(Dispatchers.IO) { repos().isNotEmpty() && onDevice().isNotEmpty() }

    override suspend fun refreshIfStale(metered: Boolean): Map<String, String> {
        val checkedAt = withContext(Dispatchers.IO) { health.read() }.checkedAtEpochMsByKey
        val newestStale = now() - if (metered) STALE_ON_METERED_MS else STALE_MS
        val stale = repos().filter { (checkedAt[it.signingKey] ?: 0) <= newestStale }
        return if (stale.isEmpty()) emptyMap() else listing(stale, refresh = true).problems
    }

    private suspend fun remember(read: List<Pair<ExtensionRepo, Result<Fetched>>>, onDevice: Map<String, ExtensionPackage>): Boolean {
        val answered = read.mapNotNull { (repo, fetched) -> fetched.getOrNull()?.let { repo to it } }
        if (answered.isEmpty() && read.isNotEmpty()) return false
        val answeredUrls = answered.mapTo(HashSet()) { (repo, _) -> repo.url }
        val unread = repos().filter { it.url !in answeredUrls }.mapTo(HashSet()) { it.signingKey }
        val best = answered.flatMap { (repo, fetched) -> runnable(fetched.index).map { (it.packageName to repo.signingKey) to it.versionCode } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, versions) -> versions.max() }
        val checkedAt = answered.filter { (repo, _) -> repo.signingKey !in unread }
            .groupBy({ (repo, _) -> repo.signingKey }, { (_, fetched) -> fetched.atEpochMs })
            .mapValues { (_, times) -> times.min() }
        return health.change { stored ->
            val latest = onDevice.values.mapNotNull { installed ->
                val signer = installed.signer ?: return@mapNotNull null
                val kept = stored.latest[installed.packageName]?.takeIf { it.signer == signer && signer in unread }?.versionCode
                listOfNotNull(best[installed.packageName to signer], kept).maxOrNull()?.let { installed.packageName to ExtensionHealth.Offer(signer, it) }
            }
            ExtensionHealth.Record(latest.toMap(), stored.checkedAtEpochMsByKey.filterKeys { it in unread } + checkedAt)
        }
    }

    private fun onDevice() = packages().filter { it.origin != ExtensionOrigin.FILE }.associateBy(ExtensionPackage::packageName)

    override suspend fun install(repo: String, packageName: String): String? = installing.withLock {
        withContext(Dispatchers.IO) {
            runCatchingPreservingCancellation { installFrom(repo, packageName) }.getOrElse(::describe)
        }
    }

    override suspend fun uninstall(id: String) = installing.withLock {
        withContext(Dispatchers.IO) {
            val extension = packages().firstOrNull { it.id == id && it.origin == ExtensionOrigin.PRIVATE } ?: return@withContext
            withContext(NonCancellable) {
                choices.update { it.copy(trusted = it.trusted - extension.identity) }
                val deleted = extension.apk.delete()
                onChanged()
                if (!deleted) throw IOException("${extension.apk.name} could not be deleted")
            }
        }
    }

    private suspend fun installFrom(url: String, packageName: String): String? {
        if (!packageName.matches(PACKAGE_NAME)) return "Not a package name"
        val repo = repos().firstOrNull { it.url == url } ?: return "The repo was removed"
        val entry = index(repo, refresh = false).index.extensions.firstOrNull { it.packageName == packageName } ?: return "No longer in the repo"
        val before = packages().firstOrNull { it.origin != ExtensionOrigin.FILE && it.packageName == packageName }
        if (before != null && before.signer != repo.signingKey) return "The copy on this device is signed with another key"
        folder.mkdirs()
        val download = File(folder, "$packageName.apk.new")
        try {
            download(entry.apkUrl, download)
            val apk = read(download)
            val problem = when {
                apk == null || apk.packageName != packageName -> "The download is not ${entry.name}"
                apk.signer != repo.signingKey -> "Not signed with the repo's key"
                before != null && apk.versionCode < before.versionCode -> "Older than the copy on this device"
                else -> apk.unsupported
            }
            if (problem != null) return problem
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                if (before == null) saving { choices.update { it.copy(trusted = it.trusted + (packageName to repo.signingKey)) } }
                val installed = File(folder, "$packageName.apk")
                saving { Files.move(download.toPath(), installed.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) }
                onChanged()
            }
            return null
        } finally {
            download.delete()
        }
    }

    private suspend fun index(repo: ExtensionRepo, refresh: Boolean): Fetched {
        val fetched = indexes[repo.url]?.takeUnless { refresh } ?: reading.getOrPut(repo.url, ::Mutex).withLock {
            indexes[repo.url]?.takeUnless { refresh } ?: Fetched(RepoReader.read(repo.url, ::get), now()).also { indexes[repo.url] = it }
        }
        if (fetched.index.signingKey != repo.signingKey) throw RepoProblem("Now signed with another key; remove it and add it again to trust that key")
        return fetched
    }

    private fun runnable(index: RepoIndex) = index.extensions.filter { entry -> !entry.torrent && kinds.any { it.seriesKind == entry.kind && it.runs(entry.libVersion) } }

    private fun offered(repo: ExtensionRepo, index: RepoIndex, onDevice: Map<String, ExtensionPackage>) = runnable(index)
        .map { entry ->
            val installed = onDevice[entry.packageName]
            val status = when {
                installed == null -> RepoExtension.Status.AVAILABLE
                installed.signer != repo.signingKey -> RepoExtension.Status.OTHER_KEY
                installed.versionCode < entry.versionCode -> RepoExtension.Status.UPDATE
                else -> RepoExtension.Status.INSTALLED
            }
            RepoExtension(repo.url, entry.packageName, entry.name, entry.languages, entry.versionName, entry.kind, status, entry.iconUrl, entry.sources)
        }

    private suspend fun get(url: String): ByteArray = fetch(url, MAX_INDEX_BYTES) { readAtMost(it, MAX_INDEX_BYTES) }

    private suspend fun download(url: String, file: File) {
        fetch(url, MAX_APK_BYTES) { input ->
            SavingStream(saving { file.outputStream() }).use { output ->
                copyAtMost(input, output, MAX_APK_BYTES)
                output.sync()
            }
        }
    }

    private suspend fun <T> fetch(url: String, limit: Long, read: (InputStream) -> T): T = client.newCall(request(url)).awaitSuccess().use { response ->
        if (!response.request.url.isHttps) throw RepoProblem(NOT_HTTPS)
        if (response.body.contentLength() > limit) throw RepoProblem(TOO_LARGE)
        response.body.byteStream().use(read)
    }

    private fun request(url: String): Request {
        val request = try {
            Request.Builder().url(url).build()
        } catch (_: IllegalArgumentException) {
            throw RepoProblem("Not a web address")
        }
        if (!request.url.isHttps) throw RepoProblem(NOT_HTTPS)
        return request
    }

    private fun isHttps(url: String) = url.toHttpUrlOrNull()?.isHttps == true

    private fun describe(error: Throwable): String = when (error) {
        is RepoProblem -> error.message.orEmpty()
        is NotSaved -> NOT_SAVED.also { Diagnostics.report(LOG_AREA, "An extension repo or install could not be saved", error.cause) }
        is HttpException -> "Answered ${error.code}"
        is SerializationException, is IllegalArgumentException -> "Not an extension repo"
        is IOException -> "Couldn't reach it"
        else -> error.message ?: error.javaClass.simpleName
    }

    private companion object {
        val FINGERPRINT = Regex("[0-9a-f]{64}")
        val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*")
        const val MAX_APK_BYTES = 64L * 1024 * 1024
        const val NOT_HTTPS = "Not an https address"
        const val NOT_SAVED = "Not saved. Try again."
        const val LOG_AREA = "extensions"
        const val STALE_MS = 24L * 60 * 60 * 1000
        const val STALE_ON_METERED_MS = 7 * STALE_MS
    }
}

private class Fetched(val index: RepoIndex, val atEpochMs: Long)

internal class RepoProblem(message: String) : Exception(message)

private class NotSaved(cause: IOException) : IOException(cause)

private inline fun <T> saving(write: () -> T): T = try {
    write()
} catch (failure: IOException) {
    throw NotSaved(failure)
}

private class SavingStream(private val file: FileOutputStream) : OutputStream() {
    override fun write(b: Int) = saving { file.write(b) }

    override fun write(b: ByteArray, off: Int, len: Int) = saving { file.write(b, off, len) }

    fun sync() = saving { file.fd.sync() }

    override fun close() = saving { file.close() }
}

internal const val TOO_LARGE = "Too large"

internal const val MAX_INDEX_BYTES = 8L * 1024 * 1024

internal fun copyAtMost(input: InputStream, output: OutputStream, limit: Long) {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var copied = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) return
        copied += read
        if (copied > limit) throw RepoProblem(TOO_LARGE)
        output.write(buffer, 0, read)
    }
}

internal fun readAtMost(input: InputStream, limit: Long): ByteArray = ByteArrayOutputStream().also { copyAtMost(input, it, limit) }.toByteArray()
