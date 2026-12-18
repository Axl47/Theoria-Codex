package com.theoriacodex.data.repository

import com.theoriacodex.data.checks.UnitAlertRules
import com.theoriacodex.domain.model.PostId
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class NewPostMarks(
    @SerialName("seen") val seenPostIds: List<String> = emptyList(),
    @SerialName("latest") val latestPostIds: List<String> = emptyList(),
    @SerialName("checkedAt") val checkedAtEpochMs: Long? = null,
    @SerialName("addedAt") val addedAtEpochMs: Long? = null,
    @SerialName("unannounced") val unannouncedPostIds: List<String> = emptyList(),
    @SerialName("comeback") val comeback: Boolean = false,
    @SerialName("baselineAt") val baselineAtEpochMs: Long? = null,
    @SerialName("baseline") val baselinePostIds: List<String> = emptyList(),
) {
    val newPostIds: List<String> get() = latestPostIds.filter { it !in seenPostIds }
    val userSeenPostIds: List<String>
        get() = if (baselinePostIds.isEmpty()) seenPostIds else baselinePostIds.toHashSet().let { baseline -> seenPostIds.filter { it !in baseline } }
    val newPostCount: Int get() = newPostIds.size
    val unannounced: Boolean get() = unannouncedPostIds.any { it in newPostIds }

    fun checked(
        ids: List<String>,
        atEpochMs: Long,
        arrivedIds: Set<String> = emptySet(),
        sourceOf: (String) -> String = { "" },
    ): NewPostMarks {
        val page = ids.distinct().take(MAX_NEW_POST_MARK_IDS)
        val baseline = baselineAtEpochMs ?: checkedAtEpochMs ?: atEpochMs
        if (checkedAtEpochMs == null && latestPostIds.isEmpty()) {
            val arrived = page.filter { it in arrivedIds && it !in seenPostIds }
            val listed = (page - arrived.toSet()).filter { it !in seenPostIds }
            val first = copy(latestPostIds = page, checkedAtEpochMs = atEpochMs, baselineAtEpochMs = baseline)
                .including(listed).listedAtBaseline(listed)
            return if (arrived.isEmpty()) first else first.copy(addedAtEpochMs = atEpochMs, unannouncedPostIds = arrived)
        }
        val previous = latestPostIds.toHashSet()
        val seen = seenPostIds.toHashSet()
        val known = previous + seen
        val bySource = page.groupBy(sourceOf)
        val added = LinkedHashSet<String>()
        bySource.values.forEach { slice ->
            val anchor = slice.indexOfFirst { it in previous }.takeIf { it >= 0 } ?: slice.indexOfFirst { it in known }
            added += (if (anchor < 0) slice else slice.take(anchor)).filter { it !in seen }
        }
        val carried = latestPostIds.filter { sourceOf(it) !in bySource.keys }
        val latest = (page.filter { it in known || it in added } + carried).distinct().take(MAX_NEW_POST_MARK_IDS)
        if (added.isEmpty()) return copy(latestPostIds = latest, checkedAtEpochMs = atEpochMs, baselineAtEpochMs = baseline)
        val afterHiatus = atEpochMs - (addedAtEpochMs ?: baseline) >= UnitAlertRules.HIATUS_MS
        return copy(
            latestPostIds = latest,
            checkedAtEpochMs = atEpochMs,
            addedAtEpochMs = atEpochMs,
            baselineAtEpochMs = baseline,
            unannouncedPostIds = (added + unannouncedPostIds).distinct().take(MAX_NEW_POST_MARK_IDS),
            comeback = (comeback && unannounced) || afterHiatus,
        )
    }

    fun announced(ids: Set<String>): NewPostMarks {
        val remaining = unannouncedPostIds.filter { it !in ids }
        val next = copy(unannouncedPostIds = remaining)
        return if (next.unannounced) next else next.copy(unannouncedPostIds = emptyList(), comeback = false)
    }

    fun seen(shown: (String) -> Boolean = { true }): NewPostMarks = including(latestPostIds.filter(shown))

    fun including(ids: Collection<String>): NewPostMarks {
        val already = seenPostIds.toHashSet()
        val seen = (ids.filter { it !in already } + seenPostIds).distinct()
        val excess = seen.size - MAX_NEW_POST_MARK_IDS
        val kept = if (excess <= 0) seen else {
            val current = latestPostIds.toSet()
            val evicted = seen.asReversed().asSequence().filter { it !in current }.take(excess).toSet()
            seen.filter { it !in evicted }
        }
        return copy(seenPostIds = kept).listedAtBaseline(baselinePostIds - ids.toSet())
    }

    private fun listedAtBaseline(ids: List<String>): NewPostMarks {
        val seen = seenPostIds.toHashSet()
        return copy(baselinePostIds = ids.filter { it in seen })
    }
}

const val MAX_NEW_POST_MARK_IDS = 200

fun PostId.markKey(): String = "${source.id}:$sourcePostId"

fun NewPostMarks.unitNewCount(): Int = newPostIds.size

fun List<FollowedCreator>.unitNewCount(): Int = flatMapTo(HashSet()) { follow -> follow.newPostIds.map(PostId::markKey) }.size

@Serializable
data class SavedSearchNewPosts(
    @SerialName("attempts") val attempts: Map<String, Long> = emptyMap(),
    @SerialName("marks") val marks: Map<String, NewPostMarks> = emptyMap(),
    @SerialName("queries") val queries: Map<String, String> = emptyMap(),
) {
    fun changedQueries(current: Map<String, String>): Set<String> =
        current.filter { (id, query) -> (queries[id] ?: query) != query }.keys

    fun following(current: Map<String, String>): SavedSearchNewPosts {
        val kept = current.keys - changedQueries(current)
        return SavedSearchNewPosts(attempts.filterKeys { it in kept }, marks.filterKeys { it in kept }, current)
    }
}

const val NEW_POSTS_CHECK_INTERVAL_MS = 3 * 60 * 60 * 1000L

fun newPostsCheckDue(attemptsEpochMs: List<Long?>, nowEpochMs: Long): Boolean =
    attemptsEpochMs.filterNotNull().maxOrNull()?.let { nowEpochMs - it >= NEW_POSTS_CHECK_INTERVAL_MS } ?: true
