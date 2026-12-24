package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.tags.normalizeMatchToken
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID

fun CreatorProfile.followKey(): String = "${source.id}:${profileId?.takeIf(String::isNotBlank)
    ?: uploadsQuery?.takeIf(String::isNotBlank) ?: profileUrl.orEmpty()}"

fun CreatorProfile.identityKey(): String =
    if (listOf(profileId, uploadsQuery, profileUrl).any { !it.isNullOrBlank() }) followKey()
    else "${source.id}:name:${normalizeMatchToken(displayName)}"

data class FollowedCreator(
    val creator: CreatorProfile,
    val membershipId: String,
    val marks: NewPostMarks = NewPostMarks(),
    val attemptedAtEpochMs: Long? = null,
    val followedAtEpochMs: Long? = null,
) {
    val newPostIds: List<PostId> get() = marks.newPostIds.map { PostId(creator.source, it) }
    val seenMarkKeys: List<String> get() = marks.knownPostIds.map(::markKey)
    val userSeenMarkKeys: List<String> get() = marks.userSeenPostIds.map(::markKey)
    val unseenMarkKeys: List<String> get() = marks.unseenPostIds.map(::markKey)

    private fun markKey(id: String) = PostId(creator.source, id).markKey()
}

data class CheckResult(val posts: List<Post>, val arrivedAtEpochMs: Long)

data class RemovedFollow(val follow: FollowedCreator, val index: Int)

data class RemovedFollows(val items: List<RemovedFollow>)

internal fun AppSettings.withFollow(creator: CreatorProfile, visiblePosts: List<Post>, at: Long): AppSettings {
    require(!creator.uploadsQuery.isNullOrBlank()) { "Creator has no uploads query" }
    if (followedCreators.any { it.creator.followKey() == creator.followKey() }) return this
    require(followedCreators.size < MAX_FOLLOWED_CREATORS) { "Follow limit reached (200 creators)" }
    val ids = visiblePosts.filter { it.id.source == creator.source }.map { it.id.sourcePostId }.distinct().take(MAX_FOLLOW_POST_IDS)
    val follow = FollowedCreator(creator, UUID.randomUUID().toString(), NewPostMarks(latestPostIds = ids).listed(ids), followedAtEpochMs = at)
    return copy(followedCreators = followedCreators + follow)
}

internal fun AppSettings.withoutFollows(members: List<CreatorProfile>): Pair<AppSettings, RemovedFollows?> {
    val keys = members.mapTo(mutableSetOf(), CreatorProfile::followKey)
    val items = followedCreators.mapIndexedNotNull { index, follow ->
        if (follow.creator.followKey() in keys) RemovedFollow(follow, index) else null
    }
    if (items.isEmpty()) return this to null
    return copy(followedCreators = followedCreators.filterIndexed { i, _ -> items.none { it.index == i } }) to RemovedFollows(items)
}

private const val MAX_PUBLISH_CLOCK_SKEW_MS = 24L * 60 * 60 * 1000

