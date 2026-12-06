package com.theoriacodex.data.android.room

import androidx.room.withTransaction
import com.theoriacodex.data.checks.SeriesArrival
import com.theoriacodex.data.checks.SeriesCheckInput
import com.theoriacodex.data.repository.EntryProgressRestore
import com.theoriacodex.data.repository.FollowedSeries
import com.theoriacodex.data.repository.NoChaptersToMoveToException
import com.theoriacodex.data.repository.PageFraction
import com.theoriacodex.data.repository.ResumableSeries
import com.theoriacodex.data.repository.SeriesRepository
import com.theoriacodex.data.repository.SeriesYearActivity
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.data.repository.carryProgress
import com.theoriacodex.data.repository.chapterCopies
import com.theoriacodex.data.repository.continueChapter
import com.theoriacodex.data.repository.readingChapters
import com.theoriacodex.data.repository.withProgress
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.PageLayout
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import com.theoriacodex.domain.series.SeriesKind
import com.theoriacodex.domain.series.seriesKind
import com.theoriacodex.domain.series.SeriesStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

internal const val NOT_LISTED = -1

class RoomSeriesRepository(
    private val database: TheoriaRoomDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) : SeriesRepository {
    private val dao = database.seriesDao()
    private val shelves = database.seriesShelfDao()

    override fun observeFollowed(): Flow<List<FollowedSeries>> = dao.observeFollowed()
        .map { rows ->
            rows.map { row ->
                val series = row.series.toStored().series
                val chapters = series.id.source.seriesKind == SeriesKind.MANGA
                FollowedSeries(
                    series = series,
                    unreadCount = if (chapters) row.unreadChapters else row.unreadCount,
                    entryCount = if (chapters) row.listedChapters else row.entryCount,
                    followedAtEpochMs = row.series.followedAtEpochMs,
                    lastReadAtEpochMs = row.lastReadAtEpochMs,
                    lastUpdatedAtEpochMs = row.lastUpdatedAtEpochMs,
                    started = row.started,
                )
            }.sortedWith(FOLLOWED_ORDER)
        }
        .distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun observeResumable(): Flow<ResumableSeries?> =
        combine(dao.observeResumable(), dao.observeResumableEntries()) { candidates, rows ->
            val bySeries = rows.groupBy { it.entry.source to it.entry.seriesAddress }
            if (bySeries.size != candidates.size || candidates.any { (it.source to it.address) !in bySeries }) return@combine null
            Resolved(
                candidates.map { candidate ->
                    val listed = bySeries.getValue(candidate.source to candidate.address)
                    val entries = listed.map { it.entry.toStored() }
                    Triple(candidate.toStored().copy(lastOpenedEntry = listed.first().openedEntry), entries, entries.mapNotNull { it.lastReadAtEpochMs }.max())
                }.sortedWith(compareByDescending<Triple<StoredSeries, List<StoredSeriesEntry>, Long>> { it.third }
                    .thenBy { it.first.series.id.source.id }.thenBy { it.first.series.id.address })
                    .firstNotNullOfOrNull { (stored, entries, lastReadAt) ->
                        continueChapter(stored, entries)?.takeIf { !it.done }?.let { ResumableSeries(stored.series, it.entry, lastReadAt) }
                    },
            )
        }.filterNotNull().map { it.resumable }.distinctUntilChanged().flowOn(Dispatchers.Default)

    private class Resolved(val resumable: ResumableSeries?)

    override fun observeLastReadAt(): Flow<Long?> = dao.observeLastReadAt().map<Long?, Long?> { it }.distinctUntilChanged()

    override fun observeHasFollowed(): Flow<Boolean> = dao.observeHasFollowed().distinctUntilChanged()

    override fun observeFollowedIds(): Flow<List<SeriesId>> = dao.observeFollowedKeys()
        .map { rows -> rows.map { SeriesId(SourceKey.parseOrThrow(it.source), it.address) } }
        .distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun observeCheckInputs(): Flow<List<SeriesCheckInput>> = dao.observeArrivals()
        .map { rows ->
            rows.groupBy { it.source to it.address }.map { (key, group) ->
                val id = SeriesId(SourceKey.parseOrThrow(key.first), key.second)
                val chapters = group.arrivalChapters(id.source.seriesKind)
                val arrivals = chapters.mapNotNull { copies ->
                    copies.mapNotNull { it.firstSeenAtEpochMs }.minOrNull()
                        ?.let { SeriesArrival(it, copies.any { row -> row.read == true } || copies.all { row -> (row.sourceOrder ?: 0) < 0 }) }
                }
                SeriesCheckInput(id, group.first().title, chapters.count { copies -> copies.any { it.read == true } }, arrivals)
            }
        }
        .distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun observeSeries(id: SeriesId): Flow<StoredSeries?> = dao.observeSeries(id.source.id, id.address)
        .map<SeriesEntity?, StoredSeries?> { it?.toStored() }
        .distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun observeEntries(id: SeriesId): Flow<List<StoredSeriesEntry>> = dao.observeEntries(id.source.id, id.address)
        .map { rows -> rows.map(SeriesEntryEntity::toStored) }
        .distinctUntilChanged().flowOn(Dispatchers.Default)

    override suspend fun series(id: SeriesId): StoredSeries? =
        withContext(Dispatchers.IO) { dao.series(id.source.id, id.address) }?.toStored()

    override suspend fun entries(id: SeriesId): List<StoredSeriesEntry> =
        withContext(Dispatchers.IO) { dao.entries(id.source.id, id.address) }.map(SeriesEntryEntity::toStored)

    override suspend fun listedEntry(id: SeriesId, address: String): StoredSeriesEntry? =
        withContext(Dispatchers.IO) { dao.listedEntry(id.source.id, id.address, address) }?.toStored()

    override suspend fun storedEntry(id: SeriesId, address: String): StoredSeriesEntry? =
        withContext(Dispatchers.IO) { dao.entry(id.source.id, id.address, address) }?.toStored()

    override suspend fun store(series: Series, entries: List<SeriesEntry>?): List<SeriesEntry> =
        database.withTransaction { write(series, entries) }

    override suspend fun storeIfAbsent(series: Series): Boolean = database.withTransaction {
        val absent = dao.series(series.id.source.id, series.id.address) == null
        if (absent) dao.upsertSeries(StoredSeries(series).toEntity())
        absent
    }

    override suspend fun hasAnyProgress(id: SeriesId): Boolean = database.withTransaction {
        dao.series(id.source.id, id.address)?.toStored()?.lastOpenedEntry != null ||
            dao.allEntries(id.source.id, id.address).any { it.toStored().hasProgress }
    }

    private fun write(series: Series, entries: List<SeriesEntry>?): List<SeriesEntry> {
        val id = series.id
        val before = dao.series(id.source.id, id.address)?.toStored() ?: StoredSeries(series)
        val stored = before.copy(series = series.keeping(before.series))
        if (!entries.isNullOrEmpty()) return storeEntries(stored, entries)
        dao.upsertSeries(stored.toEntity())
        return emptyList()
    }

    override suspend fun storeEntries(id: SeriesId, entries: List<SeriesEntry>, seriesMemo: String?): List<SeriesEntry> =
        database.withTransaction {
            val stored = dao.series(id.source.id, id.address)?.toStored() ?: return@withTransaction emptyList()
            val withMemo = stored.copy(series = stored.series.copy(memo = seriesMemo ?: stored.series.memo))
            when {
                entries.isNotEmpty() -> storeEntries(withMemo, entries)
                withMemo != stored -> emptyList<SeriesEntry>().also { dao.upsertSeries(withMemo.toEntity()) }
                else -> emptyList()
            }
        }

    private fun storeEntries(stored: StoredSeries, entries: List<SeriesEntry>): List<SeriesEntry> {
        val id = stored.series.id
        val now = clock()
        val current = entries.distinctBy { it.address }
        val listed = current.mapTo(HashSet()) { it.address }
        val known = dao.allEntries(id.source.id, id.address).map(SeriesEntryEntity::toStored).associateBy { it.entry.address }
        val moved = movedEntries(current.partition { it.address in known }, known.values.filter { it.entry.address !in listed })
        val newEntries = current.filter { it.address !in known && it.address !in moved }
        val fresh = when {
            newEntries.size != current.size -> newEntries
            known.isEmpty() -> datedAfterFollowing(stored, newEntries)
            else -> emptyList()
        }
        val announced = fresh.oneCopyEach(stored, current, newEntries.mapTo(HashSet()) { it.address })
        val heldBack = (newEntries - fresh.toSet()).mapTo(HashSet()) { it.address }
        val heldBackAt = minOf(now, if (known.isEmpty()) stored.followedAtEpochMs ?: now else known.values.minOf { it.firstSeenAtEpochMs })
        val rows = current.mapIndexed { order, entry ->
            val kept = known[entry.address]
            val before = kept ?: moved[entry.address]
            val listed = if (entry.memo == null && kept?.entry?.memo != null) entry.copy(memo = kept.entry.memo) else entry
            (before?.copy(entry = listed, sourceOrder = order)
                ?: StoredSeriesEntry(listed, order, firstSeenAtEpochMs = if (entry.address in heldBack) heldBackAt else now))
        }
        val dropped = known.values.filter { it.entry.address !in listed && it.sourceOrder != NOT_LISTED }.map { it.copy(sourceOrder = NOT_LISTED) }
        val reopened = moved.entries.firstOrNull { it.value.entry.address == stored.lastOpenedEntry }?.key
        dao.upsertSeries(stored.copy(lastOpenedEntry = reopened ?: stored.lastOpenedEntry, checkedAtEpochMs = now).toEntity())
        dao.upsertEntries((rows + dropped).map { it.toEntity(id) })
        return announced
    }

    override suspend fun setFollowed(id: SeriesId, followed: Boolean) = update(id) {
        if (it.followed == followed) it else it.copy(followed = followed, followedAtEpochMs = if (followed) clock() else null)
    }

    override suspend fun setReadingMode(id: SeriesId, mode: GalleryReadingMode) = update(id) { it.copy(readingMode = mode) }

    override suspend fun setDownloadNewChapters(id: SeriesId, on: Boolean) = update(id) { it.copy(downloadNewChapters = on) }

    override suspend fun setPreferredGroup(id: SeriesId, group: String?) = update(id) { it.copy(preferredGroup = group?.trim()?.ifEmpty { null }) }

    override suspend fun setChaptersShareFirstPage(id: SeriesId) = update(id) { it.copy(chaptersShareFirstPage = true) }

    override suspend fun setAllRead(id: SeriesId, read: Boolean): EntryProgressRestore = database.withTransaction {
        val current = dao.entries(id.source.id, id.address).map(SeriesEntryEntity::toStored)
        val changedBefore = current.filter { it.withReadState(null, read) != null }
        val seriesBefore = dao.series(id.source.id, id.address)?.toStored()
        val clearLastOpened = !read && seriesBefore?.lastOpenedEntry != null
        if (read) {
            if (changedBefore.isNotEmpty()) dao.markAllRead(id.source.id, id.address)
        } else {
            if (changedBefore.isNotEmpty()) dao.markAllUnread(id.source.id, id.address)
            if (clearLastOpened) dao.clearLastOpenedEntry(id.source.id, id.address)
        }
        EntryProgressRestore(changedBefore, restoreLastOpened = clearLastOpened, lastOpenedEntry = seriesBefore?.lastOpenedEntry)
    }

    override suspend fun setEntriesRead(id: SeriesId, entryAddresses: List<String>, read: Boolean): EntryProgressRestore {
        if (entryAddresses.isEmpty()) return EntryProgressRestore()
        val targets = entryAddresses.toHashSet()
        return database.withTransaction {
            val current = dao.entries(id.source.id, id.address).map(SeriesEntryEntity::toStored)
            val changedPairs = current.mapNotNull { before -> before.withReadState(targets, read)?.let { before to it } }
            if (changedPairs.isNotEmpty()) dao.upsertEntries(changedPairs.map { (_, after) -> after.toEntity(id) })
            val seriesBefore = dao.series(id.source.id, id.address)?.toStored()
            val clearLastOpened = !read && seriesBefore?.lastOpenedEntry in targets
            if (clearLastOpened) dao.clearLastOpenedEntry(id.source.id, id.address)
            EntryProgressRestore(
                entries = changedPairs.map { (before, _) -> before },
                restoreLastOpened = clearLastOpened,
                lastOpenedEntry = seriesBefore?.lastOpenedEntry,
            )
        }
    }

    override suspend fun restoreProgress(id: SeriesId, restore: EntryProgressRestore) {
        if (restore.isEmpty) return
        val byAddress = restore.entries.associateBy { it.entry.address }
        database.withTransaction {
            val restored = dao.entries(id.source.id, id.address)
                .map(SeriesEntryEntity::toStored)
                .mapNotNull { current ->
                    val target = byAddress[current.entry.address] ?: return@mapNotNull null
                    val next = current.copy(read = target.read, position = target.position, length = target.length, pageFraction = target.pageFraction)
                    next.takeIf { it != current }?.toEntity(id)
                }
            if (restored.isNotEmpty()) dao.upsertEntries(restored)
            if (restore.restoreLastOpened && restore.lastOpenedEntry != null) {
                val series = dao.series(id.source.id, id.address)?.toStored()
                if (series != null && series.lastOpenedEntry == null) {
                    dao.upsertSeries(series.copy(lastOpenedEntry = restore.lastOpenedEntry).toEntity())
                }
            }
        }
    }

    override suspend fun recordProgress(id: SeriesId, entryAddress: String, position: Long, length: Long?, pageOffset: Float?) {
        database.withTransaction {
            val entry = dao.entry(id.source.id, id.address, entryAddress)?.toStored() ?: return@withTransaction
            val series = dao.series(id.source.id, id.address)?.toStored() ?: return@withTransaction
            val opened = series.lastOpenedEntry != entryAddress
            if (opened) dao.upsertSeries(series.copy(lastOpenedEntry = entryAddress).toEntity())
            val progressed = if (length == null || length <= 0) entry else entry.withProgress(position, length, id.source.seriesKind, pageOffset)
            if (opened || progressed != entry) dao.upsertEntries(listOf(progressed.copy(lastReadAtEpochMs = clock()).toEntity(id)))
        }
    }

    override suspend fun moveSeries(from: SeriesId, to: Series, entries: List<SeriesEntry>): Boolean {
        if (from == to.id) return false
        return database.withTransaction {
            val old = dao.series(from.source.id, from.address)?.toStored() ?: return@withTransaction false
            val oldEntries = dao.allEntries(from.source.id, from.address).map(SeriesEntryEntity::toStored)
            if (entries.isEmpty() && oldEntries.any(StoredSeriesEntry::hasProgress)) throw NoChaptersToMoveToException()
            write(to, entries)
            val target = dao.series(to.id.source.id, to.id.address).toStored()
            val (moved, changed) = carryProgress(old, oldEntries, target, dao.entries(to.id.source.id, to.id.address).map(SeriesEntryEntity::toStored))
            if (moved != target) dao.upsertSeries(moved.toEntity())
            dao.upsertEntries(changed.map { it.toEntity(to.id) })
            shelves.insertMembers(shelves.shelvesOf(from.source.id, from.address).map { SeriesShelfMemberEntity(it.shelfId, to.id.source.id, to.id.address) })
            dao.deleteSeries(from.source.id, from.address)
            true
        }
    }

    override suspend fun seriesActivityInRange(startEpochMs: Long, endEpochMs: Long): List<SeriesYearActivity> =
        database.withTransaction {
            val entries = dao.entriesReadInRange(startEpochMs, endEpochMs).groupBy { it.source to it.seriesAddress }
            dao.seriesReadInRange(startEpochMs, endEpochMs).mapNotNull { series ->
                val read = entries[series.source to series.address] ?: return@mapNotNull null
                SeriesYearActivity(series.toStored(), read.map(SeriesEntryEntity::toStored))
            }
        }

    override fun observeReadActivityTimestamps(): Flow<List<Long>> =
        dao.observeReadActivityTimestamps().distinctUntilChanged().flowOn(Dispatchers.Default)

    private suspend fun update(id: SeriesId, change: (StoredSeries) -> StoredSeries) {
        database.withTransaction {
            val stored = dao.series(id.source.id, id.address)?.toStored() ?: return@withTransaction
            val changed = change(stored)
            if (changed != stored) dao.upsertSeries(changed.toEntity())
        }
    }
}

