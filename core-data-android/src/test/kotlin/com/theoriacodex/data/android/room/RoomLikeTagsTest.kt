package com.theoriacodex.data.android.room

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.data.repository.BackupLibrary
import com.theoriacodex.data.repository.LikedPost
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomLikeTagsTest {
    private lateinit var database: TheoriaRoomDatabase
    private lateinit var repository: RoomCodexLikesRepository
    private var now = 100L

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), TheoriaRoomDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = RoomCodexLikesRepository(database = database, clock = { now++ }, newId = { "codex-${now++}" })
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `a Like keeps every tag of the post's stored copy, each spelling kept (ADR 0349)`() = runTest {
        val saved = repository.createCodex("Saved")
        repository.addItems(saved.codexId, listOf(tagged("blue_hair", "blue hair", "sky")))

        like(tagged("sky"))

        assertEquals(listOf("sky", "blue_hair", "blue hair"), likedTags())
    }

    @Test
    fun `a liked post's stored copy gaining tags teaches its Like (ADR 0349)`() = runTest {
        like(tagged("sky"))

        repository.updatePost(tagged("sky", "cloud"))

        assertEquals(listOf("sky", "cloud"), likedTags())
    }

    @Test
    fun `undoing a Likes clear brings a short legacy Like back with its stored copy's tags (ADR 0349)`() = runTest {
        like(tagged("sky", "cloud"))
        database.codexLikesDao().updateLikeTags(PROFILE, SOURCE.id, POST_ID, LikedTagsCodec.encode(listOf("sky")))
        val cleared = repository.clearLikesAndLikedMemberships(PROFILE, LIKES)

        repository.restoreClearedLikes(requireNotNull(cleared.undo))

        assertEquals(listOf("sky", "cloud"), likedTags())
    }

    @Test
    fun `a backup merge brings a short Like in with its post's tags (ADR 0349)`() = runTest {
        val short = LikedPost(PROFILE, PostId(SOURCE, POST_ID), likedAtEpochMs = 1L, tags = listOf("sky"))

        RoomProfileBackupStore(database).merge(BackupLibrary(emptyList(), emptyList(), listOf(tagged("sky", "cloud")), listOf(short)))

        assertEquals(listOf("sky", "cloud"), likedTags())
    }

    @Test
    fun `a Like row whose tags cannot be read is rewritten with its post's tags, not left to fail writes (ADR 0349)`() = runTest {
        like(tagged("sky", "cloud"))
        database.codexLikesDao().updateLikeTags(PROFILE, SOURCE.id, POST_ID, "not json")

        repository.updatePost(tagged("sky", "cloud", "sun"))

        assertEquals(listOf("sky", "cloud", "sun"), likedTags())
    }

    private suspend fun like(post: Post) {
        repository.toggleLikeAndSyncSystemCodex(PROFILE, LIKES, "Likes", post, tags = post.canonicalTags.take(1))
    }

    private suspend fun likedTags(): List<String> = repository.observeLikes(PROFILE).first().single().tags

    private fun tagged(vararg tags: String) = Post(
        id = PostId(SOURCE, POST_ID),
        preview = ImageRef("https://example.com/p.jpg", null, "image/jpeg"),
        full = null,
        pageUrl = "https://example.com/post",
        width = 100,
        height = 100,
        canonicalTags = tags.toList(),
        rawTags = tags.toList(),
        authorName = "artist",
        createdAtEpochMs = 1L,
    )

    private companion object {
        const val PROFILE = "profile-main"
        const val LIKES = "system_likes_codex"
        const val POST_ID = "liked"
        val SOURCE = SourceKey.DANBOORU
    }
}
