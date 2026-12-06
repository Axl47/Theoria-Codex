package com.theoriacodex.data.checks

import com.theoriacodex.domain.model.SourceKey

@JvmInline
value class CheckUnitId(val value: String) {
    override fun toString(): String = value
}

enum class CheckUnitKind { SERIES, CREATOR, SEARCH }

data class CheckMember(val key: String, val source: SourceKey?)

data class CheckedUnit(
    val id: CheckUnitId,
    val kind: CheckUnitKind,
    val title: String,
    val unread: Int,
    val unannounced: Boolean,
    val comeback: Boolean,
    val unannouncedThrough: Long?,
    val witness: String?,
    val lastActivityAtEpochMs: Long?,
    val members: List<CheckMember>,
)

internal fun digest(ids: List<String>): String = "${ids.size}:${ids.hashCode()}"
