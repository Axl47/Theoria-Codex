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
) {
    val newPostIds: List<String> get() = latestPostIds.filter { it !in seenPostIds }
    val newPostCount: Int get() = newPostIds.size
    val unannounced: Boolean get() = unannouncedPostIds.any { it in newPostIds }

    fun checked(ids: List<String>, atEpochMs: Long, sourceOf: (String) -> String = { "" }): NewPostMarks {
        val page = ids.distinct().take(MAX_NEW_POST_MARK_IDS)
        val baseline = baselineAtEpochMs ?: atEpochMs
        if (checkedAtEpochMs == null && latestPostIds.isEmpty()) {
            return copy(latestPostIds = page, checkedAtEpochMs = atEpochMs, baselineAtEpochMs = baseline).including(page)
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
        val afterHiatus = (addedAtEpochMs ?: baselineAtEpochMs)?.let { atEpochMs - it >= UnitAlertRules.HIATUS_MS } == true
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

    fun absorbing(ids: Set<String>): NewPostMarks {
        val dropped = newPostIds.filterTo(HashSet()) { it in ids }
        if (dropped.isEmpty()) return this
        return copy(latestPostIds = latestPostIds.filter { it !in dropped }).announced(dropped)
    }

    fun adopting(id: String, unannounced: Boolean): NewPostMarks = copy(
        latestPostIds = (listOf(id) + latestPostIds).distinct().take(MAX_NEW_POST_MARK_IDS),
        unannouncedPostIds = if (unannounced) (listOf(id) + unannouncedPostIds).distinct().take(MAX_NEW_POST_MARK_IDS) else unannouncedPostIds,
    )

    fun seen(shown: (String) -> Boolean = { true }): NewPostMarks = including(latestPostIds.filter(shown))

    fun including(ids: Collection<String>): NewPostMarks {
        val already = seenPostIds.toHashSet()
        val seen = (ids.filter { it !in already } + seenPostIds).distinct()
        val excess = seen.size - MAX_NEW_POST_MARK_IDS
        if (excess <= 0) return copy(seenPostIds = seen)
        val current = latestPostIds.toSet()
        val evicted = seen.asReversed().asSequence().filter { it !in current }.take(excess).toSet()
        return copy(seenPostIds = seen.filter { it !in evicted })
    }
}

const val MAX_NEW_POST_MARK_IDS = 200

fun PostId.markKey(): String = "${source.id}:$sourcePostId"

@Serializable
data class SavedSearchNewPosts(
    @SerialName("attempts") val attempts: Map<String, Long> = emptyMap(),
    @SerialName("marks") val marks: Map<String, NewPostMarks> = emptyMap(),
)

const val NEW_POSTS_CHECK_INTERVAL_MS = 3 * 60 * 60 * 1000L

fun newPostsCheckDue(attemptsEpochMs: List<Long?>, nowEpochMs: Long): Boolean =
    attemptsEpochMs.filterNotNull().maxOrNull()?.let { nowEpochMs - it >= NEW_POSTS_CHECK_INTERVAL_MS } ?: true
