package com.theoriacodex.app.ui

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.codex.FOLLOWED_CODEX_ID
import com.theoriacodex.app.codex.savedNewPosts
import com.theoriacodex.app.fixtures.JourneyAppContainer
import com.theoriacodex.app.fixtures.tearDownJourney
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.testing.waitUntilSettled
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.markKey
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AbsorbedMarksEffectTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val graph by lazy {
        runBlocking(Dispatchers.IO) {
            JourneyAppContainer(ApplicationProvider.getApplicationContext(), temporary.newFolder(), emptyMap(), scope).also { it.awaitReady() }
        }
    }
    private val show = mutableStateOf(true)
    private val pixiv = CreatorProfile(SourceKey.PIXIV, "Artist", "1", uploadsQuery = "user:1")
    private val iwara = CreatorProfile(SourceKey.IWARA, "Artist", "2", uploadsQuery = "user:2")
    private val card = testPost(SourceKey.PIXIV, "p1").copy(creatorProfiles = listOf(pixiv))
    private val copy = testPost(SourceKey.IWARA, "w1").copy(creatorProfiles = listOf(iwara))

    @After fun cleanup() = compose.tearDownJourney(graph, scope) { show.value = false }

    @Test
    fun `a copy the feed folded is dropped from Followed and dropped again when a check marks it again (ADR 0248)`() {
        val data = graph.data
        suspend fun mark(vararg ids: Pair<CreatorProfile, String>) = data.settingsRepository.updateSettings { current ->
            current.copy(followedCreators = listOf(
                FollowedCreator(pixiv, "a", seenPostIds = listOf("p1"), latestPostIds = listOf("p1"), checkedAtEpochMs = 1),
                FollowedCreator(iwara, "b", latestPostIds = ids.filter { it.first == iwara }.map { it.second }, checkedAtEpochMs = 1),
            ))
        }
        runBlocking { mark(iwara to "w1") }
        compose.setContent { if (show.value) AbsorbedMarksEffect(data, FOLLOWED_CODEX_ID, mapOf(copy.id to card)) }
        awaitNothingUnread()

        runBlocking { mark(iwara to "w1") }
        awaitNothingUnread()
        assertEquals(listOf("p1"), runBlocking { data.settingsRepository.observeSettings().first().followedCreators.first().seenPostIds })
    }

    private fun awaitNothingUnread() = compose.waitUntilSettled(10_000) {
        runBlocking { savedNewPosts(graph.data.settingsRepository.observeSettings().first().followedCreators).isEmpty() }
    }
}
