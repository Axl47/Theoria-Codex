package com.theoriacodex.domain.model

const val PIXIV_UGOIRA_MIME: String = "image/ugoira"

data class PostId(
    val source: SourceKey,
    val sourcePostId: String,
)

data class CreatorProfile(
    val source: SourceKey,
    val displayName: String,
    val profileId: String? = null,
    val profileUrl: String? = null,
    val uploadsQuery: String? = null,
) {
    val role: CreatorRole
        get() = if (uploadsQuery?.startsWith(UPLOADER_QUERY_PREFIX) == true || profileUrl?.contains(ACCOUNT_PROFILE_PAGE) == true) {
            CreatorRole.UPLOADER
        } else {
            CreatorRole.ARTIST
        }
}

enum class CreatorRole { ARTIST, UPLOADER }

private const val UPLOADER_QUERY_PREFIX = "user:"
private const val ACCOUNT_PROFILE_PAGE = "page=account"

data class VideoVariant(val url: String, val height: Int? = null, val original: Boolean = false, val mime: String? = null)

enum class VideoQuality { AUTO, DATA_SAVER, BEST }

data class MediaStream(
    val url: String,
    val label: String,
    val mime: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val subtitles: List<MediaTrack> = emptyList(),
    val audioTracks: List<MediaTrack> = emptyList(),
)

data class MediaTrack(val url: String, val label: String)

data class ImageRef(
    val url: String?,
    val localPath: String?,
    val mime: String?,
    val progressiveUrls: List<String> = emptyList(),
    val isAnimated: Boolean = false,
    val videoVariants: List<VideoVariant> = emptyList(),
    val thumbnailUrl: String? = null,
    val fallbackUrls: List<String> = emptyList(),
    val streams: List<MediaStream> = emptyList(),
    val label: String? = null,
    val isStandIn: Boolean = false,
    val width: Int? = null,
    val height: Int? = null,
)

fun List<MediaStream>.playable(): List<MediaStream> {
    val streams = filter { it.url.isNotBlank() }
    return streams.zip(uniqueLabels(streams.map { it.label }) { "Stream $it" }) { stream, label -> stream.copy(label = label) }
}

fun uniqueLabels(labels: List<String>, unnamed: (place: Int) -> String): List<String> {
    val named = labels.mapIndexed { index, raw -> raw.trim().ifEmpty { unnamed(index + 1) } }
    val taken = named.toHashSet()
    val seen = HashSet<String>()
    return named.map { label ->
        if (seen.add(label)) return@map label
        var count = 2
        while (!taken.add("$label ($count)")) count++
        "$label ($count)"
    }
}

data class PostTaxonomyTerm(
    val value: String,
    val facet: SearchFacet = SearchFacet.TAG,
    val sourceNamespace: String? = null,
    val count: Int? = null,
    val translation: String? = null,
    val namesSeries: Boolean = false,
) {
    fun toSearchTerm(): SearchTerm {
        return SearchTerm(
            value = value,
            facet = facet,
            sourceNamespace = sourceNamespace,
        )
    }
}

data class Post(
    val id: PostId,
    val preview: ImageRef,
    val full: ImageRef?,
    val media: List<ImageRef> = emptyList(),
    val pageUrl: String?,
    val width: Int?,
    val height: Int?,
    val canonicalTags: List<String>,
    val rawTags: List<String>,
    val authorName: String?,
    val createdAtEpochMs: Long?,
    val title: String? = null,
    val creatorProfile: CreatorProfile? = null,
    val durationMs: Long? = null,
    val mediaCount: Int? = null,
    val galleryLengthUnknown: Boolean = false,
    val taxonomy: List<PostTaxonomyTerm> = canonicalTags.map { value ->
        PostTaxonomyTerm(value = value)
    },
    val creatorProfiles: List<CreatorProfile> = listOfNotNull(creatorProfile),
    val commentHint: CommentHint? = null,
    val contentHash: String? = null,
    val pictureHash: Long? = null,
    val originUrl: String? = null,
    val isVideo: Boolean = false,
)

fun contentHashOrNull(raw: String?): String? =
    raw?.trim()?.lowercase()?.takeIf { hash -> hash.length == MD5_HEX_LENGTH && hash.all { it in '0'..'9' || it in 'a'..'f' } }

val Post.listsStandIn: Boolean
    get() = media.any(ImageRef::isStandIn)

