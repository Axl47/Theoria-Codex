package com.theoriacodex.app.checks

import android.content.Context
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.theoriacodex.app.TheoriaApplication
import com.theoriacodex.data.checks.CheckUnitId
import com.theoriacodex.data.checks.UnitAlert
import com.theoriacodex.data.repository.CreatorFollowsRepository
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackgroundChecksDeviceTest {
    private val day = 24L * 60 * 60 * 1000
    private val target = InstrumentationRegistry.getInstrumentation().targetContext

    private fun post(id: String) = Post(
        id = PostId(SourceKey.PIXIV, id),
        preview = ImageRef("https://example.invalid/$id.jpg", null, "image/jpeg"),
        full = null, media = emptyList(), pageUrl = null, width = 1, height = 1,
        canonicalTags = emptyList(), rawTags = emptyList(), authorName = null, createdAtEpochMs = 1L,
    )

    private fun seed(locked: Boolean, round: String) = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("seedBackgroundChecks") != null)
        target.getSharedPreferences("app_lock", Context.MODE_PRIVATE).edit(commit = true) { putBoolean("enabled", locked) }
        val container = (target.applicationContext as TheoriaApplication).awaitAppContainer()
        val creators = CreatorFollowsRepository(container.data.settingsRepository)
        val now = System.currentTimeMillis()
        val known = container.data.settingsRepository.observeSettings().first().followedCreators.map { it.creator.profileId }
        if ("101" !in known) creators.follow(CreatorProfile(SourceKey.PIXIV, "Fresh Artist", "101", uploadsQuery = "user:101"), listOf(post("f0")))
        if ("102" !in known) creators.follow(CreatorProfile(SourceKey.PIXIV, "Ignored Artist", "102", uploadsQuery = "user:102"), listOf(post("q0")))
        val follows = container.data.settingsRepository.observeSettings().first().followedCreators.associateBy { it.creator.profileId }
        val fresh = follows.getValue("101")
        val quiet = follows.getValue("102")
        creators.recordChecks(
            mapOf(
                fresh.membershipId to listOf(post("f$round"), post("f0")),
                quiet.membershipId to listOf(post("q$round"), post("q0")),
            ),
            now - 1_000L,
        )
        val units = container.liveUnits(emptyMap()).units
        container.data.unitAlerts.sync(units, now - 60 * day)
        val ignored = units.single { it.id.value == "creator:${quiet.membershipId}" }
        container.data.uiRestoreRepository.updateUnitAlerts { current ->
            current + (ignored.id.value to UnitAlert(pending = 3, since = now - 40 * day, baselineAt = now - 60 * day, witness = ignored.witness))
        }
        check(CheckUnitId("creator:${fresh.membershipId}") in units.map { it.id })
    }

    @Test fun seedOpen() = seed(locked = false, round = "1")

    @Test fun seedLocked() = seed(locked = true, round = "2")
}
