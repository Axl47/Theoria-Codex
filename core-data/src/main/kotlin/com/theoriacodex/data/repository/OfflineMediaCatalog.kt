package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import java.io.File
import java.nio.file.Path

internal class OfflineMediaCatalog {
    private data class Entry(
        val id: PostId?,
        val owners: Set<String>,
        val media: Int,
        val bytes: Long,
        val leadPages: List<ImageRef>,
        val manifest: ManifestStamp?,
    )
    private val entries = mutableMapOf<File, Entry>()
    private val partials = mutableMapOf<File, OfflinePartials.Partial>()
    private val ids = mutableMapOf<PostId, Int>()
    private val ownerFolders = mutableMapOf<String, Int>()
    private val ownerPosts = mutableMapOf<String, MutableSet<PostId>>()
    private var mediaCount = 0
    private var bytes = 0L
    private var changed = false

    fun update(
        folder: File,
        id: PostId?,
        ownerIds: Set<String>,
        media: Int,
        size: Long,
        leadPages: List<ImageRef> = emptyList(),
        manifest: ManifestStamp? = null,
    ): Boolean {
        val old = entries.remove(folder)?.also { adjust(it, -1) }
        val entry = Entry(id, ownerIds, media, size, leadPages, manifest).takeIf { id != null || size > 0L }
        entry?.let { entries[folder] = it; adjust(it, 1) }
        return (entry != old).also { if (it) changed = true }
    }

    fun takeChanged(): Boolean = changed.also { changed = false }

    fun updatePartial(folder: File, partial: OfflinePartials.Partial?) {
        if (partial == null) partials.remove(folder) else partials[folder] = partial
    }

    fun restore(folder: File, copy: IndexedCopy, belongs: (PostId) -> Boolean): Boolean {
        val id = PostId(SourceKey.parse(copy.source) ?: return false, copy.post)
        if (!belongs(id) || copy.media < 1 || copy.bytes < 1L || copy.owners.isEmpty()) return false
        if (copy.leadPages.size != minOf(copy.media, OFFLINE_LEAD_PAGES)) return false
        val root = folder.absoluteFile.toPath().normalize()
        val leadPages = copy.leadPages.map { page ->
            val path = root.resolve(page.path).normalize().takeIf { root.holds(it) } ?: return false
            ImageRef(url = null, localPath = path.toFile().absolutePath, mime = page.mime)
        }
        update(folder, id, copy.owners.toSet(), copy.media, copy.bytes, leadPages, copy.manifest)
        return true
    }

    fun indexed(): List<IndexedCopy> = entries.mapNotNull { (folder, entry) ->
        val id = entry.id ?: return@mapNotNull null
        val manifest = entry.manifest ?: return@mapNotNull null
        val root = folder.absoluteFile.toPath().normalize()
        val leadPages = entry.leadPages.map { page ->
            val path = page.localPath?.let { File(it).absoluteFile.toPath().normalize() }?.takeIf { root.holds(it) }
                ?: return@mapNotNull null
            IndexedPage(root.relativize(path).toString(), page.mime)
        }
        IndexedCopy(folder.name, id.source.id, id.sourcePostId, entry.owners.sorted(), entry.media, entry.bytes, manifest, leadPages)
    }.sortedBy(IndexedCopy::folder)

    fun foldersOwnedBy(owner: String): List<File> = entries.filterValues { owner in it.owners }.keys.toList()

    fun snapshot() = OfflineMediaSnapshot(
        ids.size, mediaCount, bytes + partials.values.sumOf { it.bytes }, ownerFolders.keys.associateWith { ownerPosts[it]?.toSet().orEmpty() }, ids.keys.toSet(),
        entries.values.mapNotNull { entry -> entry.id?.takeIf { entry.leadPages.isNotEmpty() }?.let { it to entry.leadPages } }.toMap(),
        partials.values.groupBy { it.owner }.mapValues { (_, owned) -> owned.groupBy({ it.id }, { it.bytes }).mapValues { it.value.sum() } },
    )

    fun clear() {
        changed = changed || entries.isNotEmpty()
        entries.clear()
        partials.clear()
        ids.clear()
        ownerFolders.clear()
        ownerPosts.clear()
        mediaCount = 0
        bytes = 0L
    }

    private fun adjust(entry: Entry, direction: Int) {
        entry.id?.let { ids.adjustCount(it, direction) }
        entry.owners.forEach { owner ->
            ownerFolders.adjustCount(owner, direction)
            if (entry.id != null) {
                val posts = ownerPosts.getOrPut(owner, ::mutableSetOf)
                if (direction > 0) posts += entry.id else posts -= entry.id
                if (posts.isEmpty()) ownerPosts.remove(owner)
            }
        }
        mediaCount += entry.media * direction
        bytes += entry.bytes * direction
    }

    private fun <T> MutableMap<T, Int>.adjustCount(key: T, direction: Int) {
        val count = (get(key) ?: 0) + direction
        if (count == 0) remove(key) else put(key, count)
    }
}

internal fun Path.holds(page: Path): Boolean = page.startsWith(this) && page != this
