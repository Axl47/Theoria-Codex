package com.theoriacodex.app.appshell

import com.theoriacodex.app.update.AcquisitionPhase
import com.theoriacodex.app.update.ReleaseFeedPhase
import com.theoriacodex.app.update.ReleaseFeedState
import com.theoriacodex.app.update.RemoteUpdate
import com.theoriacodex.app.update.UpdateFailure
import com.theoriacodex.app.update.UpdateState
import com.theoriacodex.app.update.installationNotes
import com.theoriacodex.app.update.sampleRemote
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsNewContentTest {
    private val release = sampleRemote(releaseId = 100L, versionCode = 11, publishedAtEpochMs = 9L)
    private val newer = sampleRemote(releaseId = 101L, versionCode = 12, publishedAtEpochMs = 1L)

    private val everyTarget = listOf(
        UpdateState.Unloaded,
        UpdateState.Idle(),
        UpdateState.Idle(UpdateFailure(release, "bad")),
        acquiring(AcquisitionPhase.Transferring),
        acquiring(AcquisitionPhase.Verifying),
        acquiring(AcquisitionPhase.Committing),
        UpdateState.Ready(release),
        UpdateState.Ready(release, "denied"),
        UpdateState.Preparing(release),
    )

    @Test
    fun `a build without the updater shows only history, whatever the updater holds (ADR 0236)`() {
        for (target in everyTarget) {
            val content = content(target = target, enabled = false, check = ManualCheck.Failed)

            assertNull(content.update)
            assertFalse(content.showsCheck)
            assertNull(content.status)
            assertEquals(listOf(11), content.releases.map { it.versionCode })
        }
        val checking = content(feed = feed(ReleaseFeedPhase.Checking, releases = null), enabled = false)
        assertEquals("Loading release history...", checking.status)
    }

    @Test
    fun `an empty history says why it is empty`() {
        val statuses = listOf(
            ReleaseFeedPhase.Unloaded to "Loading release history...",
            ReleaseFeedPhase.Checking to "Loading release history...",
            ReleaseFeedPhase.Unavailable to "Couldn't load release history",
            ReleaseFeedPhase.Cached to "No release history",
        )
        for ((phase, status) in statuses) {
            assertEquals(status, content(feed = feed(phase, releases = null)).status)
        }
        val failed = content(feed = ReleaseFeedState(), whatsNew = WhatsNew(loadFailed = true))
        assertEquals("Couldn't load release history", failed.status)

        val notesOnly = content(feed = feed(ReleaseFeedPhase.Unavailable, releases = null), installed = true)
        assertEquals(listOf(11), notesOnly.releases.map { it.versionCode })
        assertNull(notesOnly.status)
    }

    @Test
    fun `the highest newer version is offered, not the latest published one (ADR 0236)`() {
        val content = content(feed = feed(ReleaseFeedPhase.Cached, listOf(release, newer)))

        assertEquals(WhatsNewUpdate(newer, UpdateAction.Download), content.update)
        assertEquals(listOf(11, 12), content.releases.map { it.versionCode })
    }

    @Test
    fun `nothing is offered when no release is newer than the installed version`() {
        assertNull(content(installedVersionCode = release.versionCode).update)
        assertNull(content(target = UpdateState.Unloaded).update)
        assertTrue(content(target = UpdateState.Unloaded).showsCheck)
    }

    @Test
    fun `each target state has its one control`() {
        fun update(target: UpdateState) = content(target = target).update
        val downloading = "Downloading update..."

        assertEquals(
            WhatsNewUpdate(release, UpdateAction.Cancel, status = "$downloading 42%"),
            update(acquiring(AcquisitionPhase.Transferring, progress = 0.42f)),
        )
        assertEquals(
            WhatsNewUpdate(release, UpdateAction.Cancel, status = downloading),
            update(acquiring(AcquisitionPhase.Transferring)),
        )
        assertEquals(
            WhatsNewUpdate(release, UpdateAction.Cancel, status = "Validating update..."),
            update(acquiring(AcquisitionPhase.Verifying)),
        )
        assertEquals(
            WhatsNewUpdate(release, action = null, status = "Validating update..."),
            update(acquiring(AcquisitionPhase.Committing)),
        )
        assertEquals(WhatsNewUpdate(release, UpdateAction.Install), update(UpdateState.Ready(release)))
        assertEquals(
            WhatsNewUpdate(release, UpdateAction.Install, error = "denied"),
            update(UpdateState.Ready(release, "denied")),
        )
        assertEquals(
            WhatsNewUpdate(release, UpdateAction.Cancel, status = "Opening installer..."),
            update(UpdateState.Preparing(release)),
        )
        assertEquals(
            WhatsNewUpdate(release, UpdateAction.Retry, error = "bad"),
            update(UpdateState.Idle(UpdateFailure(release, "bad"))),
        )
    }

    @Test
    fun `a release the updater is working on stays shown beside a newer one`() {
        val content = content(target = UpdateState.Ready(release), feed = feed(ReleaseFeedPhase.Cached, listOf(newer)))

        assertEquals(release, content.update?.release)
    }

    @Test
    fun `the user's check outranks the history text, which outranks a background check`() {
        val checking = feed(ReleaseFeedPhase.Checking, listOf(release))
        val nothing = feed(ReleaseFeedPhase.Cached, emptyList())

        assertEquals("Checking for updates...", content(feed = checking).status)
        assertNull(content().status)
        val pending = content(whatsNew = WhatsNew(ManualCheck.Running))
        assertEquals("Checking for updates...", pending.status)
        assertFalse(pending.checkEnabled)
        assertEquals("Up to date", content(feed = nothing, whatsNew = WhatsNew(ManualCheck.UpToDate)).status)
        assertNull(content(whatsNew = WhatsNew(ManualCheck.UpToDate)).status)
        assertEquals("Couldn't check for updates", content(whatsNew = WhatsNew(ManualCheck.Failed)).status)
        val held = content(feed = feed(ReleaseFeedPhase.Unavailable, null), whatsNew = WhatsNew(ManualCheck.Held(5L)))
        assertEquals("Try again after <5>", held.status)
        assertTrue(held.checkEnabled)
    }

    private fun acquiring(phase: AcquisitionPhase, progress: Float? = null) =
        UpdateState.Acquiring(release, Job(), progress, phase)

    private fun feed(phase: ReleaseFeedPhase, releases: List<RemoteUpdate>?) = ReleaseFeedState(releases, phase)

    private fun content(
        target: UpdateState = UpdateState.Idle(),
        feed: ReleaseFeedState = feed(ReleaseFeedPhase.Cached, listOf(release)),
        whatsNew: WhatsNew = WhatsNew(),
        check: ManualCheck? = whatsNew.check,
        installed: Boolean = false,
        installedVersionCode: Int = 10,
        enabled: Boolean = true,
    ) = whatsNewContent(
        whatsNew = whatsNew.copy(check = check),
        feed = feed,
        target = target,
        installedNotes = release.installationNotes(fromVersionCode = 10).takeIf { installed },
        installedVersionCode = installedVersionCode,
        updaterEnabled = enabled,
        formatTime = { "<$it>" },
    )
}
