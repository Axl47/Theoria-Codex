package com.theoriacodex.app.codex

import com.theoriacodex.app.media.normalizeMediaUrl
import com.theoriacodex.app.media.previewMediaDeliveryPlan
import com.theoriacodex.data.repository.postCacheReadKeys
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.SourceKey
import java.io.File

class CodexThumbnails(val files: List<File>) {
    private val imagesByKey = buildMap<String, MutableList<File>> {
        files.forEach { file ->
            val name = file.name
            if (!name.endsWith(".url")) {
                name.indices.filter { name[it] == '.' }.forEach { end ->
                    getOrPut(name.substring(0, end)) { mutableListOf() }.add(file)
                }
            }
        }
    }

    fun image(key: String): File? = imagesByKey[key]?.firstOrNull(File::isFile)

    companion object {
        fun list(storageDirectory: File) =
            CodexThumbnails(storageDirectory.resolve("cache/thumbnails").listFiles().orEmpty().toList())
    }
}

internal fun resolveCodexCoverCandidates(
    storageDirectory: File,
    posts: List<Post>,
    thumbnails: CodexThumbnails = CodexThumbnails.list(storageDirectory),
): List<CodexCoverCandidate> {
    val thumbnailDirectory = storageDirectory.resolve("cache/thumbnails")
    return buildList {
        posts.take(MAX_CODEX_COVER_POSTS).forEach { post ->
            addAll(
                buildList {
                    addPostCoverCandidates(
                        post = post,
                        thumbnailDirectory = thumbnailDirectory,
                        thumbnails = thumbnails,
                    )
                }.distinct().take(MAX_CODEX_COVER_CANDIDATES_PER_POST),
            )
        }
    }.distinct()
}

fun resolveNamedCodexCoverCandidates(
    storageDirectory: File,
    name: String,
    cacheRevision: Long = 0L,
    thumbnails: CodexThumbnails = CodexThumbnails.list(storageDirectory),
): List<CodexCoverCandidate> {
    val thumbnailDirectory = storageDirectory.resolve("cache/thumbnails")
    val prefix = "${name}_"
    val cachedSources = thumbnails.files.asSequence()
        .filter { file -> file.name.startsWith(prefix) }
        .mapNotNull { file -> SourceKey.parse(file.name.removePrefix(prefix).substringBefore('.')) }
    val sources = (SourceKey.builtIns.asSequence() + cachedSources).distinct().sorted().toList()
    return sources.flatMap { source ->
        val key = "$prefix${source.id}"
        buildList {
            thumbnails.image(key)?.let { add(CodexCoverCandidate.LocalFile(it, cacheRevision)) }
            thumbnailDirectory.resolve("$key.url")
                .takeIf(File::exists)
                ?.let { runCatching { it.readText().trim() }.getOrNull() }
                ?.takeIf(String::isNotBlank)
                ?.let { addLocationCandidate(source, it, cacheRevision) }
        }
    }
}

private fun MutableList<CodexCoverCandidate>.addPostCoverCandidates(
    post: Post,
    thumbnailDirectory: File,
    thumbnails: CodexThumbnails,
) {
    val keys = postCacheReadKeys(post.id)
    keys.forEach { key ->
        thumbnails.image(key)?.let { add(CodexCoverCandidate.LocalFile(it)) }
    }
    keys.forEach { key ->
        runCatching { thumbnailDirectory.resolve("$key.url").takeIf(File::exists)?.readText()?.trim() }
            .getOrNull()
            ?.takeIf(String::isNotBlank)
            ?.let { addLocationCandidate(post.id.source, it) }
    }

    post.preview.localPath
        ?.takeIf(String::isNotBlank)
        ?.let(::File)
        ?.takeIf(File::exists)
        ?.let { add(CodexCoverCandidate.LocalFile(it)) }

    previewMediaDeliveryPlan(post).candidates.forEach { candidate ->
        addLocationCandidate(post.id.source, candidate.location)
    }
}

private fun MutableList<CodexCoverCandidate>.addLocationCandidate(
    source: SourceKey,
    location: String,
    cacheRevision: Long = 0L,
) {
    val normalized = normalizeMediaUrl(source, location)?.takeIf(String::isNotBlank) ?: return
    val localFile = File(normalized)
    if (localFile.exists()) {
        add(CodexCoverCandidate.LocalFile(localFile, cacheRevision))
    } else {
        add(CodexCoverCandidate.RemoteImage(source = source, url = normalized, cacheRevision = cacheRevision))
    }
}

private const val MAX_CODEX_COVER_POSTS = 8
private const val MAX_CODEX_COVER_CANDIDATES_PER_POST = 8
