package com.theoriacodex.domain.tags

import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SearchTerm
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.vision.PredictedTag
import com.theoriacodex.domain.vision.PredictedTagIndex
import com.theoriacodex.domain.vision.PredictedTagUse
import com.theoriacodex.domain.vision.tokens

data class CreatorKey(val key: String, val label: String)

const val CREATOR_KEY_PREFIX = "creator:"

fun libraryEvidence(post: Post, creatorKey: (CreatorProfile) -> CreatorKey): List<Pair<String, String>> {
    val words = buildList {
        postTagTerms(post).forEach { term -> if (!term.value.startsWith("-")) add(term.value) }
        post.taxonomy.forEach { term -> if (!term.value.trim().startsWith("-")) term.translation?.let(::add) }
        if (post.creatorProfiles.isEmpty()) post.authorName?.let(::add)
    }.mapNotNull { label -> normalizeMatchToken(label).takeIf(String::isNotBlank)?.let { it to label.trim() } }
    val creators = post.creatorProfiles.map(creatorKey).filter { it.label.isNotBlank() }
        .map { identity -> (CREATOR_KEY_PREFIX + identity.key) to identity.label.trim() }
    return words + creators
}

fun libraryPictureEvidence(tags: List<PredictedTag>): List<Pair<String, String>> =
    tags.tokens(PredictedTagUse.EVIDENCE).keys.filter(String::isNotBlank).map { it to it }

fun providedTags(post: Post): List<String> = post.canonicalTags.ifEmpty { post.rawTags }

fun nativeTagsByTranslation(post: Post): Map<String, String> {
    val native = post.taxonomy.mapTo(HashSet()) { term -> normalizeMatchToken(term.value) }
    return post.taxonomy.mapNotNull { term -> term.translation?.let { normalizeMatchToken(it) to term.value } }
        .filter { (translation, _) -> translation.isNotBlank() && translation !in native }
        .distinctBy { it.first }
        .toMap()
}

fun tasteTags(post: Post): List<String> =
    tasteTaxonomy(post)
        .asSequence()
        .map { term -> term.value.trim() }
        .filter { tag -> tag.isNotBlank() }
        .distinctBy { tag -> tag.lowercase() }
        .toList()

fun tasteTaxonomy(post: Post): List<PostTaxonomyTerm> {
    val preferredValues = if (post.id.source == SourceKey.PIXIV) {
        post.rawTags.ifEmpty { post.canonicalTags }
    } else {
        post.canonicalTags.ifEmpty { post.rawTags }
    }
    if (preferredValues.isEmpty()) return emptyList()

    val taxonomy = post.taxonomy.ifEmpty { preferredValues.map { PostTaxonomyTerm(value = it) } }
    val tagTermsByValue = taxonomy
        .asSequence()
        .filter { term -> term.facet == SearchFacet.TAG }
        .filter { term -> term.value.isNotBlank() }
        .groupBy { term -> term.value.taxonomyKey() }

    return preferredValues
        .asSequence()
        .map(String::trim)
        .filter(String::isNotBlank)
        .flatMap { preferredValue ->
            tagTermsByValue[preferredValue.taxonomyKey()]
                .orEmpty()
                .asSequence()
                .map { term -> term.copy(value = preferredValue) }
        }
        .distinctBy { term ->
            Triple(
                term.facet,
                term.sourceNamespace?.trim()?.lowercase(),
                term.value.taxonomyKey(),
            )
        }
        .toList()
}

fun PredictedTagIndex.evidence(id: PostId): Map<String, Double> =
    get(id)?.tokens(PredictedTagUse.EVIDENCE).orEmpty().filterKeys { !isImageTextTag(it) && (baseRates[it] ?: 0.0) < UNIVERSAL_WATCHED_SHARE }

fun autoSaveTags(post: Post): Map<String, String> = buildMap {
    post.canonicalTags.forEach { tag ->
        val key = sourceTagKey(post.id.source, tag)
        if (key.isNotBlank()) putIfAbsent(key, tag.trim())
    }
}

fun postTagTerms(post: Post): List<SearchTerm> {
    val typedTerms = post.taxonomy
        .mapNotNull { taxonomyTerm -> taxonomyTerm.toSearchTerm().normalizedPostTermOrNull() }
        .distinct()
    if (typedTerms.isNotEmpty()) return typedTerms

    val legacyTags = providedTags(post)
        .map(String::trim)
        .filter(String::isNotBlank)
        .distinct()
    return legacyTags.map { value -> SearchTerm(value = value) }
}

private const val NO_SERIES_PLACEHOLDER = "original"

fun isSeriesPlaceholder(value: String): Boolean = value.trim().equals(NO_SERIES_PLACEHOLDER, ignoreCase = true)

fun Post.seriesTitleTerms(typedSeries: Set<String> = emptySet()): Set<SearchTerm> = taxonomy
    .filter { term ->
        val value = term.value.trim()
        (term.facet == SearchFacet.SERIES || term.namesSeries || term.facet == SearchFacet.TAG && value in typedSeries) &&
            !isSeriesPlaceholder(value)
    }
    .mapNotNullTo(HashSet()) { term -> term.toSearchTerm().normalizedPostTermOrNull() }

fun SearchTerm.normalizedPostTermOrNull(): SearchTerm? {
    val normalizedValue = value.trim().takeIf(String::isNotBlank) ?: return null
    val normalizedNamespace = sourceNamespace?.trim()?.takeIf(String::isNotBlank)
    return copy(value = normalizedValue, sourceNamespace = normalizedNamespace)
}

fun isImageTextTag(token: String): Boolean = token in IMAGE_TEXT_TAGS || IMAGE_TEXT_ENDINGS.any(token::endsWith)

fun isFileTag(token: String): Boolean =
    token in FILE_TAGS || FILE_TAG_PREFIXES.any(token::startsWith) || FILE_TAG_ENDINGS.any(token::endsWith) ||
        (token.startsWith("bad ") && token.endsWith(" id"))

const val UNIVERSAL_WATCHED_SHARE = 0.5

private fun String.taxonomyKey(): String = trim().lowercase()

private val IMAGE_TEXT_TAGS = setOf("artist name", "character name", "copyright name", "signature", "watermark", "web address", "dated")
private val IMAGE_TEXT_ENDINGS = listOf(" username", " logo", " watermark")

private val FILE_TAGS = setOf(
    "2d", "3d", "3dcg", "3d animation", "3d model", "cgi", "render", "source filmmaker", "sfm", "mmd", "blender", "koikatsu",
    "animated", "animation", "gif", "webm", "mp4", "video", "loop", "looping animation", "ugoira", "うごイラ", "60fps",
    "sound", "audio", "has audio", "no audio", "no sound", "sound effects", "voice acted", "voice acting",
    "lowres", "highres", "absurdres", "incredibly absurdres", "4k", "huge filesize", "tagme", "commentary", "translated",
    "partially translated", "md5 mismatch", "duplicate",
)
private val FILE_TAG_PREFIXES = listOf("animated ", "audible ", "longer than ", "shorter than ")
private val FILE_TAG_ENDINGS = listOf(" (medium)", " (software)", " (artwork)", " commentary", " request")