private val SeriesEntry.release: Pair<Float, String?>? get() = number?.let { it to translatorGroup }

private fun StoredSeriesEntry.withReadState(targets: Set<String>?, read: Boolean): StoredSeriesEntry? {
    if (targets != null && entry.address !in targets) return null
    val next = if (read) copy(read = true) else copy(read = false, position = 0)
    return next.takeIf { it != this }
}

private fun movedEntries(listed: Pair<List<SeriesEntry>, List<SeriesEntry>>, dropped: List<StoredSeriesEntry>): Map<String, StoredSeriesEntry> {
    val (kept, added) = listed
    val taken = kept.mapNotNullTo(HashSet()) { it.release }
    val droppedBy = dropped.groupBy { it.entry.release }
    return added.groupBy { it.release }.mapNotNull { (release, entries) ->
        val before = droppedBy[release]?.singleOrNull()
        if (release == null || release in taken || before == null) null else entries.singleOrNull()?.let { it.address to before }
    }.toMap()
}

private fun datedAfterFollowing(stored: StoredSeries, entries: List<SeriesEntry>): List<SeriesEntry> {
    val since = (stored.followedAtEpochMs ?: return emptyList()) - DATE_SLACK_MS
    return entries.filter { entry -> entry.uploadedAtEpochMs?.let { it > since } == true }
}

