package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID

fun CreatorProfile.followKey(): String = "${source.id}:${profileId?.takeIf(String::isNotBlank)
    ?: uploadsQuery?.takeIf(String::isNotBlank) ?: profileUrl.orEmpty()}"

data class FollowedCreator(
    val creator: CreatorProfile,
    val membershipId: String,
    val seenPostIds: List<String> = emptyList(),
    val latestPostIds: List<String> = emptyList(),
    val checkedAtEpochMs: Long? = null,
    val attemptedAtEpochMs: Long? = null,
    val addedAtEpochMs: Long? = null,
    val unannouncedPostIds: List<String> = emptyList(),
    val comeback: Boolean = false,
    val baselineAtEpochMs: Long? = null,
    val followedAtEpochMs: Long? = null,
) {
    val marks: NewPostMarks get() = NewPostMarks(seenPostIds, latestPostIds, checkedAtEpochMs, addedAtEpochMs, unannouncedPostIds, comeback, baselineAtEpochMs)
    val unannounced: Boolean get() = marks.unannounced
    val newPostCount: Int get() = marks.newPostCount
    val newPostIds: List<PostId> get() = marks.newPostIds.map { PostId(creator.source, it) }
    val seenMarkKeys: List<String> get() = seenPostIds.map { PostId(creator.source, it).markKey() }

    fun withMarks(marks: NewPostMarks) =
        copy(
            seenPostIds = marks.seenPostIds,
            latestPostIds = marks.latestPostIds,
            checkedAtEpochMs = marks.checkedAtEpochMs,
            addedAtEpochMs = marks.addedAtEpochMs,
            unannouncedPostIds = marks.unannouncedPostIds,
            comeback = marks.comeback,
            baselineAtEpochMs = marks.baselineAtEpochMs,
        )
}

data class CheckResult(val posts: List<Post>, val arrivedAtEpochMs: Long)

data class RemovedFollow(val follow: FollowedCreator, val index: Int)

data class RemovedFollows(val items: List<RemovedFollow>)

internal fun AppSettings.withFollow(creator: CreatorProfile, visiblePosts: List<Post>, at: Long): AppSettings {
    require(!creator.uploadsQuery.isNullOrBlank()) { "Creator has no uploads query" }
    if (followedCreators.any { it.creator.followKey() == creator.followKey() }) return this
    require(followedCreators.size < MAX_FOLLOWED_CREATORS) { "Follow limit reached (200 creators)" }
    val ids = visiblePosts.filter { it.id.source == creator.source }.map { it.id.sourcePostId }.distinct().take(MAX_FOLLOW_POST_IDS)
    val follow = FollowedCreator(creator, UUID.randomUUID().toString(), ids, ids, followedAtEpochMs = at)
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
            follow.withMarks(follow.marks.checked(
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
                follow.withMarks(follow.marks.announced(ids))
            })
        }
    }

    suspend fun markShown(creator: CreatorProfile, sourcePostIds: Collection<String>) {
        settings.updateSettings { current ->
            val key = creator.followKey()
            val follow = current.followedCreators.firstOrNull { it.creator.followKey() == key }
            if (follow == null || follow.seenPostIds.containsAll(sourcePostIds)) current
            else current.copy(followedCreators = current.followedCreators.map {
                if (it.creator.followKey() == key) it.withMarks(it.marks.including(sourcePostIds)) else it
            })
        }
    }

    suspend fun markSeen(shown: Set<String>) {
        settings.updateSettings { current ->
            if (current.followedCreators.none { follow -> follow.newPostIds.any { it.markKey() in shown } }) current
            else current.copy(followedCreators = current.followedCreators.map { follow ->
                follow.withMarks(follow.marks.seen { PostId(follow.creator.source, it).markKey() in shown })
            })
        }
    }
}

const val MAX_FOLLOWED_CREATORS = 200
private const val MAX_FOLLOW_POST_IDS = MAX_NEW_POST_MARK_IDS
