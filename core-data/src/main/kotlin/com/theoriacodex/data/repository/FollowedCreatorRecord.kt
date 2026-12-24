package com.theoriacodex.data.repository

import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class FollowedCreatorRecord(
    @SerialName("source") val source: String? = null,
    @SerialName("name") val name: String? = null,
    @SerialName("profileId") val profileId: String? = null,
    @SerialName("profileUrl") val profileUrl: String? = null,
    @SerialName("uploadsQuery") val uploadsQuery: String? = null,
    @SerialName("membershipId") val membershipId: String? = null,
    @SerialName("seenPostIds") val seenPostIds: List<String>? = null,
    @SerialName("latestPostIds") val latestPostIds: List<String>? = null,
    @SerialName("checkedAtEpochMs") val checkedAtEpochMs: Long? = null,
    @SerialName("attemptedAtEpochMs") val attemptedAtEpochMs: Long? = null,
    @SerialName("addedAtEpochMs") val addedAtEpochMs: Long? = null,
    @SerialName("unannounced") val unannounced: List<String>? = null,
    @SerialName("comeback") val comeback: Boolean? = null,
    @SerialName("baselineAtEpochMs") val baselineAtEpochMs: Long? = null,
    @SerialName("followedAtEpochMs") val followedAtEpochMs: Long? = null,
    @SerialName("baselinePostIds") val baselinePostIds: List<String>? = null,
) {
    fun toDomain(): FollowedCreator? {
        val sourceKey = source?.let(SourceKey::parse) ?: return null
        val query = uploadsQuery?.takeIf(String::isNotBlank) ?: return null
        val membership = membershipId?.takeIf(String::isNotBlank) ?: return null
        return FollowedCreator(
            creator = CreatorProfile(sourceKey, name.orEmpty(), profileId, profileUrl, query),
            membershipId = membership,
            marks = NewPostMarks(
                knownPostIds = seenPostIds.capped(), latestPostIds = latestPostIds.capped(), checkedAtEpochMs = checkedAtEpochMs,
                addedAtEpochMs = addedAtEpochMs, unannouncedPostIds = unannounced.capped(), comeback = comeback == true,
                baselineAtEpochMs = baselineAtEpochMs, baselinePostIds = baselinePostIds.capped(),
            ),
            attemptedAtEpochMs = attemptedAtEpochMs,
            followedAtEpochMs = followedAtEpochMs,
        )
    }

    private fun List<String>?.capped() = orEmpty().distinct().take(MAX_NEW_POST_MARK_IDS)

    companion object {
        fun fromDomain(follow: FollowedCreator) = with(follow) {
            FollowedCreatorRecord(creator.source.id, creator.displayName, creator.profileId,
                creator.profileUrl, creator.uploadsQuery, membershipId, marks.knownPostIds, marks.latestPostIds, marks.checkedAtEpochMs, attemptedAtEpochMs,
                marks.addedAtEpochMs, marks.unannouncedPostIds.takeIf { it.isNotEmpty() }, marks.comeback.takeIf { it }, marks.baselineAtEpochMs,
                followedAtEpochMs, marks.baselinePostIds.takeIf { it.isNotEmpty() })
        }
    }
}
