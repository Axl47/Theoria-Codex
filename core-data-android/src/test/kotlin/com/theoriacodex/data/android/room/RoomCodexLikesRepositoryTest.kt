package com.theoriacodex.data.android.room

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.LibraryPost
import com.theoriacodex.data.repository.ProfileLibraryWriteGuard
import com.theoriacodex.domain.model.CodexAutomaticTag
import com.theoriacodex.domain.model.CreatorProfile
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.PostTaxonomyTerm
import com.theoriacodex.domain.model.SearchFacet
import com.theoriacodex.domain.model.SourceKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomCodexLikesRepositoryTest {
    private lateinit var database: TheoriaRoomDatabase
    private var now = 100L
    private var id = 0

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, TheoriaRoomDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `codex contract preserves naming order membership and post hydration`() = runTest {
        val repository = repository()
        val first = repository.createCodex(" Favorites ")
        val second = repository.createCodex("favorites")
        val third = repository.createCodex("  ")
        val sparse = post("pixiv", SourceKey.PIXIV).copy(full = null, title = null)
        val ai = post("ai", SourceKey.AIBOORU)

        repository.addItem(first.codexId, sparse)
        repository.addItem(first.codexId, sparse)
        repository.addItem(first.codexId, ai)
        repository.reorderCodices(listOf(third.codexId, first.codexId, second.codexId))

        assertEquals("Favorites", first.name)
        assertEquals("favorites 2", second.name)
        assertEquals("Codex", third.name)
        assertEquals(
            listOf(third.codexId, first.codexId, second.codexId),
            repository.observeCodices().first().map { codex -> codex.codexId },
        )
        assertEquals(2, repository.observeCodexItems(first.codexId).first().size)
        assertEquals(
            listOf(SourceKey.AIBOORU, SourceKey.PIXIV),
            repository.observeCodexPosts(first.codexId, CodexSortMode.BY_SOURCE)
                .first()
                .map { value -> value.id.source },
        )

        val hydrated = sparse.copy(
            title = "Hydrated",
            full = ImageRef("https://example.com/full/pixiv.jpg", null, "image/jpeg"),
        )
        repository.updatePost(hydrated)
        assertEquals(hydrated, repository.getPost(hydrated.id))
    }

    @Test
    fun `bulk membership restore preserves timestamps without replacing newer membership`() = runTest {
        val repository = repository()
        val codex = repository.createCodex("Saved")
        val first = post("first")
        val second = post("second")
        repository.addItem(codex.codexId, first)
        repository.addItem(codex.codexId, second)
        val snapshots = repository.observeCodexItems(codex.codexId).first()

        repository.removeItems(codex.codexId, setOf(first.id, second.id))
        assertTrue(repository.observeCodexItems(codex.codexId).first().isEmpty())

        repository.restoreItems(snapshots, listOf(first, second))
        assertEquals(snapshots, repository.observeCodexItems(codex.codexId).first())

        repository.removeItems(codex.codexId, setOf(first.id))
        repository.addItem(codex.codexId, first)
        val newerFirst = repository.observeCodexItems(codex.codexId).first().single { it.postId == first.id }
        repository.restoreItems(snapshots.filter { it.postId == first.id }, listOf(first))
        assertEquals(
            newerFirst,
            repository.observeCodexItems(codex.codexId).first().single { it.postId == first.id },
        )
    }

    @Test
    fun `bulk import commits one deduplicated membership set`() = runTest {
        val repository = repository()
        val first = post("1")
        val second = post("2")

        val result = repository.importCodex(
            codexId = "imported",
            name = "Imported",
            posts = listOf(first, first.copy(title = "newer"), second),
        )

        assertEquals("imported", result.codex.codexId)
        assertEquals(2, result.acceptedPosts)
        assertEquals(2, result.insertedMemberships)
        assertEquals(2, repository.observeCodexItems("imported").first().size)
    }

    @Test
    fun `bulk reorder accepts only one complete Codex order`() = runTest {
        val repository = repository()
        val first = repository.createCodex("First")
        val second = repository.createCodex("Second")
        val third = repository.createCodex("Third")

        val rejected = repository.reorderCodices(listOf(first.codexId, first.codexId, third.codexId))

        assertFalse(rejected.applied)
        assertEquals(0, rejected.movedCodices)
        assertEquals(
            listOf(first.codexId, second.codexId, third.codexId),
            repository.observeCodices().first().map { codex -> codex.codexId },
        )

        val applied = repository.reorderCodices(listOf(third.codexId, first.codexId, second.codexId))

        assertTrue(applied.applied)
        assertEquals(3, applied.movedCodices)
        assertEquals(
            listOf(third.codexId, first.codexId, second.codexId),
            repository.observeCodices().first().map { codex -> codex.codexId },
        )
    }

    @Test
    fun `like and system Codex membership toggle and clear atomically (ADR 0016)`() = runTest {
        val repository = repository()
        val post = post("liked")

        assertTrue(
            repository.toggleLikeAndSyncSystemCodex(
                profileId = " profile-main ",
                systemCodexId = "system_likes_codex",
                systemCodexName = "Likes",
                post = post,
                tags = listOf(" Tag ", "tag", "Other"),
            ).nowLiked
        )
        assertEquals(listOf("Tag", "Other"), repository.observeLikes("profile-main").first().single().tags)
        assertEquals(listOf(post), repository.observeCodexPosts("system_likes_codex", CodexSortMode.NEWEST_SAVED).first())

        assertFalse(
            repository.toggleLikeAndSyncSystemCodex(
                profileId = "profile-main",
                systemCodexId = "system_likes_codex",
                systemCodexName = "Likes",
                post = post,
                tags = emptyList(),
            ).nowLiked
        )
        assertTrue(repository.observeLikes("profile-main").first().isEmpty())
        assertTrue(repository.observeCodexItems("system_likes_codex").first().isEmpty())

        repository.toggleLikeAndSyncSystemCodex(
            profileId = "profile-main",
            systemCodexId = "system_likes_codex",
            systemCodexName = "Likes",
            post = post,
            tags = listOf("again"),
        )
        val cleared = repository.clearLikesAndLikedMemberships(
            "profile-main",
            "system_likes_codex",
        )
        assertTrue(repository.observeLikes("profile-main").first().isEmpty())
        assertTrue(repository.observeCodexItems("system_likes_codex").first().isEmpty())
        assertEquals(1, cleared.clearedLikes)
        assertEquals(1, cleared.removedMemberships)
    }

    @Test
    fun `matching like adds profile eligible automatic memberships and unlike preserves them`() = runTest {
        val repository = repository()
        val matching = repository.createCodex("Matching")
        val nonmatching = repository.createCodex("Nonmatching")
        val excludedProfile = repository.createCodex("Other profile")
        repository.setAutomaticTag(
            matching.codexId,
            CodexAutomaticTag(SourceKey.PIXIV, "landscape"),
            enabled = true,
        )
        repository.setAutomaticTag(
            nonmatching.codexId,
            CodexAutomaticTag(SourceKey.PIXIV, "portrait"),
            enabled = true,
        )
        repository.setAutomaticTag(
            excludedProfile.codexId,
            CodexAutomaticTag(SourceKey.PIXIV, "landscape"),
            enabled = true,
        )
        val likedPost = post("automatic")

        val liked = repository.toggleLikeAndSyncSystemCodex(
            profileId = "profile-main",
            systemCodexId = "system_likes_codex",
            systemCodexName = "Likes",
            post = likedPost,
            tags = likedPost.canonicalTags,
            eligibleAutomaticCodexIds = setOf(matching.codexId, nonmatching.codexId),
        )

        assertTrue(liked.nowLiked)
        assertEquals(1, liked.automaticMembershipsAdded)
        assertEquals(listOf(likedPost.id), repository.observeCodexItems(matching.codexId).first().map { it.postId })
        assertTrue(repository.observeCodexItems(nonmatching.codexId).first().isEmpty())
        assertTrue(repository.observeCodexItems(excludedProfile.codexId).first().isEmpty())

        val unliked = repository.toggleLikeAndSyncSystemCodex(
            profileId = "profile-main",
            systemCodexId = "system_likes_codex",
            systemCodexName = "Likes",
            post = likedPost,
            tags = emptyList(),
            eligibleAutomaticCodexIds = setOf(matching.codexId),
        )

        assertFalse(unliked.nowLiked)
        assertEquals(0, unliked.automaticMembershipsAdded)
        assertEquals(listOf(likedPost.id), repository.observeCodexItems(matching.codexId).first().map { it.postId })
        assertTrue(repository.observeCodexItems("system_likes_codex").first().isEmpty())
    }

    @Test
    fun `automatic tags round trip with source aware identity`() = runTest {
        val repository = repository()
        val codex = repository.createCodex("Automatic")

        repository.setAutomaticTag(
            codex.codexId,
            CodexAutomaticTag(SourceKey.GELBOORU, "blue sky"),
            enabled = true,
        )
        repository.setAutomaticTag(
            codex.codexId,
            CodexAutomaticTag(SourceKey.GELBOORU, "blue_sky"),
            enabled = true,
        )

        assertEquals(
            listOf(CodexAutomaticTag(SourceKey.GELBOORU, "blue sky")),
            repository.observeCodex(codex.codexId).first()?.automaticTags,
        )
        repository.setAutomaticTag(
            codex.codexId,
            CodexAutomaticTag(SourceKey.GELBOORU, "blue_sky"),
            enabled = false,
        )
        assertTrue(repository.observeCodex(codex.codexId).first()?.automaticTags.isNullOrEmpty())
    }

    @Test
    fun `automatic tag group identity round trips`() = runTest {
        val repository = repository()
        val codex = repository.createCodex("Grouped Automatic")

        repository.setAutomaticTag(
            codex.codexId,
            CodexAutomaticTag(SourceKey.PIXIV, "tag1", groupIndex = 0),
            enabled = true,
        )
        repository.setAutomaticTag(
            codex.codexId,
            CodexAutomaticTag(SourceKey.PIXIV, "tag2", groupIndex = 1),
            enabled = true,
        )

        assertEquals(
            listOf(
                CodexAutomaticTag(SourceKey.PIXIV, "tag1", groupIndex = 0),
                CodexAutomaticTag(SourceKey.PIXIV, "tag2", groupIndex = 1),
            ),
            repository.observeCodex(codex.codexId).first()?.automaticTags,
        )
    }

    @Test
    fun `undoing Likes clear restores the payload of a like outside the Likes codex`() = runTest {
        val repository = repository()
        val liked = post("liked")
        repository.toggleLikeAndSyncSystemCodex(
            profileId = "profile-main",
            systemCodexId = "system_likes_codex",
            systemCodexName = "Likes",
            post = liked,
            tags = listOf("tag"),
        )
        repository.removeItems("system_likes_codex", setOf(liked.id))

        val cleared = repository.clearLikesAndLikedMemberships("profile-main", "system_likes_codex")
        assertNull(repository.getPost(liked.id))
        repository.restoreClearedLikes(requireNotNull(cleared.undo))

        assertEquals(listOf(liked.id), repository.observeLikes("profile-main").first().map { it.postId })
        assertEquals(liked, repository.getPost(liked.id))
    }

    @Test
    fun `undoing Likes clear keeps payloads updated after the clear`() = runTest {
        val repository = repository()
        val member = post("member")
        val likeOnly = post("like-only")
        val other = repository.createCodex("Other")
        listOf(member, likeOnly).forEach { liked ->
            repository.toggleLikeAndSyncSystemCodex("profile-main", "system_likes_codex", "Likes", liked, listOf("tag"))
            repository.addItem(other.codexId, liked)
        }
        repository.removeItems("system_likes_codex", setOf(likeOnly.id))
        val cleared = repository.clearLikesAndLikedMemberships("profile-main", "system_likes_codex")
        listOf(member, likeOnly).forEach { liked -> repository.updatePost(liked.copy(title = "Updated ${liked.id.sourcePostId}")) }

        repository.restoreClearedLikes(requireNotNull(cleared.undo))

        assertEquals("Updated member", repository.getPost(member.id)?.title)
        assertEquals("Updated like-only", repository.getPost(likeOnly.id)?.title)
        assertEquals(listOf(member.id), repository.observeCodexItems("system_likes_codex").first().map { it.postId })
    }

    @Test
    fun `undoing Likes clear fills a payload recreated sparsely after the clear`() = runTest {
        val repository = repository()
        val liked = post("liked")
        val other = repository.createCodex("Other")
        repository.toggleLikeAndSyncSystemCodex("profile-main", "system_likes_codex", "Likes", liked, listOf("tag"))
        val cleared = repository.clearLikesAndLikedMemberships("profile-main", "system_likes_codex")
        assertNull(repository.getPost(liked.id))
        repository.addItem(other.codexId, liked.copy(title = "Newer title", full = null))

        repository.restoreClearedLikes(requireNotNull(cleared.undo))

        val restored = repository.getPost(liked.id)
        assertEquals("Newer title", restored?.title)
        assertEquals(liked.full, restored?.full)
    }

    @Test
    fun `undoing Likes clear for a retired profile restores nothing`() = runTest {
        val guard = ProfileLibraryWriteGuard()
        val repository = RoomCodexLikesRepository(database, clock = { now++ }, newId = { "codex-${id++}" }, writeGuard = guard)
        val liked = post("liked")
        repository.toggleLikeAndSyncSystemCodex("profile-main", "system_likes_codex", "Likes", liked, listOf("tag"))
        repository.removeItems("system_likes_codex", setOf(liked.id))
        val cleared = repository.clearLikesAndLikedMemberships("profile-main", "system_likes_codex")

        guard.retire("profile-main")

        assertTrue(runCatching { repository.restoreClearedLikes(requireNotNull(cleared.undo)) }.isFailure)
        assertTrue(repository.observeLikes("profile-main").first().isEmpty())
        assertNull(repository.getPost(liked.id))
    }

    @Test
    fun `ordinary Likes clear removes only pre-clear liked memberships (ADR 0018)`() = runTest {
        val repository = repository()
        val liked = post("liked")
        val manuallySaved = post("manual")
        repository.toggleLikeAndSyncSystemCodex(
            profileId = "profile-main",
            systemCodexId = "system_likes_codex",
            systemCodexName = "Likes",
            post = liked,
            tags = listOf("tag"),
        )
        repository.addItem("system_likes_codex", manuallySaved)

        val cleared = repository.clearLikesAndLikedMemberships(
            "profile-main",
            "system_likes_codex",
        )

        assertTrue(repository.observeLikes("profile-main").first().isEmpty())
        assertEquals(
            listOf(manuallySaved),
            repository.observeCodexPosts("system_likes_codex", CodexSortMode.NEWEST_SAVED).first(),
        )
        assertNull(repository.getPost(liked.id))
        assertEquals(manuallySaved, repository.getPost(manuallySaved.id))
        assertEquals(1, cleared.clearedLikes)
        assertEquals(1, cleared.removedMemberships)
    }

    @Test
    fun `versioned local Post payload round trips every field`() = runTest {
        val repository = repository()
        val creator = CreatorProfile(
            source = SourceKey.PIXIV,
            displayName = "Primary Artist",
            profileId = "primary-id",
            profileUrl = "https://example.com/primary",
            uploadsQuery = "user:primary",
        )
        val collaborator = CreatorProfile(
            source = SourceKey.GELBOORU,
            displayName = "Collaborator",
            profileId = "collaborator-id",
            profileUrl = null,
            uploadsQuery = "artist:collaborator",
        )
        val complete = Post(
            id = PostId(SourceKey.PIXIV, "complete"),
            preview = ImageRef(
                url = "https://example.com/preview.webp",
                localPath = "/cache/preview.webp",
                mime = "image/webp",
                progressiveUrls = listOf("https://example.com/preview-small.webp"),
                isAnimated = true,
            ),
            full = ImageRef(
                url = "https://example.com/full.png",
                localPath = "/cache/full.png",
                mime = "image/png",
                progressiveUrls = listOf("https://example.com/full-medium.png"),
                isAnimated = false,
            ),
            media = listOf(
                ImageRef("https://example.com/page-1.jpg", null, "image/jpeg"),
                ImageRef(null, "/cache/page-2.jpg", "image/jpeg", isAnimated = false),
            ),
            pageUrl = "https://example.com/posts/complete",
            width = 2048,
            height = 3072,
            canonicalTags = listOf("blue_hair", "night"),
            rawTags = listOf("Blue Hair", "Night"),
            authorName = "Primary Artist",
            createdAtEpochMs = 123456789L,
            title = "Complete Post",
            creatorProfile = creator,
            durationMs = 42_000L,
            mediaCount = 2,
            taxonomy = listOf(
                PostTaxonomyTerm("blue_hair", SearchFacet.TAG, "pixiv"),
                PostTaxonomyTerm("Primary Artist", SearchFacet.ARTIST, "pixiv"),
            ),
            creatorProfiles = listOf(creator, collaborator),
        )
        val codex = repository.createCodex("Round trip")

        repository.addItem(codex.codexId, complete)

        assertEquals(complete, repository.getPost(complete.id))
    }

    @Test
    fun `unsupported and malformed local Post payloads fail explicitly (ADR 0016, 0038)`() = runTest {
        val repository = repository()
        database.codexLikesDao().insertPost(
            PostEntity("PIXIV", "unsupported", """{"schemaVersion":99}""")
        )
        database.codexLikesDao().insertPost(
            PostEntity(
                "PIXIV",
                "malformed",
                """{"schemaVersion":1,"source":"PIXIV","sourcePostId":"malformed"}""",
            )
        )

        assertTrue(
            runCatching { repository.getPost(PostId(SourceKey.PIXIV, "unsupported")) }
                .exceptionOrNull() is UnsupportedLocalPostPayloadVersionException
        )
        assertTrue(
            runCatching { repository.getPost(PostId(SourceKey.PIXIV, "malformed")) }
                .exceptionOrNull() is MalformedLocalPostPayloadException
        )
    }

    @Test
    fun `database failure rolls back both like and system Codex (ADR 0016, 0018)`() = runTest {
        val repository = repository()
        database.openHelper.writableDatabase.execSQL(
            """
            CREATE TRIGGER reject_codex_item
            BEFORE INSERT ON codex_items
            BEGIN
              SELECT RAISE(ABORT, 'test rejection');
            END
            """.trimIndent()
        )

        val failure = runCatching {
            repository.toggleLikeAndSyncSystemCodex(
                profileId = "profile-main",
                systemCodexId = "system_likes_codex",
                systemCodexName = "Likes",
                post = post("rollback"),
                tags = listOf("tag"),
            )
        }

        assertTrue(failure.isFailure)
        assertTrue(repository.observeLikes("profile-main").first().isEmpty())
        assertNull(repository.observeCodex("system_likes_codex").first())
    }

    @Test
    fun `likes and Codex items from a custom source round trip without a site profile (ADR 0031)`() = runTest {
        val repository = repository()
        val custom = requireNotNull(SourceKey.parse("custom_safebooru_org"))
        val post = post("123", custom)

        repository.toggleLikeAndSyncSystemCodex(
            profileId = "profile-main",
            systemCodexId = "system_likes_codex",
            systemCodexName = "Likes",
            post = post,
            tags = listOf("cat_ears"),
        )

        assertEquals(post.id, repository.observeLikes("profile-main").first().single().postId)
        assertEquals(listOf(post), repository.observeCodexPosts("system_likes_codex", CodexSortMode.NEWEST_SAVED).first())
        assertEquals(post.id, repository.observeCodexItems("system_likes_codex").first().single().postId)
    }

    @Test
    fun `the library rereads its posts when membership changes, not when a saved post's data does (ADR 0013)`() = runBlocking {
        val repository = repository()
        val codex = repository.createCodex("Kept")
        repository.addItem(codex.codexId, post("one"))
        val updates = Channel<List<Post>>(Channel.UNLIMITED)
        val watching = launch(Dispatchers.IO) { repository.observeLibraryPosts(setOf(codex.codexId)).collect(updates::send) }
        assertEquals(listOf("one"), withTimeout(UPDATE_TIMEOUT_MS) { updates.receive() }.map { it.id.sourcePostId })

        repository.updatePost(post("one").copy(title = "edited"))
        delay(QUIET_MS)
        assertTrue(updates.isEmpty)

        repository.addItem(codex.codexId, post("two"))
        val after = withTimeout(UPDATE_TIMEOUT_MS) { updates.receive() }
        assertEquals(setOf("one", "two"), after.map { it.id.sourcePostId }.toSet())
        assertEquals("edited", after.first { it.id.sourcePostId == "one" }.title)
        watching.cancel()
    }

    @Test
    fun `the library holds each post its codices save once, by source then id, as removals land (ADR 0013)`() = runTest {
        val repository = repository()
        val first = repository.createCodex("First")
        val second = repository.createCodex("Second")
        val outside = repository.createCodex("Outside")
        val shared = post("b")
        val sameId = post("b", SourceKey.GELBOORU)
        val early = post("a")
        repository.addItems(first.codexId, listOf(shared, sameId))
        repository.addItems(second.codexId, listOf(shared, early))
        repository.addItem(outside.codexId, post("c"))
        database.codexLikesDao().insertPost(PostEntity("GELBOORU", "a", LocalPostPayloadCodec.encode(post("a", SourceKey.GELBOORU))))
        suspend fun library() = repository.observeLibraryPosts(setOf(first.codexId, second.codexId)).first().map(Post::id)

        assertEquals(listOf(sameId.id, early.id, shared.id), library())
        repository.removeItems(first.codexId, setOf(shared.id, sameId.id))
        assertEquals(listOf(early.id, shared.id), library())
        repository.removeItems(second.codexId, setOf(shared.id))
        assertEquals(listOf(early.id), library())
    }

    @Test
    fun `library search sees every membership and post change with each post's first and last save (ADR 0243)`() = runBlocking {
        val repository = repository()
        val first = repository.createCodex("First")
        val second = repository.createCodex("Second")
        repository.addItem(first.codexId, post("x"))
        repository.addItem(first.codexId, post("y"))
        val updates = Channel<List<LibraryPost>>(Channel.UNLIMITED)
        val watching = launch(Dispatchers.IO) { repository.observeLibrary(setOf(first.codexId, second.codexId)).collect(updates::send) }
        suspend fun next() = withTimeout(UPDATE_TIMEOUT_MS) { updates.receive() }.associateBy { it.post.id.sourcePostId }

        val start = next()
        assertEquals(start.getValue("x").firstSavedAtEpochMs, start.getValue("x").lastSavedAtEpochMs)
        repository.addItem(second.codexId, post("x"))
        val saved = next()
        assertEquals(start.getValue("x").firstSavedAtEpochMs, saved.getValue("x").firstSavedAtEpochMs)
        assertTrue(saved.getValue("x").lastSavedAtEpochMs > saved.getValue("y").lastSavedAtEpochMs)
        repository.updatePost(post("y").copy(title = "edited"))
        assertEquals("edited", next().getValue("y").post.title)
        repository.removeItems(first.codexId, setOf(post("x").id))
        val moved = next().getValue("x")
        assertEquals(saved.getValue("x").lastSavedAtEpochMs, moved.firstSavedAtEpochMs)
        repository.removeItems(second.codexId, setOf(post("x").id))
        assertEquals(setOf("y"), next().keys)
        watching.cancel()
    }

    @Test
    fun `every sort of a Codex reuses one decoded copy of its posts (ADR 0013)`() = runTest {
        val repository = repository()
        val codex = repository.createCodex("Kept")
        repository.addItem(codex.codexId, post("one"))
        repository.addItem(codex.codexId, post("two"))

        val sorted = CodexSortMode.entries.associateWith { repository.observeCodexPosts(codex.codexId, it).first() }

        assertEquals(listOf("two", "one"), sorted.getValue(CodexSortMode.NEWEST_SAVED).map { it.id.sourcePostId })
        assertEquals(listOf("one", "two"), sorted.getValue(CodexSortMode.OLDEST_SAVED).map { it.id.sourcePostId })
        val first = sorted.getValue(CodexSortMode.NEWEST_SAVED).associateBy { it.id }
        for ((mode, posts) in sorted) for (each in posts) assertSame(mode.name, first.getValue(each.id), each)
    }

    @Test
    fun `a payload under another post's key or without a schema version is refused, not read as a missing post (ADR 0016)`() = runTest {
        val repository = repository()
        val payload = LocalPostPayloadCodec.encode(post("b"))
        database.codexLikesDao().insertPost(PostEntity("PIXIV", "a", payload))
        database.codexLikesDao().insertPost(PostEntity("PIXIV", "b", JsonObject(Json.parseToJsonElement(payload).jsonObject - "schemaVersion").toString()))

        for (id in listOf("a", "b")) {
            val failure = runCatching { repository.getPost(PostId(SourceKey.PIXIV, id)) }.exceptionOrNull()
            assertTrue("$id: $failure", failure is MalformedLocalPostPayloadException)
        }
    }

    @Test
    fun `rows from a retired source are skipped and a like with unreadable tags is still listed (ADR 0016)`() = runTest {
        val repository = repository()
        val codex = repository.createCodex("Kept")
        repository.addItem(codex.codexId, post("kept"))
        repository.toggleLikeAndSyncSystemCodex("profile-main", "system_likes_codex", "Likes", post("liked"), listOf("tag"))
        database.openHelper.writableDatabase.run {
            execSQL("INSERT INTO posts(source,source_post_id,payload_json) VALUES('retired_source','1','{}')")
            execSQL("INSERT INTO codex_items VALUES(?,'retired_source','1',1)", arrayOf(codex.codexId))
            execSQL("INSERT INTO liked_posts VALUES('profile-main','retired_source','1',1,'[]')")
            execSQL("INSERT INTO codex_automatic_tags(codex_id,source,tag_key,tag_display,group_index) VALUES(?,'retired_source','sky','sky',0)", arrayOf(codex.codexId))
            execSQL("UPDATE liked_posts SET tags_json = 'not json' WHERE source_post_id = 'liked'")
        }

        assertEquals(listOf(post("kept").id), repository.observeCodexItems(codex.codexId).first().map { it.postId })
        val likes = repository.observeLikes("profile-main").first()
        assertEquals(listOf(post("liked").id), likes.map { it.postId })
        assertEquals(emptyList<String>(), likes.single().tags)
        assertEquals(setOf(post("liked").id), repository.observeLikedPostIds("profile-main").first())
        assertEquals(emptyList<CodexAutomaticTag>(), repository.observeCodex(codex.codexId).first()?.automaticTags)
    }

    @Test
    fun `a source has library data once any of its posts is stored`() = runTest {
        val repository = repository()
        assertFalse(repository.hasLibraryData(SourceKey.GELBOORU))

        val codex = repository.createCodex("Saved")
        repository.addItem(codex.codexId, post("1", SourceKey.GELBOORU))

        assertTrue(repository.hasLibraryData(SourceKey.GELBOORU))
        assertFalse(repository.hasLibraryData(SourceKey.DANBOORU))
    }

    private fun repository(): RoomCodexLikesRepository {
        return RoomCodexLikesRepository(
            database = database,
            clock = { now++ },
            newId = { "codex-${id++}" },
        )
    }
}

private fun post(
    id: String,
    source: SourceKey = SourceKey.PIXIV,
): Post {
    val creator = CreatorProfile(
        source = source,
        displayName = "artist",
        profileId = "profile-$id",
        profileUrl = "https://example.com/creator/$id",
        uploadsQuery = "uploads-$id",
    )
    return Post(
        id = PostId(source, id),
        preview = ImageRef("https://example.com/$id.jpg", null, "image/jpeg"),
        full = ImageRef("https://example.com/full/$id.jpg", null, "image/jpeg"),
        pageUrl = "https://example.com/post/$id",
        width = 100,
        height = 100,
        canonicalTags = listOf("landscape"),
        rawTags = listOf("landscape"),
        authorName = "artist",
        createdAtEpochMs = 1L,
        title = "Post $id",
        creatorProfile = creator,
    )
}

private const val UPDATE_TIMEOUT_MS = 5_000L
private const val QUIET_MS = 500L
