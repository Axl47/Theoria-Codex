package com.theoriacodex.app.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.app.codex.FOLLOWED_CODEX_ID
import com.theoriacodex.app.codex.savedNewPosts
import com.theoriacodex.app.fixtures.JourneyAppContainer
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.data.repository.SavedSearchNewPosts
import com.theoriacodex.data.repository.markKey
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
class SwipeNewSeenTest {
    @get:Rule val temporary = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val graph by lazy {
        runBlocking(Dispatchers.IO) {
            JourneyAppContainer(ApplicationProvider.getApplicationContext(), temporary.newFolder(), emptyMap(), scope).also { it.awaitReady() }
        }
    }
    private val hash = "0123456789abcdef0123456789abcdef"
    private val first = CreatorProfile(SourceKey.PIXIV, "Artist", "1", uploadsQuery = "user:1")
    private val second = CreatorProfile(SourceKey.IWARA, "Artist", "2", uploadsQuery = "user:2")
    private val pixiv = testPost(SourceKey.PIXIV, "p1").copy(contentHash = hash)
    private val iwara = testPost(SourceKey.IWARA, "w1").copy(contentHash = hash)

    @After fun cleanup() {
        runBlocking(Dispatchers.IO) { graph.shutdown() }
        scope.cancel()
    }

    @Test
    fun `deciding the card of a mirrored file clears the mark of every profile that posted it (ADR 0248)`() = runBlocking {
        val data = graph.data
        data.settingsRepository.updateSettings { current ->
            current.copy(
                followedCreators = listOf(
                    FollowedCreator(first, "a", latestPostIds = listOf("p1"), checkedAtEpochMs = 1),
                    FollowedCreator(second, "b", latestPostIds = listOf("w1"), checkedAtEpochMs = 1),
                ),
                creatorAliases = listOf(listOf(first, second)),
            )
        }
        data.fileMirrors.learn(listOf(pixiv, iwara))

        requireNotNull(newPostsSeenHandler(data, FOLLOWED_CODEX_ID, everywhere = true))(setOf(pixiv.id))

        assertEquals(emptyMap<String, Set<String>>(), followedUnread())
    }

    @Test
    fun `a decided post stops being unread in Followed and in every saved search (ADR 0248)`() = runBlocking {
        val data = graph.data
        data.settingsRepository.updateSettings { current ->
            current.copy(followedCreators = listOf(FollowedCreator(first, "a", latestPostIds = listOf("p1"), checkedAtEpochMs = 1)))
        }
        data.uiRestoreRepository.updateSavedSearchNewPosts {
            SavedSearchNewPosts(marks = mapOf("search" to NewPostMarks(latestPostIds = listOf(pixiv.id.markKey()), checkedAtEpochMs = 1)))
        }

        requireNotNull(newPostsSeenHandler(data, FOLLOWED_CODEX_ID, everywhere = true))(setOf(pixiv.id))

        assertEquals(emptyMap<String, Set<String>>(), followedUnread())
        assertEquals(emptyList<String>(), data.uiRestoreRepository.observeSavedSearchNewPosts().first().marks.values.flatMap { it.newPostIds })
    }

    private suspend fun followedUnread() = savedNewPosts(graph.data.settingsRepository.observeSettings().first().followedCreators)
}