class CreatorFollowsRepository(
    internal val settings: SettingsRepository,
    internal val clock: () -> Long = System::currentTimeMillis,
) {
    fun observe() = settings.observeSettings().map { it.followedCreators }.distinctUntilChanged()

    suspend fun follow(creator: CreatorProfile, visiblePosts: List<Post>) {
        settings.updateSettings { current -> current.withFollow(creator, visiblePosts, clock()) }
    }

    suspend fun unfollow(members: List<CreatorProfile>): RemovedFollows? {
        var removed: RemovedFollows? = null
        settings.updateSettings { current -> current.withoutFollows(members).also { removed = it.second }.first }
        return removed
    }

    suspend fun restore(removed: RemovedFollows) {
        settings.updateSettings { current ->
            val present = current.followedCreators.mapTo(mutableSetOf()) { it.creator.followKey() }
            val missing = removed.items.filter { it.follow.creator.followKey() !in present }
            if (missing.isEmpty()) current
            else {
                require(current.followedCreators.size + missing.size <= MAX_FOLLOWED_CREATORS) { "Follow limit reached (200 creators)" }
                current.copy(followedCreators = missing.fold(current.followedCreators) { follows, item ->
                    follows.toMutableList().apply { add(item.index.coerceIn(0, size), item.follow) }
                })
            }
        }
    }

    suspend fun seenMarkKeys(members: List<CreatorProfile>): Set<String>? {
        val keys = members.mapTo(mutableSetOf(), CreatorProfile::followKey)
        val followed = observe().first().filter { it.creator.followKey() in keys }
        if (followed.isEmpty()) return null
        return followed.flatMapTo(mutableSetOf(), FollowedCreator::seenMarkKeys)
    }

    suspend fun claimCheck(membershipId: String, at: Long, due: (FollowedCreator) -> Boolean): FollowedCreator? {
        var claimed: FollowedCreator? = null
        settings.updateSettings { current ->
            claimed = current.followedCreators.firstOrNull { it.membershipId == membershipId && due(it) }
            if (claimed == null) current
            else current.copy(followedCreators = current.followedCreators.map { if (it.membershipId == membershipId) it.copy(attemptedAtEpochMs = at) else it })
        }
        return claimed
    }

    suspend fun recordChecks(results: Map<String, CheckResult?>, at: Long) {
        if (results.isEmpty()) return
        settings.updateSettings { current -> current.copy(followedCreators = current.followedCreators.map { follow ->
            if (!results.containsKey(follow.membershipId)) return@map follow
            if ((follow.attemptedAtEpochMs ?: 0L) > at) return@map follow
            val result = results[follow.membershipId] ?: return@map follow.copy(attemptedAtEpochMs = at)
            val page = result.posts.filter { it.id.source == follow.creator.source }
            val latestPlausible = result.arrivedAtEpochMs + MAX_PUBLISH_CLOCK_SKEW_MS
            val arrivedIds = follow.followedAtEpochMs?.let { since ->
                page.filter { it.createdAtEpochMs in since + 1..latestPlausible }.mapTo(mutableSetOf()) { it.id.sourcePostId }
            }.orEmpty()
            follow.copy(marks = follow.marks.checked(
                ids = page.map { it.id.sourcePostId },
                atEpochMs = result.arrivedAtEpochMs,
                arrivedIds = arrivedIds,
            ))
        }) }
    }

    suspend fun markAnnounced(announced: Map<String, Set<String>>) {
        if (announced.isEmpty()) return
        settings.updateSettings { current ->
            current.copy(followedCreators = current.followedCreators.map { follow ->
                val ids = announced[follow.membershipId] ?: return@map follow
                follow.copy(marks = follow.marks.announced(ids))
            })
        }
    }

    suspend fun markSeen(
        shown: Collection<PostId>,
        members: List<CreatorProfile> = emptyList(),
        suppliers: Map<PostId, Set<String>>? = null,
    ) {
        val bySource = shown.groupBy(PostId::source).mapValues { (_, posts) -> posts to posts.mapTo(HashSet(), PostId::sourcePostId) }
        val memberKeys = members.mapTo(HashSet(), CreatorProfile::followKey)
        settings.updateSettings { current ->
            val marked = current.followedCreators.map { follow ->
                val (posts, ids) = bySource[follow.creator.source] ?: return@map follow
                val key = follow.creator.followKey()
                val supplied = if (key !in memberKeys) emptyList() else posts.filter { suppliers == null || key in suppliers[it].orEmpty() }
                follow.copy(marks = follow.marks.seen(ids::contains).seenOnPage(supplied.map(PostId::sourcePostId)))
            }
            if (marked == current.followedCreators) current else current.copy(followedCreators = marked)
        }
    }
}

private fun NewPostMarks.seenOnPage(ids: List<String>) = if (userSeenPostIds.containsAll(ids)) this else including(ids)

const val MAX_FOLLOWED_CREATORS = 200
private const val MAX_FOLLOW_POST_IDS = MAX_NEW_POST_MARK_IDS