val Post.hasSeveralPages: Boolean
    get() = (mediaCount ?: media.size) > 1

val Post.isGallery: Boolean
    get() = hasSeveralPages || galleryLengthUnknown

val Post.pictureToMatch: Long?
    get() = pictureHash?.takeUnless { isGallery }

val Post.fileHash: String?
    get() = contentHash ?: fileUrls().firstNotNullOfOrNull(::md5InUrlPath)

private fun Post.fileUrls(): Sequence<String> = sequence {
    for (image in listOfNotNull(full) + media + preview) {
        image.url?.let { yield(it) }
        yieldAll(image.fallbackUrls)
        yieldAll(image.progressiveUrls)
        image.thumbnailUrl?.let { yield(it) }
    }
}

private fun md5InUrlPath(url: String): String? {
    val path = url.substringBefore('?').substringBefore('#').substringAfter("://").substringAfter('/', "")
    return path.split('/').filter(String::isNotEmpty).takeLast(2).asReversed()
        .firstNotNullOfOrNull { segment -> MD5_IN_PATH.find(segment)?.value?.lowercase() }
}

private val MD5_IN_PATH = Regex("(?<![0-9a-fA-F])[0-9a-fA-F]{32}(?![0-9a-fA-F])")

fun Post.keepingListingDataOf(listed: Post): Post {
    val hint = commentHint ?: listed.commentHint
    val hash = contentHash ?: listed.contentHash
    val origin = originUrl ?: listed.originUrl
    val picture = pictureHash ?: listed.pictureHash
    if (hint == commentHint && hash == contentHash && origin == originUrl && picture == pictureHash) return this
    return copy(commentHint = hint, contentHash = hash, originUrl = origin, pictureHash = picture)
}

fun Iterable<Post>.distinctByFile(): List<Post> = groupedByFile().kept

class FileGroups(val kept: List<Post>, val folded: List<Post>, val copies: Map<PostId, Set<PostId>>)

fun Set<PostId>.withCopies(copies: Map<PostId, Set<PostId>>): Set<PostId> = this + flatMap { copies[it].orEmpty() }

fun Iterable<Post>.groupedByFile(): FileGroups {
    val sieve = FileSieve()
    val kept = filter(sieve::admit)
    return FileGroups(kept, sieve.folded, sieve.copies)
}

fun List<Post>.plusFiles(folded: List<Post>, incoming: Iterable<Post>): FileGroups {
    val sieve = FileSieve()
    forEach(sieve::remember)
    val added = (folded + incoming).filter(sieve::admit)
    return FileGroups(this + added, sieve.folded, sieve.copies)
}

private class FileSieve {
    private val ids = HashSet<PostId>()
    private val owners = HashMap<String, PostId>()
    private val pictures = PictureHashIndex<PostId>()
    val copies = LinkedHashMap<PostId, MutableSet<PostId>>()
    val folded = mutableListOf<Post>()

    fun admit(post: Post): Boolean {
        if (!ids.add(post.id)) return false
        val owner = post.contentHash?.let(owners::get) ?: post.pictureToMatch?.let { pictures.matches(it).firstOrNull() }
        if (owner != null) {
            post.contentHash?.let { owners.putIfAbsent(it, owner) }
            post.pictureToMatch?.let { pictures.add(owner, it) }
            copies.getOrPut(owner) { LinkedHashSet() } += post.id
            folded += post
            return false
        }
        remember(post)
        return true
    }

    fun remember(post: Post) {
        ids += post.id
        post.contentHash?.let { owners.putIfAbsent(it, post.id) }
        post.pictureToMatch?.let { pictures.add(post.id, it) }
    }
}

private const val MD5_HEX_LENGTH = 32

fun Post.withInferredGalleryLength(): Post {
    val sparseGallery = (id.source == SourceKey.NHENTAI || id.source == SourceKey.HITOMI) &&
        media.isEmpty() && full == null && mediaCount == null
    return if (sparseGallery && !galleryLengthUnknown) copy(galleryLengthUnknown = true) else this
}

fun Post.withInferredVideo(): Post = if (!isVideo && id.source in VIDEO_ONLY_SOURCES) copy(isVideo = true) else this

private val VIDEO_ONLY_SOURCES = setOf(SourceKey.IWARA, SourceKey.RULE34VIDEO, SourceKey.RULE34GEN)
