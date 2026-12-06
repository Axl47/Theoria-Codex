package com.theoriacodex.app.creator

import com.theoriacodex.data.repository.followKey
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

class MergedCreatorPage(val page: Page<Post>, val failedMembers: Set<String>)

internal data class MemberCursor(val key: String, val token: String?)

internal fun encodeMemberCursors(cursors: List<MemberCursor>): String? =
    cursors.takeIf(List<*>::isNotEmpty)?.joinToString("") { cursor ->
        "k${cursor.key.length}:${cursor.key}" + (cursor.token?.let { "t${it.length}:$it" } ?: "n")
    }

internal fun decodeMemberCursors(encoded: String): List<MemberCursor> {
    val cursors = mutableListOf<MemberCursor>()
    var at = 0
    fun lengthPrefixed(tag: Char): String {
        require(encoded[at] == tag) { "Invalid creator page token" }
        val colon = encoded.indexOf(':', at)
        require(colon > at) { "Invalid creator page token" }
        val length = encoded.substring(at + 1, colon).toInt()
        require(length >= 0 && colon + 1 + length <= encoded.length) { "Invalid creator page token" }
        return encoded.substring(colon + 1, colon + 1 + length).also { at = colon + 1 + length }
    }
    while (at < encoded.length) {
        val key = lengthPrefixed('k')
        val token = if (encoded[at] == 'n') null.also { at++ } else lengthPrefixed('t')
        cursors += MemberCursor(key, token)
    }
    return cursors
}

fun mergeGroupPosts(existing: List<Post>, incoming: List<Post>): List<Post> {
    if (incoming.isEmpty()) return existing
    val byId = LinkedHashMap(existing.associateBy(Post::id))
    incoming.forEach { post -> byId[post.id] = post }
    return byId.values.toList()
}

suspend fun loadMergedCreatorPage(
    members: List<CreatorProfile>,
    pageToken: String?,
    supports: (CreatorProfile) -> Boolean,
    load: suspend (CreatorProfile, String?) -> Page<Post>,
): MergedCreatorPage {
    val cursors = if (pageToken == null) members.map { MemberCursor(it.followKey(), null) } else decodeMemberCursors(pageToken)
    val byKey = members.associateBy(CreatorProfile::followKey)
    val unsupported = members.filterNot(supports).mapTo(mutableSetOf(), CreatorProfile::followKey)
    val attempts = cursors.mapNotNull { cursor -> byKey[cursor.key]?.takeIf(supports)?.let { it to cursor.token } }
    require(attempts.isNotEmpty()) { "Creator browsing is not available for the linked profiles." }
    val results = coroutineScope {
        attempts.map { (member, token) ->
            async {
                try { Result.success(load(member, token)) }
                catch (error: CancellationException) { throw error }
                catch (error: Exception) { Result.failure(error) }
            }
        }.awaitAll()
    }
    val pages = results.mapNotNull { it.getOrNull() }
    if (pages.isEmpty()) throw results.first().exceptionOrNull() ?: IllegalStateException("Could not load creator uploads")
    val failed = unsupported + attempts.indices.filter { results[it].isFailure }.map { attempts[it].first.followKey() }
    val next = attempts.indices.mapNotNull { index ->
        val page = results[index].getOrNull() ?: return@mapNotNull null
        val (member, asked) = attempts[index]
        val token = page.nextPageToken?.takeIf { it.isNotBlank() && it != asked } ?: return@mapNotNull null
        MemberCursor(member.followKey(), token)
    }
    val items = buildList {
        for (row in 0 until (pages.maxOfOrNull { it.items.size } ?: 0)) pages.forEach { page -> page.items.getOrNull(row)?.let(::add) }
    }
    return MergedCreatorPage(Page(items.distinctBy(Post::id), encodeMemberCursors(next)), failed)
}
