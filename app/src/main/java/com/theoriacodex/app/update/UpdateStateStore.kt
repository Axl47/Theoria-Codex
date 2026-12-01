package com.theoriacodex.app.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class PendingPostInstallChangelog(
    @SerialName("releaseId")
    val releaseId: Long = 0L,
    @SerialName("fromVersionCode")
    val fromVersionCode: Int? = null,
    @SerialName("versionCode")
    val versionCode: Int = 0,
    @SerialName("tagName")
    val tagName: String = "",
    @SerialName("commitShaShort")
    val commitShaShort: String = "",
    @SerialName("releaseName")
    val releaseName: String? = null,
    @SerialName("changelogMarkdown")
    val changelogMarkdown: String = "",
    @SerialName("changelogSections")
    val changelogSections: List<ChangelogSection> = emptyList(),
)

@Serializable
data class UpdateStateSnapshot(
    @SerialName("lastSeenReleaseId")
    val lastSeenReleaseId: Long? = null,
    @SerialName("pendingInstallReleaseId")
    val pendingInstallReleaseId: Long? = null,
    @SerialName("pendingInstallVersionCode")
    val pendingInstallVersionCode: Int? = null,
    @SerialName("ignoredReleaseId")
    val ignoredReleaseId: Long? = null,
    @SerialName("remindLaterReleaseId")
    val remindLaterReleaseId: Long? = null,
    @SerialName("remindLaterUntilEpochMs")
    val remindLaterUntilEpochMs: Long? = null,
    @SerialName("pendingPostInstallChangelog")
    val pendingPostInstallChangelog: PendingPostInstallChangelog? = null,
    @SerialName("lastInstalledChangelog")
    val lastInstalledChangelog: PendingPostInstallChangelog? = null,
    @SerialName("releaseFeedCache")
    val releaseFeedCache: ReleaseFeedCache? = null,
    @SerialName("nextAutomaticCheckAtEpochMs")
    val nextAutomaticCheckAtEpochMs: Long? = null,
    @SerialName("retryNotBeforeEpochMs")
    val retryNotBeforeEpochMs: Long? = null,
)

interface UpdateStateStore {
    suspend fun snapshot(): UpdateStateSnapshot
    suspend fun update(transform: (UpdateStateSnapshot) -> UpdateStateSnapshot)

    suspend fun setPendingInstall(releaseId: Long?, versionCode: Int?) = update { current ->
        current.copy(
            pendingInstallReleaseId = releaseId,
            pendingInstallVersionCode = versionCode,
        )
    }

    suspend fun clearPendingInstall() = update { current ->
        current.copy(
            pendingInstallReleaseId = null,
            pendingInstallVersionCode = null,
        )
    }

    suspend fun setPendingPostInstallChangelog(changelog: PendingPostInstallChangelog?) = update { current ->
        current.copy(pendingPostInstallChangelog = changelog)
    }
}
