package com.theoriacodex.domain.model

import com.theoriacodex.domain.tags.normalizeMatchToken

const val NHENTAI_TAG_NAMESPACE = "tag"
const val NHENTAI_LANGUAGE_NAMESPACE = "language"
const val NHENTAI_FULL_COLOR_TAG = "full color"

enum class NhentaiLanguageFilter(val tag: String?) {
    ANY(null),
    ENGLISH("english"),
    CHINESE("chinese"),
    JAPANESE("japanese"),
}

val SearchTerm.nhentaiLanguageFilter: NhentaiLanguageFilter?
    get() {
        if (facet != SearchFacet.LANGUAGE && !isPortableGeneralTag) return null
        val token = normalizeMatchToken(value)
        return NhentaiLanguageFilter.entries.firstOrNull { it.tag == token }
    }

val SearchTerm.isNhentaiFullColorFilter: Boolean
    get() = facet == SearchFacet.TAG && sourceNamespace in setOf(null, NHENTAI_TAG_NAMESPACE) &&
        normalizeMatchToken(value) == NHENTAI_FULL_COLOR_TAG

fun Query.directNhentaiGalleryId(): String? {
    if (excludeTerms.isNotEmpty()) return null
    val term = includeTerms
        .filterNot { it.nhentaiLanguageFilter != null || it.isNhentaiFullColorFilter }
        .singleOrNull() ?: return null
    if (!term.isPortableGeneralTag) return null
    return term.value.trim().takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
}