private const val DATE_SLACK_MS = 24 * 60 * 60 * 1_000L

private val FOLLOWED_ORDER = compareBy<FollowedSeries> { it.unreadCount == 0 }.thenByDescending { it.unreadCount }
    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.series.title }.thenBy { it.series.id.source.id }.thenBy { it.series.id.address }

private fun List<SeriesArrivalRow>.arrivalChapters(kind: SeriesKind): List<List<SeriesArrivalRow>> {
    val entries = filter { it.entryAddress != null }
    if (kind != SeriesKind.MANGA) return entries.map(::listOf)
    val byAddress = entries.associateBy { it.entryAddress }
    return entries.map { row ->
        StoredSeriesEntry(SeriesEntry(row.entryAddress!!, "", row.number, row.translatorGroup), row.sourceOrder ?: NOT_LISTED, row.firstSeenAtEpochMs ?: 0L)
    }.chapterCopies().map { copies -> copies.map { byAddress.getValue(it.entry.address) } }
}

private fun List<SeriesEntry>.oneCopyEach(stored: StoredSeries, current: List<SeriesEntry>, added: Set<String>): List<SeriesEntry> {
    if (isEmpty() || stored.series.id.source.seriesKind != SeriesKind.MANGA) return this
    val listed = current.mapIndexed { order, entry -> StoredSeriesEntry(entry, order, 0L) }
    val held = listed.readingChapters(stored, anchor = null).flatMapTo(HashSet()) { chapter ->
        when {
            chapter.copies.size == 1 -> emptyList()
            chapter.addresses.all(added::contains) -> chapter.addresses - chapter.entry.entry.address
            else -> chapter.addresses
        }
    }
    return filterNot { it.address in held }
}

