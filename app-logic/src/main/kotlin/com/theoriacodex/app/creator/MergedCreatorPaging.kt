package com.theoriacodex.app.creator

import com.theoriacodex.data.repository.followKey
import com.theoriacodex.domain.adapter.Page
import com.theoriacodex.domain.adapter.SourceAdapterException
import com.theoriacodex.domain.adapter.SourceFailureReason
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.coroutines.runCatchingExceptionsPreservingCancellation
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

class MergedCreatorPage(val page: Page<Post>, val failedMembers: Set<String>, val suppliers: Map<PostId, Set<String>> = emptyMap())

class MergedPageFailure(val failedMembers: Set<String>, cause: Throwable) : Exception(cause.message, cause)

internal data class MemberCursor(val key: String, val token: String?)

internal fun encodeMemberCursors(cursors: List<MemberCursor>): String? =
    cursors.takeIf(List<*>::isNotEmpty)?.joinToString("") { cursor ->
        "k${cursor.key.length}:${cursor.key}" + (cursor.token?.let { "t${it.length}:$it" } ?: "n")
    }

internal fun decodeMemberCursors(encoded: String): List<MemberCursor> {
    val cursors = mutableListOf<MemberCursor>()
    var at = 0
    fun lengthPrefixed(tag: Char): String {
        require(at < encoded.length && encoded[at] == tag) { "Invalid creator page token" }
        val colon = encoded.indexOf(':', at)
        require(colon > at) { "Invalid creator page token" }
        val length = encoded.substring(at + 1, colon).toIntOrNull()
        require(length != null && length >= 0 && length <= encoded.length - colon - 1) { "Invalid creator page token" }
        return encoded.substring(colon + 1, colon + 1 + length).also { at = colon + 1 + length }
    }
    while (at < encoded.length) {
        val key = lengthPrefixed('k')
        val token = if (at < encoded.length && encoded[at] == 'n') null.also { at++ } else lengthPrefixed('t')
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
    resting: Set<String> = emptySet(),
    load: suspend (CreatorProfile, String?) -> Page<Post>,
): MergedCreatorPage {
    val byKey = members.associateBy(CreatorProfile::followKey)
    val cursors = pageToken?.let(::decodeMemberCursors) ?: members.map { MemberCursor(it.followKey(), null) }
    val waiting = resting.takeIf { cursors.any { it.key !in resting } }.orEmpty()
    val attempts = cursors.filter { it.key !in waiting }
        .mapNotNull { cursor -> byKey[cursor.key]?.takeIf(supports)?.let { it to cursor.token } }
    val pending = cursors.mapNotNullTo(mutableSetOf()) { byKey[it.key]?.followKey() }
    if (attempts.isEmpty()) {
        throw MergedPageFailure(pending, IllegalArgumentException("Creator browsing is not available for the linked profiles."))
    }
    val results = coroutineScope {
        attempts.map { (member, token) ->
            async { runCatchingExceptionsPreservingCancellation { load(member, token) } }
        }.awaitAll()
    }
    val pages = results.mapNotNull { it.getOrNull() }
    if (pages.isEmpty() && waiting.isEmpty()) {
        val causes = results.mapNotNull { it.exceptionOrNull() }
        throw MergedPageFailure(pending, causes.firstOrNull(::needsSignIn) ?: causes.first())
    }
    val failed = members.filterNot(supports).map(CreatorProfile::followKey) +
        attempts.filterIndexed { index, _ -> results[index].isFailure }.map { it.first.followKey() }
    val advanced = attempts.mapIndexedNotNull { index, (member, asked) ->
        results[index].getOrNull()?.nextPageToken?.takeIf { it.isNotBlank() && it != asked }?.let { member.followKey() to it }
    }.toMap()
    val next = cursors.mapNotNull { cursor ->
        if (cursor.key in waiting) cursor else advanced[cursor.key]?.let { MemberCursor(cursor.key, it) }
    }
    val suppliers = mutableMapOf<PostId, Set<String>>()
    attempts.forEachIndexed { index, (member, _) ->
        results[index].getOrNull()?.items?.forEach { post -> suppliers[post.id] = suppliers[post.id].orEmpty() + member.followKey() }
    }
    return MergedCreatorPage(Page(interleave(pages.map(Page<Post>::items)), encodeMemberCursors(next)), failed.toSet(), suppliers)
}

class DatedRelease(val shown: List<Post>, val held: List<Post>)

fun releaseByDate(
    shown: List<Post>,
    held: List<Post>,
    incoming: List<Post>,
    suppliers: Map<PostId, Set<String>>,
    paging: Set<String>,
): DatedRelease {
    val candidates = mergeGroupPosts(held, incoming)
    val floor = MemberReach(shown + candidates, suppliers).floor(paging) ?: return DatedRelease(candidates.newestFirst(), emptyList())
    val (ready, later) = candidates.partition { (it.createdAtEpochMs ?: floor) >= floor }
    return DatedRelease(ready.newestFirst(), later)
}

fun membersBelowFloor(posts: List<Post>, suppliers: Map<PostId, Set<String>>, paging: Set<String>): Set<String> =
    MemberReach(posts, suppliers).below(paging)

private class MemberReach(posts: List<Post>, suppliers: Map<PostId, Set<String>>) {
    private val reached = HashMap<String, Long>()
    private val heard = HashSet<String>()

    init {
        posts.forEach { post ->
            val keys = suppliers[post.id].orEmpty()
            heard += keys
            post.createdAtEpochMs?.let { at -> keys.forEach { key -> reached.merge(key, at, ::minOf) } }
        }
    }

    fun floor(paging: Set<String>): Long? = paging.mapNotNull { key -> reached[key] ?: Long.MAX_VALUE.takeIf { key !in heard } }.maxOrNull()

    fun below(paging: Set<String>): Set<String> {
        val floor = floor(paging) ?: return emptySet()
        return paging.filterTo(HashSet()) { key -> reached[key]?.let { it < floor } == true }
    }
}

private fun List<Post>.newestFirst() = sortedByDescending { it.createdAtEpochMs ?: Long.MIN_VALUE }

fun Map<PostId, Set<String>>.withSuppliers(added: Map<PostId, Set<String>>): Map<PostId, Set<String>> =
    if (added.isEmpty()) this else this + added.mapValues { (id, keys) -> this[id].orEmpty() + keys }

private fun needsSignIn(error: Throwable) = (error as? SourceAdapterException)?.reason.let {
    it == SourceFailureReason.AUTH_REQUIRED || it == SourceFailureReason.AUTH_EXPIRED
}

private fun interleave(lists: List<List<Post>>): List<Post> = buildList {
    for (row in 0 until (lists.maxOfOrNull { it.size } ?: 0)) lists.forEach { items -> items.getOrNull(row)?.let(::add) }
}.distinctBy(Post::id)
