package com.theoriacodex.data.repository

import com.theoriacodex.data.storage.AtomicFileOperations
import com.theoriacodex.data.storage.DefaultAtomicFileOperations
import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.data.storage.mediaFileExtension
import com.theoriacodex.data.storage.sha256
import com.theoriacodex.data.storage.PostStorageCodec
import com.theoriacodex.data.storage.PostStorageRecord
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import java.io.File
import java.io.IOException
import java.util.UUID
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

class OfflineMediaStore internal constructor(
    private val directory: File,
    private val ioDispatcher: CoroutineDispatcher,
    private val manifests: KSerializer<OfflineManifest>,
    private val fileOperations: AtomicFileOperations = DefaultAtomicFileOperations,
) {
    constructor(directory: File, ioDispatcher: CoroutineDispatcher = Dispatchers.IO) :
        this(directory, ioDispatcher, OfflineManifest.serializer())

    private val ownedPath = directory.absoluteFile.toPath().normalize()
    private val collectedOfflineRefs = ReferenceQueue<ImageRef>()
    private val sourceMediaByOfflineRef = mutableMapOf<OfflineRefKey, OfflineSourceMedia>()
    private val mutex = Mutex()
    private var revision = 0L
    private val ownerRevisions = mutableMapOf<String, Long>()
    private val activeStaging = java.util.concurrent.ConcurrentHashMap.newKeySet<File>()
    private val catalog = OfflineMediaCatalog()
    private val partials = OfflinePartials(directory, fileOperations)
    private val index = OfflineCatalogIndex(directory, fileOperations)
    private val mutableSnapshot = MutableStateFlow<OfflineMediaSnapshot?>(null)

    val snapshot: StateFlow<OfflineMediaSnapshot?> = mutableSnapshot

    val scannedSnapshots: Flow<OfflineMediaSnapshot> = flow {
        load()
        emitAll(mutableSnapshot.filterNotNull())
    }

    fun hasOfflineLocations(post: Post): Boolean =
        isOfflineRef(post.preview) || post.full?.let(::isOfflineRef) == true || post.media.any(::isOfflineRef)

    fun withoutOfflineLocations(post: Post): Post {
        val source = synchronized(sourceMediaByOfflineRef) {
            forgetCollectedOfflineRefs()
            (listOfNotNull(post.preview, post.full) + post.media).firstNotNullOfOrNull { sourceMediaByOfflineRef[OfflineRefKey(it)] }
        }
        val preview = if (isOfflineRef(post.preview)) source?.preview ?: stripOfflinePath(post.preview) else post.preview
        val full = if (post.full?.let(::isOfflineRef) == true && source != null) source.full else post.full?.let(::stripOfflinePath)
        val media = restoreSourceGallery(post.media, source)
        val mediaCount = if (source != null) source.mediaCount else post.mediaCount
        return if (preview == post.preview && full == post.full && media == post.media && mediaCount == post.mediaCount) post else
            post.copy(preview = preview, full = full, media = media, mediaCount = mediaCount)
    }

    private fun restoreSourceGallery(media: List<ImageRef>, source: OfflineSourceMedia?): List<ImageRef> = when {
        source == null -> media.map(::stripOfflinePath)
        media.isNotEmpty() && media.all(::isOfflineRef) -> source.media
        else -> media.mapIndexed { index, ref ->
            if (isOfflineRef(ref)) source.effectiveMedia.getOrNull(index) ?: stripOfflinePath(ref) else ref
        }
    }

    private fun isOfflineRef(ref: ImageRef): Boolean = ref.localPath?.let { path ->
        runCatching { File(path).absoluteFile.toPath().normalize().startsWith(ownedPath) }.getOrDefault(false)
    } == true

    private fun stripOfflinePath(ref: ImageRef): ImageRef = if (isOfflineRef(ref)) ref.copy(localPath = null) else ref

    private fun rememberSourceMedia(record: OfflineRecord) {
        val source = OfflineSourceMedia(record.sourcePost.preview, record.sourcePost.full, record.sourcePost.media, record.sourcePost.mediaCount)
        synchronized(sourceMediaByOfflineRef) {
            forgetCollectedOfflineRefs()
            (listOfNotNull(record.post.preview, record.post.full) + record.post.media)
                .filter(::isOfflineRef).forEach { sourceMediaByOfflineRef[OfflineRefKey(it, collectedOfflineRefs)] = source }
        }
    }

    private fun forgetCollectedOfflineRefs() {
        while (true) sourceMediaByOfflineRef.remove((collectedOfflineRefs.poll() as? OfflineRefKey) ?: return)
    }

    suspend fun load(): OfflineMediaSnapshot = mutableSnapshot.value ?: withContext(ioDispatcher) {
        mutex.withLock { ensureCatalogLoaded(); checkNotNull(mutableSnapshot.value) }
    }

    suspend fun refresh() = withContext(ioDispatcher) { mutex.withLock { rebuildCatalog() } }

    suspend fun find(id: PostId): Post? = withContext(ioDispatcher) {
        mutex.withLock {
            ensureCatalogLoaded()
            val folder = postDirectory(id)
            val record = readRecord(folder)?.takeIf { it.post.id == id }
            if (record == null) updateCatalog(folder, null)
            persistIndex()
            record?.also(::rememberSourceMedia)?.post
        }
    }

    suspend fun admit(owner: String): OfflineMediaAdmission = mutex.withLock {
        OfflineMediaAdmission(owner, revision to (ownerRevisions[owner] ?: 0L))
    }

    suspend fun retain(id: PostId, owner: String, admission: OfflineMediaAdmission? = null): Post? = withContext(ioDispatcher) {
        mutex.withLock {
            ensureCatalogLoaded()
            admission?.let { validateAdmission(owner, it) }
            val folder = postDirectory(id)
            val record = readRecord(folder)?.takeIf { it.post.id == id }
            if (record == null) {
                updateCatalog(folder, null)
                persistIndex()
                return@withLock null
            }
            if (owner !in record.owners) changingCopies {
                val retained = record.copy(owners = record.owners + owner)
                writeManifest(folder, retained.post, retained.sourcePost, retained.owners)
                updateCatalog(folder, retained)
            }
            rememberSourceMedia(record)
            record.post
        }
    }

    suspend fun save(
        post: Post,
        media: List<ImageRef>,
        owner: String,
        admission: OfflineMediaAdmission? = null,
        parallel: Int = 1,
        partial: PartialSave? = null,
        acquire: suspend (ImageRef, File) -> String?,
    ): Post = withContext(ioDispatcher) {
        require(owner.isNotBlank())
        require(media.isNotEmpty()) { "This post has no full media to save" }
        require(media.size >= (post.mediaCount ?: media.size)) { "The complete gallery has not loaded yet" }
        val admitted = admission ?: admit(owner)
        directory.mkdirs()
        if (partial != null) return@withContext savePartial(partial, post, media, owner, admitted, parallel, acquire)
        val staged = File(directory, ".pending-${UUID.randomUUID()}").also { activeStaging.add(it); it.mkdirs() }
        try {
            val stagedMedia = stage(staged, media, parallel, finished = emptyMap(), acquire)
            keepCompanions(staged, stagedMedia.map { it.second })
            mutex.withLock {
                currentCoroutineContext().ensureActive()
                commit(post, stagedMedia, owner, admitted, staged)
            }
        } finally {
            staged.deleteRecursively()
            activeStaging.remove(staged)
        }
    }

    private suspend fun savePartial(
        partial: PartialSave,
        post: Post,
        media: List<ImageRef>,
        owner: String,
        admission: OfflineMediaAdmission,
        parallel: Int,
        acquire: suspend (ImageRef, File) -> String?,
    ): Post {
        val staged = mutex.withLock { claimPartial(post.id, owner, partial.identity) }
        var kept = partial.keep(CancellationException("The save was stopped"))
        try {
            val saving = runCatchingExceptionsPreservingCancellation {
                partial.tail?.let { partials.matchTail(staged, it) }
                val finished = partials.finished(staged, media, partial.reuses)
                partial.onReused(finished.size)
                val stagedMedia = stage(staged, media, parallel, finished) { ref, file -> acquire(ref, file).also { if (file.isFile) partials.sync(file) } }
                mutex.withLock {
                    currentCoroutineContext().ensureActive()
                    partials.keepOnly(staged, stagedMedia.mapTo(HashSet()) { it.second })
                    commit(post, stagedMedia, owner, admission, staged)
                }
            }
            kept = saving.exceptionOrNull()?.let(partial.keep) == true
            return saving.getOrThrow()
        } finally {
            withContext(NonCancellable) { mutex.withLock { releasePartial(staged, kept && isCurrent(owner, admission)) } }
        }
    }

    private fun claimPartial(id: PostId, owner: String, identity: String): File {
        val folder = partials.folder(id, identity)
        check(folder !in activeStaging) { "This media is already being saved" }
        if (!folder.exists()) dropPartials(partials.of(id).sortedByDescending(File::lastModified).drop(MAX_PARTIALS_PER_POST - 1))
        partials.open(folder, owner, id, identity)
        activeStaging.add(folder)
        catalog.updatePartial(folder, null)
        publishCatalog()
        return folder
    }

    private fun releasePartial(folder: File, kept: Boolean) {
        if (!kept) folder.deleteRecursively()
        activeStaging.remove(folder)
        if (!kept) return
        catalog.updatePartial(folder, partials.read(folder))
        publishCatalog()
    }

    private fun dropPartials(folders: List<File>) {
        val inactive = folders.filter { it !in activeStaging }.ifEmpty { return }
        inactive.forEach { folder ->
            folder.deleteRecursively()
            catalog.updatePartial(folder, null)
        }
        publishCatalog()
    }

    suspend fun discardPartials(id: PostId) = withContext(ioDispatcher) { mutex.withLock { dropPartials(partials.of(id)) } }

    suspend fun keepPartials(queued: Set<PostId>) = withContext(ioDispatcher) { mutex.withLock { dropPartials(partials.outside(queued)) } }

    private suspend fun stage(
        staged: File,
        media: List<ImageRef>,
        parallel: Int,
        finished: Map<Int, String>,
        acquire: suspend (ImageRef, File) -> String?,
    ): List<Pair<ImageRef, String>> {
        val slots = Semaphore(parallel)
        return coroutineScope {
            media.mapIndexed { index, ref ->
                async {
                    finished[index]?.let { return@async ref to it }
                    slots.withPermit {
                        val acquired = File(staged, "$index.part")
                        val saved = acquire(ref, acquired)?.let { ref.copy(mime = it) } ?: ref
                        check(acquired.isFile && acquired.length() > 0L) { "No media bytes were saved" }
                        val output = File(staged, "$index.${extension(saved)}")
                        check(acquired.renameTo(output)) { "Could not save offline media" }
                        saved to output.name
                    }
                }
            }.awaitAll()
        }
    }

    private fun keepCompanions(staged: File, names: List<String>) {
        staged.listFiles().orEmpty().forEach { file ->
            val (index, suffix) = STAGED_COMPANION.matchEntire(file.name)?.destructured ?: return@forEach
            val name = index.toIntOrNull()?.let(names::getOrNull) ?: return@forEach
            check(file.renameTo(File(staged, "$name.$suffix"))) { "Could not save offline media" }
        }
    }

    private fun commit(
        post: Post,
        stagedMedia: List<Pair<ImageRef, String>>,
        owner: String,
        admission: OfflineMediaAdmission,
        staged: File,
    ): Post {
        validateAdmission(owner, admission)
        ensureCatalogLoaded()
        return changingCopies { commitCopy(post, stagedMedia, owner, staged) }
    }

    private fun commitCopy(post: Post, stagedMedia: List<Pair<ImageRef, String>>, owner: String, staged: File): Post {
        val folder = postDirectory(post.id).apply { mkdirs() }
        val old = readRecord(folder)
        val priorOwners = if (old == null) salvageOwners(folder) else emptySet()
        if (old != null) {
            val retained = old.copy(owners = old.owners + owner)
            writeManifest(folder, retained.post, retained.sourcePost, retained.owners)
            updateCatalog(folder, retained)
            rememberSourceMedia(old)
            return old.post
        }
        val generation = File(folder, UUID.randomUUID().toString())
        check(staged.renameTo(generation)) { "Could not finish saving offline media" }
        val completed = completedPost(post, stagedMedia, generation)
        val sourcePost = withoutOfflineLocations(post)
        val mediaBytes = try {
            writeManifest(folder, completed, sourcePost, priorOwners + owner)
        } catch (failure: Exception) {
            generation.deleteRecursively()
            throw failure
        }
        folder.listFiles().orEmpty().filter { it.isDirectory && it != generation }.forEach(File::deleteRecursively)
        val record = OfflineRecord(completed, sourcePost, priorOwners + owner, mediaBytes)
        rememberSourceMedia(record)
        updateCatalog(folder, record)
        return completed
    }

    internal fun manifestFits(post: Post, media: List<ImageRef>, owner: String): Boolean {
        val staged = media.mapIndexed { index, ref -> ref to "$index.${extension(ref)}" }
        val completed = completedPost(post, staged, File(postDirectory(post.id), UUID(0L, 0L).toString()))
        val manifest = manifest(completed, withoutOfflineLocations(post), setOf(owner), media.map { Long.MAX_VALUE })
        return DurableJson.encodeToString(manifests, manifest).toByteArray(Charsets.UTF_8).size <= MAX_MANIFEST_BYTES
    }

    private fun completedPost(post: Post, stagedMedia: List<Pair<ImageRef, String>>, generation: File): Post {
        val media = stagedMedia.map { (ref, name) -> ref.copy(localPath = File(generation, name).absolutePath) }
        return post.copy(
            media = media,
            full = media.first(),
            mediaCount = media.size,
            preview = media.first().takeIf { it.mime?.startsWith("image/") == true && it.mime != "image/ugoira" } ?: post.preview,
        )
    }

    suspend fun removeOwner(owner: String) = withContext(ioDispatcher) {
        mutex.withLock {
            ownerRevisions[owner] = (ownerRevisions[owner] ?: 0L) + 1L
            ensureCatalogLoaded()
            changingCopies { catalog.foldersOwnedBy(owner).forEach { release(it, owner) } }
        }
    }

    suspend fun removeOwner(owner: String, id: PostId) = withContext(ioDispatcher) {
        mutex.withLock {
            ensureCatalogLoaded()
            changingCopies { release(postDirectory(id), owner) }
        }
    }

    private fun release(folder: File, owner: String) {
        val record = readRecord(folder)
        val owners = record?.owners ?: salvageOwners(folder)
        if (owner !in owners) return updateCatalog(folder, record)
        val retained = owners - owner
        when {
            retained.isEmpty() -> deleteCopy(folder)
            record != null -> writeManifest(folder, record.post, record.sourcePost, retained)
            else -> writeSalvagedOwners(folder, retained)
        }
        updateCatalog(folder, record?.takeIf { retained.isNotEmpty() }?.copy(owners = retained))
    }

    suspend fun clear() = withContext(ioDispatcher) {
        mutex.withLock {
            revision++
            changingCopies {
                directory.listFiles().orEmpty().filterNot { it.name.startsWith(".pending-") || it in activeStaging }.forEach(::deleteCopy)
                rebuildCatalog()
            }
        }
    }

    private fun deleteCopy(folder: File) {
        File(folder, MANIFEST_NAME).delete()
        folder.deleteRecursively()
    }

    private fun validateAdmission(owner: String, admission: OfflineMediaAdmission) {
        check(isCurrent(owner, admission)) { "Offline download was removed" }
    }

    private fun isCurrent(owner: String, admission: OfflineMediaAdmission): Boolean =
        admission.owner == owner && admission.revision == (revision to (ownerRevisions[owner] ?: 0L))

    private fun readRecord(folder: File): OfflineRecord? = runCatching {
        val manifest = readManifest(folder, manifests)?.takeIf { it.version == MANIFEST_VERSION } ?: return null
        val post = PostStorageCodec.decode(manifest.post) ?: return null
        val sourcePost = PostStorageCodec.decode(manifest.sourcePost) ?: return null
        if (folder.name != digest("${post.id.source.id}:${post.id.sourcePostId}")) return null
        if (!hasCanonicalSourceSnapshot(post, sourcePost) || !mediaMatchesManifest(folder, post, manifest.mediaBytes)) return null
        OfflineRecord(post, sourcePost, manifest.owners.toSet(), manifest.mediaBytes.sum())
    }.getOrNull()

    private fun <T> readManifest(folder: File, reader: DeserializationStrategy<T>): T? {
        val manifest = File(folder, MANIFEST_NAME)
        if (!manifest.isFile || manifest.length() !in 1..MAX_MANIFEST_BYTES) return null
        return DurableJson.decodeFromString(reader, manifest.readText())
    }

    private fun mediaMatchesManifest(folder: File, post: Post, mediaBytes: List<Long>): Boolean {
        if (post.media.isEmpty() || post.media.size != mediaBytes.size) return false
        val root = folder.absoluteFile.toPath().normalize()
        return post.media.zip(mediaBytes).all { (ref, bytes) ->
            val page = ref.localPath?.let { File(it).absoluteFile.toPath().normalize() } ?: return false
            page.startsWith(root) && page != root && bytes > 0L && page.toFile().length() == bytes
        }
    }

    private fun salvageOwners(folder: File): Set<String> =
        runCatching { readManifest(folder, ManifestOwners.serializer())?.owners }.getOrNull().orEmpty()
            .filterIsInstance<JsonPrimitive>().filter { it.isString }.map { it.content }.toSet()

    private fun hasCanonicalSourceSnapshot(offline: Post, source: Post): Boolean {
        if (source.id != offline.id) return false
        return (listOfNotNull(source.preview, source.full) + source.media).none(::isOfflineRef)
    }

    private fun writeManifest(folder: File, post: Post, sourcePost: Post, owners: Set<String>): Long {
        val mediaBytes = post.media.map { File(checkNotNull(it.localPath) { "Offline media is missing its local path" }).length() }
        replaceManifest(folder, DurableJson.encodeToString(manifests, manifest(post, sourcePost, owners, mediaBytes)))
        return mediaBytes.sum()
    }

    private fun manifest(post: Post, sourcePost: Post, owners: Set<String>, mediaBytes: List<Long>) = OfflineManifest(
        version = MANIFEST_VERSION,
        post = PostStorageCodec.encode(post),
        sourcePost = PostStorageCodec.encode(sourcePost),
        owners = owners.sorted(),
        mediaBytes = mediaBytes,
    )

    private fun writeSalvagedOwners(folder: File, owners: Set<String>) {
        val manifest = DurableJson.parseToJsonElement(File(folder, MANIFEST_NAME).readText()).jsonObject
        val ownerList = JsonArray(owners.sorted().map(::JsonPrimitive))
        replaceManifest(folder, JsonObject(manifest + ("owners" to ownerList)).toString())
    }

    private fun replaceManifest(folder: File, text: String) {
        val temporary = File(folder, PENDING_MANIFEST_NAME)
        try {
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (bytes.size > MAX_MANIFEST_BYTES) throw IOException("Offline gallery metadata is too large")
            fileOperations.writeAndSync(temporary, bytes)
            fileOperations.moveAtomically(temporary, File(folder, MANIFEST_NAME))
            fileOperations.syncDirectoryIfSupported(folder)
        } finally {
            temporary.delete()
        }
    }

    private fun ensureCatalogLoaded() { if (mutableSnapshot.value == null) loadCatalog() }

    private fun loadCatalog() {
        val indexed = index.read() ?: return rebuildCatalog()
        catalog.clear()
        directory.listFiles().orEmpty().forEach { folder ->
            if (folder !in activeStaging && indexed[folder.name]?.let { restore(folder, it) } == true) return@forEach
            scanFolder(folder)
        }
        mutableSnapshot.value = catalog.snapshot()
        persistIndex()
    }

    private fun rebuildCatalog() {
        catalog.clear()
        directory.listFiles().orEmpty().forEach(::scanFolder)
        mutableSnapshot.value = catalog.snapshot()
        persistIndex()
    }

    private fun restore(folder: File, copy: IndexedCopy): Boolean {
        if (ManifestStamp.of(File(folder, MANIFEST_NAME)) != copy.manifest) return false
        if (!catalog.restore(folder, copy) { postDirectory(it).name == folder.name }) return false
        File(folder, PENDING_MANIFEST_NAME).delete()
        return true
    }

    private fun scanFolder(folder: File) {
        when {
            folder in activeStaging || index.owns(folder) -> Unit
            folder.name.startsWith(".pending-") -> folder.deleteRecursively()
            partials.owns(folder) -> partials.read(folder)?.let { catalog.updatePartial(folder, it) } ?: folder.deleteRecursively()
            folder.isDirectory && !File(folder, MANIFEST_NAME).exists() -> folder.deleteRecursively()
            else -> {
                File(folder, PENDING_MANIFEST_NAME).delete()
                indexFolder(folder, readRecord(folder))
            }
        }
    }

    private inline fun <T> changingCopies(change: () -> T): T = change().also { persistIndex() }

    private fun persistIndex() {
        if (catalog.takeChanged()) index.write(catalog.indexed())
    }

    private fun updateCatalog(folder: File, record: OfflineRecord?) {
        indexFolder(folder, record)
        mutableSnapshot.value = catalog.snapshot()
    }

    private fun publishCatalog() { if (mutableSnapshot.value != null) mutableSnapshot.value = catalog.snapshot() }

    private fun indexFolder(folder: File, record: OfflineRecord?) {
        val manifest = record?.let { ManifestStamp.of(File(folder, MANIFEST_NAME)) }
        val bytes = record?.let { it.mediaBytes + (manifest?.bytes ?: File(folder, MANIFEST_NAME).length()) }
            ?: folder.walkTopDown().filter(File::isFile).sumOf(File::length)
        val leadPages = record?.post?.media.orEmpty().take(OFFLINE_LEAD_PAGES).map { ImageRef(url = null, localPath = it.localPath, mime = it.mime) }
        catalog.update(folder, record?.post?.id, record?.owners ?: salvageOwners(folder), record?.post?.media?.size ?: 0, bytes, leadPages, manifest)
    }

    private fun postDirectory(id: PostId) = File(directory, digest("${id.source.id}:${id.sourcePostId}"))
    private fun digest(value: String) = value.toByteArray().sha256()

    private fun extension(ref: ImageRef): String = mediaFileExtension(ref.mime, ref.url)

    private class OfflineRefKey(ref: ImageRef, queue: ReferenceQueue<ImageRef>? = null) : WeakReference<ImageRef>(ref, queue) {
        private val identityHash = System.identityHashCode(ref)
        override fun hashCode(): Int = identityHash
        override fun equals(other: Any?): Boolean = this === other ||
            other is OfflineRefKey && get()?.let { it === other.get() } == true
    }

    private data class OfflineRecord(val post: Post, val sourcePost: Post, val owners: Set<String>, val mediaBytes: Long)
    private data class OfflineSourceMedia(
        val preview: ImageRef,
        val full: ImageRef?,
        val media: List<ImageRef>,
        val mediaCount: Int?,
    ) {
        val effectiveMedia: List<ImageRef> get() = media.ifEmpty { listOfNotNull(full) }
    }
    private companion object {
        const val MAX_MANIFEST_BYTES = 8L * 1024L * 1024L
        const val MANIFEST_NAME = "manifest.json"
        const val PENDING_MANIFEST_NAME = "manifest.pending"
        const val MANIFEST_VERSION = 3
        const val MAX_PARTIALS_PER_POST = 3
        val STAGED_COMPANION = Regex("""(\d+)\.part\.(.+)""")
    }
}

