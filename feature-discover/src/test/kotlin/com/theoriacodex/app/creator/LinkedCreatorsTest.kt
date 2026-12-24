package com.theoriacodex.app.creator

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import com.theoriacodex.app.creator.state.CreatorUiState
import com.theoriacodex.app.related.testRelatedShelf
import com.theoriacodex.data.repository.NewPostMarks
import com.theoriacodex.domain.testing.FakeRegistry
import com.theoriacodex.app.testing.testPost
import com.theoriacodex.app.ui.components.FeedMarks
import com.theoriacodex.app.ui.undo.UndoSlot
import com.theoriacodex.data.repository.CreatorFollowsRepository
import com.theoriacodex.data.repository.FollowedCreator
import com.theoriacodex.data.repository.InMemorySettingsRepository
import com.theoriacodex.data.repository.followKey
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.FeedCards
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private val pixiv = CreatorProfile(SourceKey.PIXIV, "Aoi", "1", "https://pixiv.example/1", "user:1")
private val iwara = CreatorProfile(SourceKey.IWARA, "Aoi", "2", uploadsQuery = "user:2")
private val danbooru = CreatorProfile(SourceKey.DANBOORU, "Aoi", null, uploadsQuery = "user:aoi")

@OptIn(ExperimentalCoroutinesApi::class)
class LinkedCreatorFollowsTest {
    private fun withOwner(
        block: suspend kotlinx.coroutines.test.TestScope.(CreatorFollowsViewModel, CreatorFollowsRepository) -> Unit,
    ) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val store = ViewModelStore()
        try {
            val settings = InMemorySettingsRepository()
            val owner = CreatorFollowsViewModel(settings, FakeRegistry(emptyList()))
            store.put("follows", owner)
            block(owner, CreatorFollowsRepository(settings))
        } finally { store.clear(); Dispatchers.resetMain() }
    }

    @Test fun `following a linked creator follows every member blank, and one tap unfollows all with one undo (ADR 0251)`() = withOwner { owner, repository ->
        owner.link(pixiv, iwara)
        advanceUntilIdle()
        val undo = UndoSlot()
        owner.toggle(pixiv, listOf(testPost(SourceKey.PIXIV, "visible")), undo)
        advanceUntilIdle()
        val followed = repository.observe().first()
        assertEquals(listOf(pixiv, iwara), followed.map { it.creator })
        assertTrue(followed.all { it.marks == NewPostMarks() })

        owner.toggle(iwara, emptyList(), undo)
        runCurrent()
        assertTrue(repository.observe().first().isEmpty())
        undo.act(requireNotNull(undo.offer.value))
        advanceUntilIdle()
        assertEquals(followed, repository.observe().first())
    }

    @Test fun `undo anchors name the group, whichever member is tapped (ADR 0251)`() = withOwner { owner, repository ->
        owner.link(pixiv, iwara)
        advanceUntilIdle()
        owner.toggle(iwara, emptyList(), UndoSlot())
        advanceUntilIdle()
        val undo = UndoSlot()
        owner.toggle(iwara, emptyList(), undo)
        runCurrent()
        assertEquals(CreatorFollowAnchors.page(listOf(pixiv, iwara)), requireNotNull(undo.offer.value).anchor)
        undo.act(requireNotNull(undo.offer.value))
        advanceUntilIdle()
        val sheet = UndoSlot()
        owner.unfollow(iwara, sheet)
        runCurrent()
        assertEquals(CreatorFollowAnchors.sheetRow(listOf(pixiv, iwara)), requireNotNull(sheet.offer.value).anchor)
        assertTrue(repository.observe().first().isEmpty())
    }

    @Test fun `a group follow that would pass the limit follows nobody (ADR 0251)`() = withOwner { owner, repository ->
        owner.link(pixiv, iwara)
        advanceUntilIdle()
        (1..199).forEach { repository.follow(CreatorProfile(SourceKey.DANBOORU, "F$it", null, uploadsQuery = "user:f$it"), emptyList()) }
        owner.toggle(pixiv, emptyList(), UndoSlot())
        advanceUntilIdle()
        assertEquals(199, repository.observe().first().size)
        assertEquals("Follow limit reached (200 creators)", owner.messages.first())
    }

    @Test fun `a partly followed group follows the rest on the next tap (ADR 0251)`() = withOwner { owner, repository ->
        repository.follow(pixiv, emptyList())
        owner.link(pixiv, iwara)
        advanceUntilIdle()
        owner.toggle(pixiv, emptyList(), UndoSlot())
        advanceUntilIdle()
        assertEquals(listOf(pixiv, iwara), repository.observe().first().map { it.creator })
    }

    @Test fun `a ninth profile is refused with a message and unlink separates the pair`() = withOwner { owner, _ ->
        val profiles = (1..9).map { CreatorProfile(SourceKey.PIXIV, "P$it", "$it", uploadsQuery = "user:$it") }
        profiles.drop(1).take(7).forEach { owner.link(profiles.first(), it) }
        advanceUntilIdle()
        owner.link(profiles.first(), profiles.last())
        advanceUntilIdle()
        assertEquals("A creator can link up to 8 profiles", owner.messages.first())
        assertEquals(8, owner.aliases.value.single().size)
    }

    @Test fun `the Followed sheet shows a group as one row led by its first followed member with a distinct count`() {
        fun follow(creator: CreatorProfile, latest: List<String>) = FollowedCreator(creator, "m-${creator.followKey()}", NewPostMarks(latestPostIds = latest))
        val rows = followedCreatorRows(
            follows = listOf(follow(iwara, listOf("a")), follow(pixiv, listOf("a", "b")), follow(danbooru, listOf("z"))),
            aliases = listOf(listOf(pixiv, iwara)),
            vacated = null,
        )
        assertEquals(listOf("m-${pixiv.followKey()}", "m-${danbooru.followKey()}"), rows.map { it.key })
        assertEquals(listOf(3, 1), rows.map { it.newPostCount })
        assertEquals(listOf(pixiv, iwara), rows.first().members)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LinkedCreatorScreenTest {
    @get:Rule val compose = createComposeRule()

    private fun show(
        state: CreatorUiState,
        candidates: List<CreatorProfile> = emptyList(),
        onLink: (CreatorProfile) -> Unit = {},
        onUnlink: (CreatorProfile) -> Unit = {},
    ) {
        compose.setContent {
            MaterialTheme {
                CreatorProfileScreen(
                    state = state, related = testRelatedShelf(), marks = FeedMarks.NONE, onAction = {},
                    onOpenUrl = {}, linkCandidates = { candidates }, onLink = onLink, onUnlink = onUnlink,
                )
            }
        }
    }

    private fun single(creator: CreatorProfile) =
        CreatorUiState(creator = creator, members = listOf(creator), queryHash = "creator", cards = FeedCards(listOf(testPost(creator.source, "1"))))

    @Test fun `the menu offers Linked profiles, Share and Copy with a profile URL`() {
        show(single(pixiv))
        compose.onNodeWithContentDescription("More creator actions").performClick()
        compose.onNodeWithText("Linked profiles").assertIsDisplayed()
        compose.onNodeWithText("Share link").assertIsDisplayed()
        compose.onNodeWithText("Copy link").assertIsDisplayed()
    }

    @Test fun `without a profile URL the menu holds only Linked profiles, and a creator that cannot follow has no menu`() {
        show(single(iwara))
        compose.onNodeWithContentDescription("More creator actions").performClick()
        compose.onNodeWithText("Linked profiles").assertIsDisplayed()
        compose.onNodeWithText("Share link").assertDoesNotExist()
    }

    @Test fun `a linked page names every source, and its sheet unlinks a member or links a candidate`() {
        val unlinked = mutableListOf<CreatorProfile>()
        val linked = mutableListOf<CreatorProfile>()
        val state = CreatorUiState(
            creator = pixiv, members = listOf(pixiv, iwara), failedMembers = setOf(iwara.followKey()),
            queryHash = "creator-group", cards = FeedCards(listOf(testPost(SourceKey.PIXIV, "1"))),
        )
        show(state, candidates = listOf(danbooru), onLink = linked::add, onUnlink = unlinked::add)
        compose.onNodeWithContentDescription("Pixiv, Iwara could not load").assertIsDisplayed()
        compose.onNodeWithContentDescription("More creator actions").performClick()
        compose.onNodeWithText("Linked profiles").performClick()
        compose.onNodeWithText("Could not load").assertIsDisplayed()
        compose.onNodeWithText("Link another").assertIsDisplayed()
        compose.onNodeWithText("Danbooru").performClick()
        compose.onAllNodesWithText("Unlink")[1].performClick()
        compose.runOnIdle {
            assertEquals(listOf(danbooru), linked)
            assertEquals(listOf(iwara), unlinked)
        }
    }
}
