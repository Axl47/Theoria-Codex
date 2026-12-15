package com.theoriacodex.domain.series

import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.source.CustomSourceIds

enum class SeriesKind {
    MANGA,

    ANIME,
}

fun SeriesKind.extensionSourceKey(id: Long): SourceKey = SourceKey.parseOrThrow(
    when (this) {
        SeriesKind.MANGA -> CustomSourceIds.MIHON_PREFIX
        SeriesKind.ANIME -> CustomSourceIds.ANIYOMI_PREFIX
    } + id,
)

val SourceKey.seriesKind: SeriesKind
    get() = if (CustomSourceIds.isNumbered(id, CustomSourceIds.ANIYOMI_PREFIX)) SeriesKind.ANIME else SeriesKind.MANGA

fun SourceKey.isExtensionSource(): Boolean = CustomSourceIds.isExtension(id)
