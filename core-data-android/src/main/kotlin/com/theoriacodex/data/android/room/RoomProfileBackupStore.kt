package com.theoriacodex.data.android.room

import androidx.room.withTransaction
import com.theoriacodex.data.repository.BackupLibrary
import com.theoriacodex.data.repository.BackupSeries
import com.theoriacodex.data.repository.LikedPost
import com.theoriacodex.data.repository.ProfileBackupStore
import com.theoriacodex.data.repository.SmartRuleCodec
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.RecentPostEntry
import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.data.repository.SERIES_ENTRY_MOVED_ORDER
import com.theoriacodex.data.repository.movedEntries
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.data.storage.RecentSearchPayloadCodec
import com.theoriacodex.domain.model.Codex
import com.theoriacodex.domain.model.CodexAutomaticTag
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.sourceTagKey

class RoomProfileBackupStore(
    private val database: TheoriaRoomDatabase,
) : ProfileBackupStore {
    private val dao = database.codexLikesDao()
    private val recents = database.recentsDao()
    private val sharedPosts = SharedPosts(database)
    private val recentsWriter = RecentsWriter(recents, sharedPosts)
    private val series = database.seriesDao()
    private val shelves = database.seriesShelfDao()

    override suspend fun snapshot(includeRecents: Boolean): BackupLibrary = database.withTransaction {
        val codices = dao.codices().map { row ->
            Codex(row.codexId, row.name, row.createdAtEpochMs,
                dao.automaticTagsForCodex(row.codexId).map {
                    CodexAutomaticTag(SourceKey.parseOrThrow(it.source), it.tagDisplay, it.groupIndex)
                }.sortedWith(compareBy<CodexAutomaticTag> { it.source }.thenBy { it.groupIndex }
                    .thenBy { sourceTagKey(it.source, it.tag) }),
                row.smartRule?.let(SmartRuleCodec::decode))
        }
        val items = dao.codexItems().map {
            CodexItem(it.codexId, PostId(SourceKey.parseOrThrow(it.source), it.sourcePostId), it.savedAtEpochMs)
        }
        val likes = dao.allLikes().map { row ->
            LikedPost(row.profileId, PostId(SourceKey.parseOrThrow(row.source), row.sourcePostId), row.likedAtEpochMs,
                LikedTagsCodec.decode(row.tagsJson))
        }
        val watchedRows = if (includeRecents) recents.watched() else emptyList()
        val referencedIds = items.map { it.postId }.toSet() + likes.map { it.postId } + watchedRows.map {
            PostId(SourceKey.parseOrThrow(it.source), it.sourcePostId)
        }
        val likesById = likes.associateBy { it.postId }
        val posts = referencedIds.map { id ->
            dao.post(id.source.id, id.sourcePostId)?.let(LocalPostPayloadCodec::decode)
                ?: legacyLikedPost(requireNotNull(likesById[id]) { "Saved post payload is missing" })
        }
        val postsById = posts.associateBy { it.id }
        val shelfRows = shelves.shelves()
        val shelfNames = shelfRows.associate { it.id to it.name }
        val shelvesOf = shelves.members().groupBy({ it.source to it.address }, { it.shelfId })
        val keptSeries = series.keptSeries().map { row ->
            BackupSeries(
                row.toStored(), series.allEntries(row.source, row.address).map(SeriesEntryEntity::toStored),
                shelvesOf[row.source to row.address].orEmpty().sorted().mapNotNull(shelfNames::get),
            )
        }
        BackupLibrary(codices, items, posts, likes,
            watchedRows.map {
                RecentPostEntry(postsById.getValue(PostId(SourceKey.parseOrThrow(it.source), it.sourcePostId)),
                    it.viewedAtEpochMs, ViewerStreamSource.valueOf(it.origin), it.originQueryHash,
                    RecentPostSection.valueOf(it.section), it.maxViewedMediaNumber)
            },
            if (includeRecents) recents.searches().map(RecentSearchEntity::toDomain) else emptyList(),
            keptSeries,
            shelfRows.map(SeriesShelfEntity::getName),
        )
    }

    override suspend fun merge(library: BackupLibrary): Int =
        database.withTransaction {
            var collectionsAdded = 0
            library.posts.forEach(sharedPosts::insertIfMissing)
            var displayOrder = dao.codices().size
            library.codices.forEach { codex ->
                if (dao.insertCodex(codex.toEntity(displayOrder)) != -1L) {
                    displayOrder += 1
                    collectionsAdded += 1
                    dao.insertAutomaticTags(codex.automaticTags.map { it.toEntity(codex.codexId) })
                }
            }
            library.items.forEach { item -> dao.insertCodexItem(item.toEntity()) }
            library.likes.forEach { like ->
                val systemCodexId = ProfileLibraryIds.likes(like.profileId)
                if (dao.insertCodex(CodexEntity(systemCodexId, "Likes", like.likedAtEpochMs, displayOrder, null)) != -1L) {
                    displayOrder += 1
                }
                dao.insertCodexItem(CodexItemEntity(systemCodexId, like.postId.source.id,
                    like.postId.sourcePostId, like.likedAtEpochMs))
                dao.insertLike(like.toEntity())
            }
            mergeRecents(library)
            library.shelves.forEach(::shelfId)
            library.series.forEach(::mergeSeries)
            collectionsAdded
        }

    private fun mergeSeries(backup: BackupSeries) {
        val stored = backup.series
        val id = stored.series.id
        val listing = series.entries(id.source.id, id.address).map { it.toStored().entry }
        val moved = movedEntries(listing, backup.entries.associateBy { it.entry.address })
        val movedAddresses = moved.values.mapTo(HashSet()) { it.entry.address }
        val opened = moved.entries.firstOrNull { it.value.entry.address == stored.lastOpenedEntry }?.key ?: stored.lastOpenedEntry
        if (series.insertSeries(stored.toEntity()) == -1L) {
            series.mergeRestoredSeries(
                id.source.id, id.address, stored.followed, stored.readingMode?.name, opened, stored.downloadNewChapters,
                stored.followedAtEpochMs, stored.series.memo, stored.preferredGroup, stored.pageLayout?.name,
            )
        }
        shelves.insertMembers(backup.shelves.map { SeriesShelfMemberEntity(shelfId(it), id.source.id, id.address) })
        val onDevice = series.allEntries(id.source.id, id.address).mapTo(HashSet()) { it.address }
        val (known, missing) = backup.entries.partition { it.entry.address in onDevice }
        val restored = known.associate { it.entry.address to it } + moved.mapValues { (_, row) -> row.copy(entry = row.entry.copy(memo = null, season = null)) }
        restored.forEach { (address, row) ->
            series.mergeRestoredEntry(id.source.id, id.address, address, row.read, row.position, row.length, row.lastReadAtEpochMs, row.entry.memo, row.pageOffset, row.entry.season)
        }
        series.insertEntries(
            missing.map {
                val restoredOrder = if (it.moved || it.entry.address in movedAddresses) SERIES_ENTRY_MOVED_ORDER else NOT_LISTED
                (if (onDevice.isEmpty()) it else it.copy(sourceOrder = restoredOrder)).toEntity(id)
            },
        )
    }

    private fun shelfId(name: String): Long = shelves.shelfNamed(name) ?: shelves.insertShelf(SeriesShelfEntity(0, name))

    private fun mergeRecents(library: BackupLibrary) {
        library.watched.asReversed().forEach { entry ->
            val id = entry.post.id
            val existing = recents.watched(id.source.id, id.sourcePostId, entry.section.name)
            if (existing == null || entry.viewedAtEpochMs > existing.viewedAtEpochMs) {
                recentsWriter.upsertWatched(id, entry.section.name, entry.viewedAtEpochMs, entry.origin.name,
                    entry.originQueryHash, maxOf(entry.maxViewedMediaNumber, existing?.maxViewedMediaNumber ?: 1))
            } else {
                recents.raiseWatchedMediaProgress(id.source.id, id.sourcePostId, entry.section.name, entry.maxViewedMediaNumber)
            }
        }
        library.searches.asReversed().forEach { entry ->
            val existing = recents.search(entry.queryHash)
            if (existing == null || entry.searchedAtEpochMs > existing.searchedAtEpochMs) {
                recentsWriter.upsertSearch(entry.queryHash, RecentSearchPayloadCodec.encodeJson(entry), entry.searchedAtEpochMs)
            }
        }
        recentsWriter.trimWatched(DEFAULT_RECENT_WATCHED_LIMIT)
        recentsWriter.trimSearches(DEFAULT_RECENT_SEARCH_LIMIT)
    }
}

private fun legacyLikedPost(like: LikedPost) = Post(
    id = like.postId,
    preview = ImageRef(null, null, null),
    full = null,
    pageUrl = null,
    width = null,
    height = null,
    canonicalTags = like.tags,
    rawTags = like.tags,
    authorName = null,
    createdAtEpochMs = null,
)
