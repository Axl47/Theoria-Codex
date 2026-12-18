package com.theoriacodex.domain.model

import com.theoriacodex.domain.tags.normalizeMatchToken

const val NHENTAI_TAG_NAMESPACE = "tag"
const val NHENTAI_LANGUAGE_NAMESPACE = "language"
const val NHENTAI_FULL_COLOR_TAG = "full color"

private val NHENTAI_LANGUAGE_FILTER_TAGS = setOf("english", "chinese", "japanese")

val SearchTerm.nhentaiLanguageFilterTag: String?
    get() = normalizeMatchToken(value).takeIf {
        (facet == SearchFacet.LANGUAGE || isPortableGeneralTag) && it in NHENTAI_LANGUAGE_FILTER_TAGS
    }

val SearchTerm.isNhentaiFullColorFilter: Boolean
    get() = facet == SearchFacet.TAG && sourceNamespace in setOf(null, NHENTAI_TAG_NAMESPACE) &&
        normalizeMatchToken(value) == NHENTAI_FULL_COLOR_TAG

fun Query.directNhentaiGalleryId(): String? {
    if (mode != QueryMode.Unified && mode != QueryMode.Source(SourceKey.NHENTAI)) return null
    if (excludeTerms.isNotEmpty()) return null
    val term = includeTerms
        .filterNot { it.nhentaiLanguageFilterTag != null || it.isNhentaiFullColorFilter }
        .singleOrNull() ?: return null
    if (!term.isPortableGeneralTag) return null
    return term.value.trim().takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
}
