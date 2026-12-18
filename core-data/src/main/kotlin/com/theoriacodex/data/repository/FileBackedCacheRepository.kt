package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.sha256
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class FileBackedCacheRepository(
    baseDirectory: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val stillOf: (Post) -> ImageRef = Post::preview,
) : CacheRepository {
    private val mutex = Mutex()
    private val thumbnailDir = baseDirectory.resolve("cache/thumbnails")
    private val fullDir = baseDirectory.resolve("cache/full")
    private val thumbnails = CachedMediaDirectory(thumbnailDir)
    private val fullImages = CachedMediaDirectory(fullDir)
    private val namedThumbnailRevision = MutableStateFlow(0L)
    private val snapshotFlow = MutableStateFlow(CacheSnapshot(thumbnailCount = 0, fullImageCount = 0))
    private var reconciled = false

    override fun observeNamedThumbnailRevisions(): Flow<Long> = namedThumbnailRevision.asStateFlow()

    override fun observeSnapshot(): Flow<CacheSnapshot> = flow {
        mutex.withLock { ensureReconciled() }
        emitAll(snapshotFlow)
    }

    private suspend fun ensureReconciled() {
        if (reconciled) return
        snapshotFlow.value = withContext(ioDispatcher) {
            thumbnails.reconcile()
            fullImages.reconcile()
            currentSnapshot()
        }
        reconciled = true
    }

    override suspend fun cacheThumbnail(post: Post) {
        cacheThumbnail(post, postCacheKey(post.id))
    }

    override suspend fun cacheNamedThumbnail(name: String, post: Post) {
        cacheThumbnail(post, "${name}_${post.id.source.id}", replacePrefix = "${name}_")
    }

    private suspend fun cacheThumbnail(post: Post, key: String, replacePrefix: String? = null) {
        val still = stillOf(post)
        mutex.withLock {
            ensureReconciled()
            snapshotFlow.value = withContext(ioDispatcher) {
                writeCachedEntry(
                    index = thumbnails,
                    key = key,
                    localPath = still.localPath,
                    fallbackUrl = still.url,
                    retainExistingBytes = replacePrefix == null,
                )
                if (replacePrefix != null) {
                    thumbnails.removeOtherKeys(replacePrefix, key)
                    namedThumbnailRevision.update { it + 1 }
                }
                currentSnapshot()
            }
        }
    }

    override suspend fun cacheFull(post: Post) {
        mutex.withLock {
            val fullImage = post.full ?: return@withLock
            ensureReconciled()
            snapshotFlow.value = withContext(ioDispatcher) {
                writeCachedEntry(
                    index = fullImages,
                    key = postCacheKey(post.id),
                    localPath = fullImage.localPath,
                    fallbackUrl = fullImage.url,
                )
                currentSnapshot()
            }
        }
    }

    override suspend fun clearThumbnailCache() {
        mutex.withLock {
            ensureReconciled()
            snapshotFlow.value = withContext(ioDispatcher) {
                thumbnails.clear()
                namedThumbnailRevision.update { it + 1 }
                currentSnapshot()
            }
        }
    }

    override suspend fun clearFullImageCache() {
        mutex.withLock {
            ensureReconciled()
            snapshotFlow.value = withContext(ioDispatcher) {
                fullImages.clear()
                currentSnapshot()
            }
        }
    }

    private fun writeCachedEntry(
        index: CachedMediaDirectory,
        key: String,
        localPath: String?,
        fallbackUrl: String?,
        retainExistingBytes: Boolean = true,
    ) {
        val existing = index.files(key)
        val localFile = localPath?.let(::File)?.takeIf(::hasUsableBytes)
        val retained = if (localFile != null) {
            val extension = localFile.extension.takeIf { it.isNotBlank() } ?: "bin"
            index.directory.resolve("$key.$extension").also { output ->
                Files.copy(localFile.toPath(), output.toPath(), REPLACE_EXISTING)
            }
        } else {
            existing.firstOrNull { file -> retainExistingBytes && file.extension != "url" && hasUsableBytes(file) }
                ?: index.directory.resolve("$key.url").also { it.writeText(fallbackUrl.orEmpty()) }
        }
        existing.filterNot { it == retained }.forEach { file -> file.delete(); index.update(file) }
        index.update(retained)
    }

    private fun hasUsableBytes(file: File): Boolean = file.isFile && file.canRead() && file.length() > 0

    private fun currentSnapshot() = CacheSnapshot(thumbnails.count, fullImages.count, thumbnails.bytes, fullImages.bytes)
}

fun postCacheKey(id: PostId): String = "${id.source.id}:${id.sourcePostId}".toByteArray().sha256()

fun postCacheReadKeys(id: PostId): List<String> = listOf(postCacheKey(id), "${id.source.id}_${id.sourcePostId}")

private class CachedMediaDirectory(val directory: File) {
    private val entries = mutableMapOf<String, MutableMap<File, Long>>()
    var count = 0
        private set
    var bytes = 0L
        private set

    fun files(key: String): List<File> = entries[key]?.keys?.toList().orEmpty()

    fun update(file: File) {
        val key = file.name.substringBeforeLast('.')
        entries[key]?.remove(file)?.let { old -> if (old > 0) { count--; bytes -= old } }
        if (file.isFile) {
            val size = if (file.extension != "url" && file.canRead()) file.length() else 0L
            entries.getOrPut(key) { mutableMapOf() }[file] = size
            if (size > 0) { count++; bytes += size }
        }
        if (entries[key]?.isEmpty() == true) entries.remove(key)
    }

    fun removeOtherKeys(prefix: String, retained: String) {
        entries.keys.filter { it.startsWith(prefix) && it != retained }.flatMap(::files).forEach { file ->
            file.delete()
            update(file)
        }
    }

    fun reconcile() {
        entries.clear()
        count = 0
        bytes = 0L
        directory.mkdirs()
        directory.listFiles().orEmpty().forEach(::update)
    }

    fun clear() {
        directory.deleteRecursively()
        reconcile()
    }
}
