package com.theoriacodex.app.update

import com.theoriacodex.data.storage.DurableJson
import com.theoriacodex.data.storage.assertStoredFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class UpdateStateGoldenTest {
    @Test
    fun `update state files older builds wrote decode the same (ADR 0034)`() {
        val markdown = "## Fixed\n- a=b & c<d> 'quoted' \"double\" é☃"
        val sections = listOf(
            ChangelogSection("Fixed", listOf("a=b & c<d>", "'quoted'")),
            ChangelogSection("", emptyList()),
        )
        val installed = PendingPostInstallChangelog(
            releaseId = 9001L,
            versionCode = 42,
            tagName = "v1.9.0",
            commitShaShort = "dfdcfde",
            changelogMarkdown = markdown,
            changelogSections = sections,
        )
        val pending = installed.copy(fromVersionCode = 41, releaseName = "Tom & Jerry's <release>")
        val current = UpdateStateSnapshot(lastSeenReleaseId = 9001L, lastInstalledChangelog = pending)
        assertStoredFormat(
            golden("kotlinx-full.json") to current,
            golden("full.json") to UpdateStateSnapshot(
                lastSeenReleaseId = 9001L,
                pendingInstallReleaseId = 9002L,
                pendingInstallVersionCode = 43,
                ignoredReleaseId = 8999L,
                remindLaterReleaseId = 9002L,
                remindLaterUntilEpochMs = 1_790_000_000_000L,
                pendingPostInstallChangelog = pending,
                lastInstalledChangelog = installed,
            ),
            golden("sparse-legacy.json") to UpdateStateSnapshot(
                lastSeenReleaseId = 701L,
                pendingInstallReleaseId = null,
                pendingInstallVersionCode = 5,
                ignoredReleaseId = 702L,
                remindLaterReleaseId = null,
                remindLaterUntilEpochMs = null,
                pendingPostInstallChangelog = PendingPostInstallChangelog(
                    releaseId = 703L,
                    fromVersionCode = null,
                    versionCode = 44,
                    tagName = "v1.0.0",
                    commitShaShort = "",
                    releaseName = null,
                    changelogMarkdown = "",
                    changelogSections = listOf(ChangelogSection("Fixed", emptyList())),
                ),
                lastInstalledChangelog = null,
            ),
            golden("feed-cache.json") to UpdateStateSnapshot(
                lastSeenReleaseId = 9001L,
                releaseFeedCache = ReleaseFeedCache(
                    entries = listOf(
                        RemoteUpdate(
                            releaseId = 9003L,
                            tagName = "v1.9.2",
                            versionCode = 1_500_010_902,
                            commitShaShort = "0a1b2c3",
                            assetDownloadUrl = "https://github.com/Axl47/Theoria-Codex/releases/download/v1.9.2/theoria-codex-main.apk",
                            assetSizeBytes = 48_213_377L,
                            releaseName = "Tom & Jerry's <release>",
                            publishedAtEpochMs = 1_790_000_000_000L,
                            changelogMarkdown = markdown,
                        ),
                    ),
                    etag = "W/\"5f1c\"",
                ),
                nextAutomaticCheckAtEpochMs = 1_790_021_600_000L,
                retryNotBeforeEpochMs = 1_790_003_600_000L,
            ),
            retiredKeys = setOf("retiredField"),
        )
    }

    @Test
    fun `a cached release keeps one copy of its notes and derives the sections on read (ADR 0237)`() {
        val stored = DurableJson.encodeToString(RemoteUpdate.serializer(), RemoteUpdate(changelogMarkdown = "## Fixed\n- one"))

        assertFalse("changelogSections" in stored)
        assertEquals(
            listOf(ChangelogSection("Fixed", listOf("one"))),
            DurableJson.decodeFromString(RemoteUpdate.serializer(), stored).changelogSections,
        )
    }

    private fun golden(name: String) =
        checkNotNull(javaClass.getResource("/golden/update-state/$name")) { "missing golden $name" }.readText()
}
