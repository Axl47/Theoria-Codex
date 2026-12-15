package com.theoriacodex.domain.tags

import com.theoriacodex.domain.model.SearchTagType
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey

data class TagIdentity(val source: SourceKey, val type: SearchTagType, val token: String)

fun matchIdentity(source: SourceKey, term: SearchTerm): TagIdentity =
    TagIdentity(source, term.tagType, normalizeMatchToken(term.value))

fun sourceIdentity(source: SourceKey, term: SearchTerm): TagIdentity =
    TagIdentity(source, term.tagType, sourceTagKey(source, term.value))
