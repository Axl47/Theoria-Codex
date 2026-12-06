package com.theoriacodex.app.series

import com.theoriacodex.data.repository.RemovedShelf
import com.theoriacodex.data.repository.SeriesShelf
import com.theoriacodex.data.repository.SeriesShelfRepository
import com.theoriacodex.data.repository.shelfName
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal class FakeShelves(vararg names: String) : SeriesShelfRepository {
    private var nextId = 1L
    val shelves = MutableStateFlow(names.map { SeriesShelf(nextId++, it) })
    val members = MutableStateFlow(emptyMap<SeriesId, Set<Long>>())

    fun id(name: String): Long = shelves.value.first { it.name == name }.id

    override fun observeShelves(): Flow<List<SeriesShelf>> = shelves

    override fun observeMembers(): Flow<Map<SeriesId, Set<Long>>> = members

    override suspend fun create(name: String, member: SeriesId?): SeriesShelf? {
        val named = shelfName(name)?.takeIf { wanted -> shelves.value.none { it.name == wanted } } ?: return null
        return SeriesShelf(nextId++, named).also { made ->
            shelves.update { it + made }
            if (member != null) setMember(made.id, member, true)
        }
    }

    override suspend fun rename(id: Long, name: String): Boolean {
        val named = shelfName(name) ?: return false
        if (shelves.value.any { it.name == named && it.id != id }) return false
        shelves.update { all -> all.map { if (it.id == id) it.copy(name = named) else it } }
        return true
    }

    override suspend fun remove(id: Long): RemovedShelf? {
        val shelf = shelves.value.firstOrNull { it.id == id } ?: return null
        val held = members.value.filterValues { id in it }.keys.toList()
        shelves.update { all -> all.filterNot { it.id == id } }
        members.update { all -> all.mapValues { it.value - id } }
        return RemovedShelf(shelf, held)
    }

    override suspend fun restore(removed: RemovedShelf) {
        shelves.update { (it + removed.shelf).sortedBy(SeriesShelf::id) }
        members.update { all -> all + removed.members.associateWith { all[it].orEmpty() + removed.shelf.id } }
    }

    override suspend fun setMember(id: Long, series: SeriesId, member: Boolean) {
        members.update { all -> all + (series to if (member) all[series].orEmpty() + id else all[series].orEmpty() - id) }
    }
}