internal fun SeriesEntity.toStored() = StoredSeries(
    series = Series(
        id = SeriesId(SourceKey.parseOrThrow(source), address),
        title = title,
        coverUrl = coverUrl,
        author = author,
        genres = genres.lines().filter(String::isNotBlank),
        language = language,
        description = description,
        status = SeriesStatus.entries.firstOrNull { it.name == status } ?: SeriesStatus.UNKNOWN,
        memo = memo,
    ),
    followed = followed,
    readingMode = readingMode?.let { name -> GalleryReadingMode.entries.firstOrNull { it.name == name } },
    lastOpenedEntry = lastOpenedEntry,
    downloadNewChapters = downloadNew,
    chaptersShareFirstPage = chaptersShareFirstPage,
    followedAtEpochMs = followedAtEpochMs,
    checkedAtEpochMs = checkedAtEpochMs,
    preferredGroup = preferredGroup,
    pageLayout = pageLayout?.let { name -> PageLayout.entries.firstOrNull { it.name == name } },
)

internal fun StoredSeries.toEntity() = SeriesEntity(
    series.id.source.id,
    series.id.address,
    series.title,
    series.coverUrl,
    series.author,
    series.genres.joinToString("\n"),
    series.language,
    followed,
    readingMode?.name,
    lastOpenedEntry,
    series.description,
    series.status.takeUnless { it == SeriesStatus.UNKNOWN }?.name,
    downloadNewChapters,
    chaptersShareFirstPage,
    followedAtEpochMs,
    series.memo,
    checkedAtEpochMs,
    preferredGroup,
    pageLayout?.name,
)

private fun Series.keeping(stored: Series): Series = copy(
    description = description ?: stored.description,
    status = status.takeUnless { it == SeriesStatus.UNKNOWN } ?: stored.status,
    memo = memo ?: stored.memo,
)

internal fun SeriesEntryEntity.toStored() = StoredSeriesEntry(
    entry = SeriesEntry(address, name, number, translatorGroup, uploadedAtEpochMs, memo),
    sourceOrder = sourceOrder,
    firstSeenAtEpochMs = firstSeenAtEpochMs,
    read = read,
    position = lastPage,
    length = pageCount,
    lastReadAtEpochMs = lastReadAtEpochMs,
    pageFraction = PageFraction.of(lastPage, pageOffset),
)

internal fun StoredSeriesEntry.toEntity(series: SeriesId) = SeriesEntryEntity(
    series.source.id,
    series.address,
    entry.address,
    entry.name,
    entry.number,
    entry.translatorGroup,
    entry.uploadedAtEpochMs,
    sourceOrder,
    firstSeenAtEpochMs,
    read,
    position,
    length,
    lastReadAtEpochMs,
    entry.memo,
    pageOffset,
)
