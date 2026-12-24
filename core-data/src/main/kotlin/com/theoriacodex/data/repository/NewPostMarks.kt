package com.theoriacodex.data.repository

import com.theoriacodex.data.checks.UnitAlertRules
import com.theoriacodex.domain.model.PostId
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class NewPostMarks(
    @SerialName("seen") val knownPostIds: List<String> = emptyList(),
    @SerialName("latest") val latestPostIds: List<String> = emptyList(),
    @SerialName("checkedAt") val checkedAtEpochMs: Long? = null,
    @SerialName("addedAt") val addedAtEpochMs: Long? = null,
    @SerialName("unannounced") val unannouncedPostIds: List<String> = emptyList(),
    @SerialName("comeback") val comeback: Boolean = false,
    @SerialName("baselineAt") val baselineAtEpochMs: Long? = null,
    @SerialName("baselineIds") val baselinePostIds: List<String> = emptyList(),
) {
    val newPostIds: List<String> get() = knownPostIds.toHashSet().let { known -> latestPostIds.filter { it !in known } }
    val unseenPostIds: List<String> get() = newPostIds + baselinePostIds
    val userSeenPostIds: List<String>
        get() = if (baselinePostIds.isEmpty()) knownPostIds else baselinePostIds.toHashSet().let { baseline -> knownPostIds.filter { it !in baseline } }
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
            val arrived = page.filter { it in arrivedIds && it !in knownPostIds }
            val first = copy(latestPostIds = page, checkedAtEpochMs = atEpochMs, baselineAtEpochMs = baseline)
                .listed(page - arrived.toSet())
            return if (arrived.isEmpty()) first else first.copy(addedAtEpochMs = atEpochMs, unannouncedPostIds = arrived)
        }
        val previous = latestPostIds.toHashSet()
        val settled = knownPostIds.toHashSet()
        val known = previous + settled
        val bySource = page.groupBy(sourceOf)
        val added = LinkedHashSet<String>()
        bySource.values.forEach { slice ->
            val anchor = slice.indexOfFirst { it in previous }.takeIf { it >= 0 } ?: slice.indexOfFirst { it in known }
            added += (if (anchor < 0) slice else slice.take(anchor)).filter { it !in settled }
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

    fun listed(ids: Collection<String>): NewPostMarks {
        val unknown = ids - knownPostIds.toSet()
        return including(unknown).run { copy(baselinePostIds = baselinePostIds + unknown) }
    }

    fun seen(shown: (String) -> Boolean = { true }): NewPostMarks = including(unseenPostIds.filter(shown))

    fun including(ids: Collection<String>): NewPostMarks {
        if (ids.isEmpty()) return this
        val already = knownPostIds.toHashSet()
        val known = (ids.filter { it !in already } + knownPostIds).distinct()
        val excess = known.size - MAX_NEW_POST_MARK_IDS
        val kept = if (excess <= 0) known else {
            val current = latestPostIds.toSet()
            val evicted = known.asReversed().asSequence().filter { it !in current }.take(excess).toSet()
            known.filter { it !in evicted }
        }
        val shown = ids.toHashSet()
        val stillKnown = kept.toHashSet()
        return copy(knownPostIds = kept, baselinePostIds = baselinePostIds.filter { it !in shown && it in stillKnown })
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
