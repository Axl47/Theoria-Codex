package com.theoriacodex.domain.recommendation

import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.CreatorRole
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.tags.decodeHtmlEntities
import com.theoriacodex.domain.tags.sourceTagKey
import java.text.Normalizer
import java.util.Locale

data class LikedTagDocument(
    val source: SourceKey,
    val tags: List<String>,
)

fun crossSourceTagKey(tag: String): String =
    Normalizer.normalize(decodeHtmlEntities(tag), Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT)
        .replace('_', ' ')
        .replace(CROSS_SOURCE_WHITESPACE_REGEX, " ")
        .trim()

class PixivTagDictionary private constructor(
    private val keyByNative: Map<String, String>,
    private val nativeByKey: Map<String, String>,
) {
    val isEmpty: Boolean get() = keyByNative.isEmpty()

    fun conceptKey(nativeTag: String): String? = keyByNative[sourceTagKey(SourceKey.PIXIV, nativeTag)]

    fun nativeTag(conceptKey: String): String? = nativeByKey[conceptKey]

    companion object {
        val Empty = PixivTagDictionary(emptyMap(), emptyMap())

        fun from(pairs: Iterable<Pair<String, String>>): PixivTagDictionary {
            val keyByNative = mutableMapOf<String, String>()
            val nativeByKey = mutableMapOf<String, String>()
            pairs.forEach { (native, translation) ->
                val nativeTag = native.trim()
                val key = crossSourceTagKey(translation)
                if (nativeTag.isEmpty() || key.isEmpty()) return@forEach
                keyByNative.putIfAbsent(sourceTagKey(SourceKey.PIXIV, nativeTag), key)
                nativeByKey.putIfAbsent(key, nativeTag)
            }
            return PixivTagDictionary(keyByNative, nativeByKey)
        }
    }
}

class CrossSourceTraining(
    likes: List<LikedTagDocument>,
    private val dictionary: PixivTagDictionary,
) {
    private val documents = likes.map(::Document)

    fun documentsFor(target: SourceKey): List<List<String>> {
        val native = documents.filter { it.like.source == target }.map { it.like.tags }
        if (!target.sharesBooruVocabulary) return native
        val foreign = documents.asSequence()
            .filter { canMap(from = it.like.source, to = target) }
            .map { document -> document.conceptKeys.mapNotNull { key -> spell(key, target) }.distinct() }
            .filter { it.isNotEmpty() }
            .take(maxOf(native.size, FOREIGN_DOCUMENT_FLOOR))
            .toList()
        return native + foreign
    }

    fun translate(tag: String, from: SourceKey, to: SourceKey): String? {
        if (from == to) return tag
        if (!to.sharesBooruVocabulary || !canMap(from, to)) return null
        return conceptKey(tag, from)?.let { spell(it, to) }
    }

    fun spellSaved(tag: String, into: SourceKey): String? =
        translate(tag, from = if (into == SourceKey.PIXIV) SourceKey.DANBOORU else SourceKey.PIXIV, to = into)

    private fun conceptKey(tag: String, source: SourceKey): String? =
        (if (source == SourceKey.PIXIV) dictionary.conceptKey(tag) else crossSourceTagKey(tag))?.takeIf(String::isNotEmpty)

    private fun canMap(from: SourceKey, to: SourceKey): Boolean =
        from != to && from.sharesBooruVocabulary &&
            (!dictionary.isEmpty || (from != SourceKey.PIXIV && to != SourceKey.PIXIV))

    private fun spell(conceptKey: String, target: SourceKey): String? =
        if (target == SourceKey.PIXIV) dictionary.nativeTag(conceptKey) else conceptKey.replace(' ', '_')

    private inner class Document(val like: LikedTagDocument) {
        val conceptKeys: List<String> by lazy { like.tags.mapNotNull { tag -> conceptKey(tag, like.source) } }
    }

}

private val SHARED_VOCABULARY_BUILT_INS = setOf(
    SourceKey.PIXIV, SourceKey.DANBOORU, SourceKey.AIBOORU, SourceKey.GELBOORU, SourceKey.RULE34XXX,
)

val SourceKey.sharesBooruVocabulary: Boolean
    get() = isCustomSite || this in SHARED_VOCABULARY_BUILT_INS

val CreatorProfile.artistTag: String?
    get() = uploadsQuery?.takeIf { source.sharesBooruVocabulary && source != SourceKey.PIXIV && role == CreatorRole.ARTIST && it.isNotBlank() }

private const val FOREIGN_DOCUMENT_FLOOR = 24
private val CROSS_SOURCE_WHITESPACE_REGEX = Regex("\\s+")
