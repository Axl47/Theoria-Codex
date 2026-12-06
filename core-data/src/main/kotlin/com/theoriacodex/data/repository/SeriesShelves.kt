package com.theoriacodex.data.repository

import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.flow.Flow

data class SeriesShelf(val id: Long, val name: String)

data class RemovedShelf(val shelf: SeriesShelf, val members: List<SeriesId>)

interface SeriesShelfRepository {
    fun observeShelves(): Flow<List<SeriesShelf>>

    fun observeMembers(): Flow<Map<SeriesId, Set<Long>>>

    suspend fun create(name: String, member: SeriesId? = null): SeriesShelf?

    suspend fun rename(id: Long, name: String): Boolean

    suspend fun remove(id: Long): RemovedShelf?

    suspend fun restore(removed: RemovedShelf)

    suspend fun setMember(id: Long, series: SeriesId, member: Boolean)
}

const val MAX_SHELF_NAME_LENGTH = 40

fun shelfName(name: String): String? = name.trim().takeIf { it.isNotEmpty() && it.length <= MAX_SHELF_NAME_LENGTH }