@Serializable
internal data class OfflineManifest(
    @SerialName("version") val version: Int,
    @SerialName("post") val post: PostStorageRecord,
    @SerialName("sourcePost") val sourcePost: PostStorageRecord,
    @SerialName("owners") val owners: List<String>,
    @SerialName("mediaBytes") val mediaBytes: List<Long>,
)

internal const val OFFLINE_LEAD_PAGES = 2

@Serializable
private class ManifestOwners(@SerialName("owners") val owners: List<JsonElement> = emptyList())

data class OfflineMediaSnapshot(
    val postCount: Int = 0,
    val mediaCount: Int = 0,
    val bytes: Long = 0L,
    val postsByOwner: Map<String, Set<PostId>> = emptyMap(),
    val availablePostIds: Set<PostId> = emptySet(),
    val leadPages: Map<PostId, List<ImageRef>> = emptyMap(),
    val partials: Map<String, Map<PostId, Long>> = emptyMap(),
)

class PartialSave(
    val identity: String,
    val keep: (Throwable) -> Boolean,
    val reuses: (ImageRef) -> Boolean = { true },
    val tail: PartialTail? = null,
    val onReused: suspend (Int) -> Unit = {},
)

class PartialTail(val from: Int, val identity: String)

class OfflineMediaAdmission internal constructor(
    internal val owner: String,
    internal val revision: Pair<Long, Long>,
)
