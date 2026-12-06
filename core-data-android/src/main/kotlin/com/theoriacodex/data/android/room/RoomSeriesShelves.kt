package com.theoriacodex.data.android.room

import androidx.room.withTransaction
import com.theoriacodex.data.repository.RemovedShelf
import com.theoriacodex.data.repository.SeriesShelf
import com.theoriacodex.data.repository.SeriesShelfRepository
import com.theoriacodex.data.repository.shelfName
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

class RoomSeriesShelves(private val database: TheoriaRoomDatabase) : SeriesShelfRepository {
    private val dao = database.seriesShelfDao()

    override fun observeShelves(): Flow<List<SeriesShelf>> = dao.observeShelves()
        .map { rows -> rows.map { SeriesShelf(it.id, it.name) } }
        .distinctUntilChanged().flowOn(Dispatchers.Default)

    override fun observeMembers(): Flow<Map<SeriesId, Set<Long>>> = dao.observeMembers()
        .map { rows ->
            rows.mapNotNull { row -> SourceKey.parse(row.source)?.let { SeriesId(it, row.address) to row.shelfId } }
                .groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }
        }
        .distinctUntilChanged().flowOn(Dispatchers.Default)

    override suspend fun create(name: String, member: SeriesId?): SeriesShelf? {
        val named = shelfName(name) ?: return null
        return database.withTransaction {
            dao.insertShelf(SeriesShelfEntity(0, named)).takeIf { it > 0 }?.let { id ->
                if (member != null && dao.seriesExists(member.source.id, member.address)) {
                    dao.insertMembers(listOf(SeriesShelfMemberEntity(id, member.source.id, member.address)))
                }
                SeriesShelf(id, named)
            }
        }
    }

    override suspend fun rename(id: Long, name: String): Boolean {
        val named = shelfName(name) ?: return false
        return database.withTransaction {
            val taken = dao.shelfNamed(named)
            when {
                taken == id -> true
                taken != null -> false
                else -> dao.renameShelf(id, named) > 0
            }
        }
    }

    override suspend fun remove(id: Long): RemovedShelf? = database.withTransaction {
        val shelf = dao.shelves().firstOrNull { it.id == id } ?: return@withTransaction null
        val members = dao.membersOf(id).mapNotNull { row -> SourceKey.parse(row.source)?.let { SeriesId(it, row.address) } }
        dao.deleteShelf(id)
        RemovedShelf(SeriesShelf(shelf.id, shelf.name), members)
    }

    override suspend fun restore(removed: RemovedShelf) {
        database.withTransaction {
            val id = dao.shelfNamed(removed.shelf.name)
                ?: dao.insertShelf(SeriesShelfEntity(removed.shelf.id, removed.shelf.name)).takeIf { it > 0 }
                ?: dao.insertShelf(SeriesShelfEntity(0, removed.shelf.name))
            dao.insertMembers(
                removed.members.filter { dao.seriesExists(it.source.id, it.address) }
                    .map { SeriesShelfMemberEntity(id, it.source.id, it.address) },
            )
        }
    }

    override suspend fun setMember(id: Long, series: SeriesId, member: Boolean) {
        database.withTransaction {
            if (!member) dao.deleteMember(id, series.source.id, series.address)
            else if (dao.seriesExists(series.source.id, series.address) && dao.shelves().any { it.id == id }) {
                dao.insertMembers(listOf(SeriesShelfMemberEntity(id, series.source.id, series.address)))
            }
        }
    }
}
