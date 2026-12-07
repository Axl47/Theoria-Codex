package com.theoriacodex.data.android.room

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.theoriacodex.data.repository.BackupLibrary
import com.theoriacodex.data.repository.BackupSeries
import com.theoriacodex.data.repository.AppSettings
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.ProfileBackup
import com.theoriacodex.data.repository.ProfileBackupCodec
import com.theoriacodex.data.repository.ProfileLibraryIds
import com.theoriacodex.data.repository.RecentPostEntry
import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.data.repository.SmartRuleCodec
import com.theoriacodex.data.repository.StoredSeries
import com.theoriacodex.data.repository.StoredSeriesEntry
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.CodexAutomaticTag
import com.theoriacodex.domain.model.CodexItem
import com.theoriacodex.domain.model.GalleryReadingMode
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.PageLayout
import com.theoriacodex.domain.model.SmartCodexRule
import com.theoriacodex.domain.model.SmartRule
import com.theoriacodex.domain.model.SmartRuleEdit
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomProfileBackupStoreTest {
    private lateinit var database: TheoriaRoomDatabase
    private lateinit var content: RoomCodexLikesRepository
    private lateinit var recents: RoomRecentsRepository
    private lateinit var backups: RoomProfileBackupStore

    @Before fun setUp() {
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),
            TheoriaRoomDatabase::class.java).allowMainThreadQueries().build()
        content = RoomCodexLikesRepository(database, clock = { 10L })
        recents = RoomRecentsRepository(database, clock = { 20L })
        backups = RoomProfileBackupStore(database)
    }

    @After fun tearDown() = database.close()

    @Test fun `logical snapshot preserves order rules likes timestamps and independent recents memberships`() = runTest {
        val first = content.ensureCodex("a", "First")
        val second = content.ensureCodex("b", "Second")
        content.reorderCodices(listOf(second.codexId, first.codexId))
        content.setAutomaticTag(first.codexId, CodexAutomaticTag(SourceKey.PIXIV, "cat"), true)
        val post = post("42")
        content.addItems(first.codexId, listOf(post))
        content.toggleLikeAndSyncSystemCodex("profile-main", ProfileLibraryIds.likes("profile-main"), "Likes", post, listOf("cat"))
        recents.recordWatchedPost(post, ViewerStreamSource.SEARCH, "search", RecentPostSection.WATCHED, 3)
        recents.recordWatchedPost(post, ViewerStreamSource.CODEX, "codex", RecentPostSection.CODEX)
        recents.recordSearch(query(), "search")
        val snapshot = backups.snapshot(true)
        assertEquals(listOf("b", "a", "system_likes_codex"), snapshot.codices.map { it.codexId })
        assertEquals(listOf(CodexAutomaticTag(SourceKey.PIXIV, "cat")), snapshot.codices[1].automaticTags)
        assertEquals(setOf(RecentPostSection.WATCHED, RecentPostSection.CODEX), snapshot.watched.map { it.section }.toSet())
        assertEquals(3, snapshot.watched.single { it.section == RecentPostSection.WATCHED }.maxViewedMediaNumber)
        assertEquals(10L, snapshot.items.first().savedAtEpochMs)
        assertEquals(1, snapshot.posts.size)
        assertEquals(1, snapshot.likes.size)
        assertEquals(query(), snapshot.searches.single().query)
        assertTrue(backups.snapshot(false).watched.isEmpty())
        assertTrue(backups.snapshot(false).searches.isEmpty())
    }

    @Test fun `a Smart Codex snapshot keeps its rule and merges after local Codices without replacing a local rule (ADR 0257)`() = runTest {
        content.createSmartCodex("profile-main", "Mine", SmartCodexRule(tags = listOf("cat")))
        content.createSmartCodex("profile-main", "Unreadable", SmartCodexRule())
        val unreadable = content.observeCodices().first().last()
        database.openHelper.writableDatabase.execSQL(
            "UPDATE codices SET smart_rule = '{\"tags\":[],\"unknown\":1}' WHERE codex_id = ?", arrayOf(unreadable.codexId),
        )
        val snapshot = backups.snapshot(false)
        assertEquals(SmartRule.Readable(SmartCodexRule(tags = listOf("cat"))), snapshot.codices.first().smartRule)
        assertEquals(SmartRule.Unreadable("""{"tags":[],"unknown":1}"""), snapshot.codices.last().smartRule)

        val target = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),
            TheoriaRoomDatabase::class.java).allowMainThreadQueries().build()
        val local = RoomCodexLikesRepository(target)
        val existing = local.createCodex("Existing")
        val duplicate = snapshot.codices.first()
        target.openHelper.writableDatabase.execSQL(
            "INSERT INTO codices(codex_id,name,created_at_epoch_ms,display_order,smart_rule) VALUES(?,?,?,?,?)",
            arrayOf<Any>(duplicate.codexId, "Local", 1L, 2, SmartRuleCodec.encode(SmartCodexRule(tags = listOf("dog")))),
        )

        assertEquals(1, RoomProfileBackupStore(target).merge(snapshot))
        val merged = local.observeCodices().first()
        assertEquals(listOf(existing.codexId), merged.take(1).map { it.codexId })
        assertEquals(SmartRule.Readable(SmartCodexRule(tags = listOf("dog"))), merged.single { it.codexId == duplicate.codexId }.smartRule)
        assertEquals(snapshot.codices.last().smartRule, merged.last().smartRule)
        assertTrue(local.editSmartRule(duplicate.codexId, SmartRuleEdit.AddTag("cat")))
        assertFalse(local.editSmartRule(merged.last().codexId, SmartRuleEdit.AddTag("cat")))
        target.close()
    }

    @Test fun `series restore with their progress and add to a stored series without taking from it (ADR 0014)`() = runTest {
        val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_7"), "/title/1")
        val series = RoomSeriesRepository(database, clock = { 30L })
        series.store(
            Series(id, "Title", coverUrl = "https://cdn.test/c.jpg", language = "en", memo = """{"slug":"t1"}"""),
            listOf(SeriesEntry("/chapter/2", "Ch.2"), SeriesEntry("/chapter/1", "Ch.1", memo = """{"id":1}""")),
        )
        series.setFollowed(id, true)
        series.setReadingMode(id, GalleryReadingMode.VERTICAL)
        series.setDownloadNewChapters(id, true)
        series.recordProgress(id, "/chapter/1", position = 18, length = 18)
        series.recordProgress(id, "/chapter/2", position = 3, length = 20)
        series.store(Series(SeriesId(id.source, "/title/2"), "Glanced at"))
        val snapshot = backups.snapshot(includeRecents = false)
        assertEquals(listOf(id), snapshot.series.map { it.series.series.id })

        val restoredDatabase = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),
            TheoriaRoomDatabase::class.java).allowMainThreadQueries().build()
        val restoredAt = 60L
        val restored = RoomSeriesRepository(restoredDatabase, clock = { restoredAt })
        RoomProfileBackupStore(restoredDatabase).merge(snapshot)
        assertEquals(series.series(id), restored.series(id))
        assertEquals(series.entries(id), restored.entries(id))
        assertEquals(listOf("Title" to 1), restored.observeFollowed().first().map { it.series.title to it.unreadCount })

        restoredDatabase.openHelper.writableDatabase.execSQL("UPDATE series SET memo = NULL")
        restoredDatabase.openHelper.writableDatabase.execSQL("UPDATE series_entries SET memo = '{\"id\":\"device\"}' WHERE address = '/chapter/1'")
        restoredDatabase.openHelper.writableDatabase.execSQL("UPDATE series_entries SET last_read_at_epoch_ms = 10 WHERE address = '/chapter/1'")
        restored.setFollowed(id, false)
        restored.setDownloadNewChapters(id, false)
        restored.setReadingMode(id, GalleryReadingMode.RIGHT_TO_LEFT)
        restored.recordProgress(id, "/chapter/2", position = 20, length = 20)
        RoomProfileBackupStore(restoredDatabase).merge(snapshot)
        val kept = restored.series(id)!!
        assertTrue(kept.followed && kept.downloadNewChapters)
        assertEquals(30L, kept.followedAtEpochMs)
        assertEquals(30L, restored.entries(id).single { it.entry.address == "/chapter/1" }.lastReadAtEpochMs)
        assertEquals(restoredAt, restored.entries(id).single { it.entry.address == "/chapter/2" }.lastReadAtEpochMs)
        assertEquals(GalleryReadingMode.RIGHT_TO_LEFT, kept.readingMode)
        assertTrue(restored.entries(id).single { it.entry.address == "/chapter/2" }.read)
        assertEquals("""{"slug":"t1"}""", kept.series.memo)
        assertEquals("""{"id":"device"}""", restored.entries(id).single { it.entry.address == "/chapter/1" }.entry.memo)
        restoredDatabase.openHelper.writableDatabase.execSQL("UPDATE series SET memo = '{\"slug\":\"device\"}'")
        RoomProfileBackupStore(restoredDatabase).merge(snapshot)
        assertEquals("""{"slug":"device"}""", restored.series(id)!!.series.memo)
        restoredDatabase.close()
    }

    @Test fun `a series kept only for its reading mode or an opened chapter is in the backup (ADR 0014)`() = runTest {
        val series = RoomSeriesRepository(database, clock = { 30L })
        fun id(address: String) = SeriesId(SourceKey.parseOrThrow("custom_mihon_7"), address)
        val (mode, opened, glanced) = listOf("/mode", "/opened", "/glanced").map(::id)
        for (each in listOf(mode, opened, glanced)) series.store(Series(each, each.address), listOf(SeriesEntry("/chapter/1", "Ch.1")))
        series.setReadingMode(mode, GalleryReadingMode.VERTICAL)
        series.recordProgress(opened, "/chapter/1", position = 0, length = null)

        assertEquals(listOf(mode, opened), backups.snapshot(includeRecents = false).series.map { it.series.series.id })
    }

    @Test fun `a snapshot holding a like, a Codex item or an automatic tag from an unknown source fails instead of dropping it (ADR 0016)`() = runTest {
        val db = database.openHelper.writableDatabase
        db.execSQL("INSERT INTO codices(codex_id,name,created_at_epoch_ms,display_order) VALUES('saved','Saved',1,0)")
        db.execSQL("INSERT INTO posts(source,source_post_id,payload_json) VALUES('retired_source','1','{}')")
        val rows = mapOf(
            "liked_posts" to "INSERT INTO liked_posts VALUES('profile-main','retired_source','1',1,'[]')",
            "codex_items" to "INSERT INTO codex_items VALUES('saved','retired_source','1',1)",
            "codex_automatic_tags" to "INSERT INTO codex_automatic_tags(codex_id,source,tag_key,tag_display,group_index) VALUES('saved','retired_source','sky','sky',0)",
        )
        for ((table, insert) in rows) {
            db.execSQL(insert)
            val failure = runCatching { backups.snapshot(true) }.exceptionOrNull()
            db.execSQL("DELETE FROM $table WHERE source = 'retired_source'")

            assertTrue("$table: $failure", failure is IllegalArgumentException)
        }
    }

    @Test fun `shelves, a group choice and a layout on a series nobody follows or started survive a backup file into a fresh library (ADR 0014)`() = runTest {
        val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_7"), "/title/1")
        val shelved = database.seriesShelfDao()
        database.seriesDao().insertSeries(StoredSeries(Series(id, "Title"), preferredGroup = "Group A", pageLayout = PageLayout.SPREAD_COVER_ALONE).toEntity())
        val later = shelved.insertShelf(SeriesShelfEntity(0, "Later"))
        shelved.insertShelf(SeriesShelfEntity(0, "Empty"))
        val sorted = shelved.insertShelf(SeriesShelfEntity(0, "Sorted"))
        shelved.insertMembers(listOf(later, sorted).map { SeriesShelfMemberEntity(it, id.source.id, id.address) })
        val codec = ProfileBackupCodec()

        val written = codec.encode(ProfileBackup(1L, AppSettings(), backups.snapshot(includeRecents = false)))
        assertTrue(written.decodeToString().contains("\"version\":8"))
        val fresh = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),
            TheoriaRoomDatabase::class.java).allowMainThreadQueries().build()
        try {
            RoomProfileBackupStore(fresh).merge(codec.decode(written).library)

            assertEquals(listOf("Later", "Empty", "Sorted"), fresh.seriesShelfDao().shelves().map { it.name })
            val restored = RoomSeriesRepository(fresh).series(id)!!
            assertEquals("Group A" to PageLayout.SPREAD_COVER_ALONE, restored.preferredGroup to restored.pageLayout)
            assertEquals(listOf("Later", "Sorted"), RoomProfileBackupStore(fresh).snapshot(false).series.single().shelves)
        } finally {
            fresh.close()
        }
    }

    @Test fun `a restore keeps the device's group and layout, fills the blanks, and unions memberships (ADR 0014)`() = runTest {
        val source = SourceKey.parseOrThrow("custom_mihon_7")
        val settled = SeriesId(source, "/settled")
        val blank = SeriesId(source, "/blank")
        val shelved = database.seriesShelfDao()
        database.seriesDao().insertSeries(StoredSeries(Series(settled, "Settled"), preferredGroup = "Device", pageLayout = PageLayout.SINGLE).toEntity())
        database.seriesDao().insertSeries(StoredSeries(Series(blank, "Blank"), followed = true).toEntity())
        val device = shelved.insertShelf(SeriesShelfEntity(0, "Mine"))
        shelved.insertMembers(listOf(SeriesShelfMemberEntity(device, source.id, settled.address)))
        fun record(id: SeriesId) = BackupSeries(
            StoredSeries(Series(id, "Title"), preferredGroup = "Backup", pageLayout = PageLayout.SPREAD), emptyList(), listOf("Mine", "Theirs"),
        )

        backups.merge(BackupLibrary(emptyList(), emptyList(), emptyList(), emptyList(), series = listOf(record(settled), record(blank)),
            shelves = listOf("Mine", "Theirs", "Unused")))

        val repository = RoomSeriesRepository(database)
        val kept = repository.series(settled)!!
        assertEquals("Device" to PageLayout.SINGLE, kept.preferredGroup to kept.pageLayout)
        val filled = repository.series(blank)!!
        assertEquals("Backup" to PageLayout.SPREAD, filled.preferredGroup to filled.pageLayout)
        assertEquals(listOf("Mine", "Theirs", "Unused"), shelved.shelves().map { it.name })
        assertEquals(setOf(device, shelved.shelfNamed("Theirs")), shelved.shelvesOf(source.id, settled.address).map { it.shelfId }.toSet())
        assertEquals(2, shelved.shelvesOf(source.id, blank.address).size)

        backups.merge(BackupLibrary(emptyList(), emptyList(), emptyList(), emptyList(), series = listOf(record(settled)), shelves = listOf("Mine")))
        assertEquals(3, shelved.shelves().size)
        assertEquals(2, shelved.shelvesOf(source.id, settled.address).size)
    }

    @Test fun `restoring a backup never unfollows a series or turns off its new-chapter downloads (ADR 0014)`() = runTest {
        val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_7"), "/title/1")
        val series = RoomSeriesRepository(database, clock = { 30L })
        series.store(Series(id, "Title"), listOf(SeriesEntry("/chapter/1", "Ch.1")))
        series.setReadingMode(id, GalleryReadingMode.VERTICAL)
        val snapshot = backups.snapshot(includeRecents = false)
        series.setFollowed(id, true)
        series.setDownloadNewChapters(id, true)

        backups.merge(snapshot)

        val kept = series.series(id)!!
        assertEquals(Triple(true, true, 30L), Triple(kept.followed, kept.downloadNewChapters, kept.followedAtEpochMs))
    }

    @Test fun `an unfollowed series with chapters marked read from its page, never opened, makes the round trip (ADR 0014)`() = runTest {
        val series = RoomSeriesRepository(database, clock = { 30L })
        fun id(address: String) = SeriesId(SourceKey.parseOrThrow("custom_mihon_7"), address)
        val chapters = listOf(SeriesEntry("/chapter/2", "Ch.2"), SeriesEntry("/chapter/1", "Ch.1"))
        val (single, bulk, dropped, glanced) = listOf("/single", "/bulk", "/dropped", "/glanced").map(::id)
        val partway = id("/partway")
        for (each in listOf(single, bulk, dropped, glanced, partway)) series.store(Series(each, each.address), chapters)
        series.setEntriesRead(single, listOf("/chapter/1"), true)
        series.setAllRead(bulk, true)
        series.setEntriesRead(dropped, listOf("/chapter/1"), true)
        series.storeEntries(dropped, listOf(SeriesEntry("/chapter/2", "Ch.2")))
        series.recordProgress(partway, "/chapter/2", position = 3, length = 20)
        series.recordProgress(partway, "/chapter/1", position = 5, length = 18)
        series.setEntriesRead(partway, listOf("/chapter/1"), false)
        for (each in listOf(single, partway)) assertNull(series.series(each)?.lastOpenedEntry)
        series.storeEntries(partway, listOf(SeriesEntry("/chapter/1", "Ch.1")))

        val snapshot = backups.snapshot(includeRecents = false)
        assertEquals(listOf(bulk, dropped, partway, single), snapshot.series.map { it.series.series.id })

        val restoredDatabase = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),
            TheoriaRoomDatabase::class.java).allowMainThreadQueries().build()
        val restored = RoomSeriesRepository(restoredDatabase)
        RoomProfileBackupStore(restoredDatabase).merge(snapshot)
        for (each in listOf(single, bulk, partway)) assertEquals(series.entries(each), restored.entries(each))
        val dao = restoredDatabase.seriesDao()
        assertEquals(
            dao.allEntries(dropped.source.id, dropped.address).map { it.address to it.read }.toSet(),
            database.seriesDao().allEntries(dropped.source.id, dropped.address).map { it.address to it.read }.toSet(),
        )
        assertTrue(dao.allEntries(dropped.source.id, dropped.address).single { it.address == "/chapter/1" }.read)
        fun SeriesDao.progress(id: SeriesId) = allEntries(id.source.id, id.address).map { listOf(it.address, it.read, it.lastPage, it.sourceOrder) }.toSet()
        assertEquals(database.seriesDao().progress(partway), dao.progress(partway))
        assertTrue(dao.progress(partway).contains(listOf("/chapter/2", false, 3L, NOT_LISTED)))
        restoredDatabase.close()
    }

    @Test fun `a restore onto a series the device already opened merges progress and lists nothing the device lacks (ADR 0014, 0025)`() = runTest {
        val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_7"), "/title/1")
        val series = RoomSeriesRepository(database, clock = { 30L })
        val title = Series(id, "Title", language = "en")
        series.store(title, listOf(SeriesEntry("/chapter/2", "Ch.2"), SeriesEntry("/chapter/1", "Ch.1"), SeriesEntry("/chapter/0", "Ch.0")))
        series.setFollowed(id, true)
        series.recordProgress(id, "/chapter/0", position = 9, length = 9)
        series.recordProgress(id, "/chapter/1", position = 18, length = 18)
        series.recordProgress(id, "/chapter/2", position = 3, length = 20)
        val snapshot = backups.snapshot(includeRecents = false)

        val deviceDatabase = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(),
            TheoriaRoomDatabase::class.java).allowMainThreadQueries().build()
        val device = RoomSeriesRepository(deviceDatabase, clock = { 40L })
        device.store(title, listOf(SeriesEntry("/chapter/3", "Ch.3"), SeriesEntry("/chapter/2", "Ch.2"), SeriesEntry("/chapter/1", "Ch.1")))
        RoomProfileBackupStore(deviceDatabase).merge(snapshot)

        assertEquals("/chapter/2", device.series(id)!!.lastOpenedEntry)
        val merged = device.entries(id).associateBy { it.entry.address }
        assertEquals(setOf("/chapter/3", "/chapter/2", "/chapter/1"), merged.keys)
        assertTrue(merged.getValue("/chapter/1").read)
        assertEquals(3L to 20L, merged.getValue("/chapter/2").let { it.position to it.length })
        val dropped = deviceDatabase.seriesDao().allEntries(id.source.id, id.address).single { it.address == "/chapter/0" }
        assertTrue(dropped.read && dropped.sourceOrder == NOT_LISTED)
        assertEquals(listOf(2), device.observeFollowed().first().map { it.unreadCount })

        device.recordProgress(id, "/chapter/2", position = 7, length = 20)
        device.recordProgress(id, "/chapter/3", position = 2, length = 9)
        RoomProfileBackupStore(deviceDatabase).merge(snapshot)
        assertEquals("/chapter/3", device.series(id)!!.lastOpenedEntry)
        assertEquals(7, device.entries(id).single { it.entry.address == "/chapter/2" }.position)

        suspend fun progress() = device.entries(id).single { it.entry.address == "/chapter/2" }.let { it.position to it.length }
        deviceDatabase.seriesDao().mergeRestoredEntry(id.source.id, id.address, "/chapter/2", false, 8L, 10L, null, null, null, null)
        RoomProfileBackupStore(deviceDatabase).merge(snapshot)
        assertEquals(8L to 10L, progress())
        deviceDatabase.openHelper.writableDatabase.execSQL("UPDATE series_entries SET last_page = 2, page_count = 10 WHERE address = '/chapter/2'")
        RoomProfileBackupStore(deviceDatabase).merge(snapshot)
        assertEquals(3L to 20L, progress())

        val dao = deviceDatabase.seriesDao()
        fun reset(page: Long, count: Long?) = deviceDatabase.openHelper.writableDatabase
            .execSQL("UPDATE series_entries SET last_page = ?, page_count = ? WHERE address = '/chapter/2'", arrayOf(page, count))
        reset(5, 10)
        dao.mergeRestoredEntry(id.source.id, id.address, "/chapter/2", false, 20L, null, null, null, null, null)
        assertEquals(20L to null, progress())
        reset(20, null)
        dao.mergeRestoredEntry(id.source.id, id.address, "/chapter/2", false, 5L, 10L, null, null, null, null)
        assertEquals(20L to null, progress())
        reset(5, null)
        dao.mergeRestoredEntry(id.source.id, id.address, "/chapter/2", false, 4L, 10L, null, null, null, null)
        assertEquals(5L to 10L, progress())
        deviceDatabase.close()
    }

    @Test fun `a restored series' first refresh announces what its source listed since the backup`() = runTest {
        val id = SeriesId(SourceKey.parseOrThrow("custom_mihon_7"), "/title/1")
        val title = Series(id, "Title", language = "en")
        val chapter1 = SeriesEntry("/chapter/1", "Ch.1")
        val device = RoomSeriesRepository(database, clock = { 40L })
        backups.merge(BackupLibrary(emptyList(), emptyList(), emptyList(), emptyList(), series = listOf(
            BackupSeries(StoredSeries(title, followed = true), listOf(StoredSeriesEntry(chapter1, 0, firstSeenAtEpochMs = 5L))),
        )))

        val chapter2 = SeriesEntry("/chapter/2", "Ch.2")
        assertEquals(listOf(chapter2), device.storeEntries(id, listOf(chapter2, chapter1)))
    }

    @Test fun `replaying an import keeps existing media and history while repairing Likes membership (ADR 0014)`() = runTest {
        val post = post("42")
        content.ensureCodex("old", "Existing")
        content.addItem("old", post)
        recents.recordWatchedPost(post, ViewerStreamSource.SEARCH, "current", viewedMediaNumber = 5)
        recents.recordSearch(query(), "current-query")
        val old = backups.snapshot(true)
        val imported = old.copy(
            codices = old.codices.map { it.copy(codexId = "new", name = "Imported") },
            items = old.items.map { it.copy(codexId = "new") },
            posts = listOf(post.copy(preview = post.preview.copy(localPath = null), title = "Older title")),
            likes = listOf(com.theoriacodex.data.repository.LikedPost("restored-p", post.id, 2L, listOf("cat"))),
            watched = old.watched.map { it.copy(viewedAtEpochMs = 1L, maxViewedMediaNumber = 3) },
            searches = old.searches.map { it.copy(searchedAtEpochMs = 1L) },
        )
        backups.merge(imported)
        backups.merge(imported)
        assertEquals(post, content.getPost(post.id))
        assertEquals(3, content.observeCodices().first().size)
        assertEquals(listOf(post), content.observeCodexPosts("new", CodexSortMode.NEWEST_SAVED).first())
        assertEquals(1, content.observeLikes("restored-p").first().size)
        assertEquals(1, content.observeCodexItems(ProfileLibraryIds.likes("restored-p")).first().size)
        assertEquals(5, recents.observeWatchedPosts().first().single().maxViewedMediaNumber)
        assertEquals(20L, recents.observeSearches().first().single().searchedAtEpochMs)
    }

    @Test fun `deleting a Codex for Undo restores its place rules and otherwise orphaned posts (ADR 0016)`() = runTest {
        content.ensureCodex("a", "First")
        content.ensureCodex("b", "Second")
        content.setAutomaticTag("a", CodexAutomaticTag(SourceKey.PIXIV, "cat"), true)
        val post = post("42")
        content.addItems("a", listOf(post))

        val snapshot = requireNotNull(content.deleteCodexForUndo("a"))
        assertEquals(null, content.getPost(post.id))
        assertEquals(listOf("b"), content.observeCodices().first().map { it.codexId })

        content.ensureCodex("c", "First")
        content.restoreDeletedCodex(snapshot)

        val restored = content.observeCodices().first()
        assertEquals(listOf("a", "b", "c"), restored.map { it.codexId })
        assertEquals("First 2", restored.first().name)
        assertEquals(listOf(CodexAutomaticTag(SourceKey.PIXIV, "cat")), restored.first().automaticTags)
        assertEquals(listOf(post.id), content.observeCodexItems("a").first().map { it.postId })
        assertEquals(post.id, content.getPost(post.id)?.id)
        assertEquals(null, content.deleteCodexForUndo("missing"))
    }

    @Test fun `clearing Likes returns a snapshot that restores them and their membership`() = runTest {
        val likesCodex = ProfileLibraryIds.likes("profile-main")
        val post = post("42")
        content.toggleLikeAndSyncSystemCodex("profile-main", likesCodex, "Likes", post, listOf("cat"))

        val cleared = content.clearLikesAndLikedMemberships("profile-main", likesCodex)
        assertEquals(1, cleared.clearedLikes)
        assertTrue(content.observeLikedPostIds("profile-main").first().isEmpty())
        assertEquals(null, content.clearLikesAndLikedMemberships("profile-main", likesCodex).undo)

        content.restoreClearedLikes(requireNotNull(cleared.undo))

        assertEquals(setOf(post.id), content.observeLikedPostIds("profile-main").first())
        assertEquals(listOf("cat"), content.observeLikes("profile-main").first().single().tags)
        assertEquals(listOf(post.id), content.observeCodexItems(likesCodex).first().map { it.postId })
    }

    @Test fun `invalid membership rolls back every content write in an import`() = runTest {
        val post = post("new")
        val invalid = BackupLibrary(emptyList(), listOf(CodexItem("missing", post.id, 1L)), listOf(post), emptyList())
        assertTrue(runCatching { backups.merge(invalid) }.isFailure)
        assertEquals(null, content.getPost(post.id))
        assertFalse(content.observeCodices().first().isNotEmpty())
    }

    @Test fun `a restore that trims Recents deletes posts only the trimmed rows held (ADR 0025)`() = runTest {
        val posts = (0..DEFAULT_RECENT_WATCHED_LIMIT).map { index -> post("watched-$index") }
        val watched = posts.mapIndexed { index, post ->
            RecentPostEntry(post, viewedAtEpochMs = index + 1L, ViewerStreamSource.SEARCH, null)
        }
        content.ensureCodex("kept", "Kept")
        content.addItems("kept", listOf(posts[1]))

        backups.merge(BackupLibrary(emptyList(), emptyList(), posts, emptyList(), watched.asReversed()))

        assertEquals(DEFAULT_RECENT_WATCHED_LIMIT, recents.observeWatchedPosts().first().size)
        assertEquals(null, content.getPost(posts[0].id))
        assertEquals(posts[1].id, content.getPost(posts[1].id)?.id)
        assertEquals(posts.last().id, content.getPost(posts.last().id)?.id)
    }

    @Test fun `legacy Likes without snapshots and independently saved Likes members are preserved`() = runTest {
        database.codexLikesDao().insertLike(LikedPostEntity("profile-main", "PIXIV", "legacy", 1L, "[\"cat\"]"))
        val systemId = ProfileLibraryIds.likes("profile-main")
        content.ensureCodex(systemId, "Likes")
        content.addItem(systemId, post("independent"))
        val snapshot = backups.snapshot(false)
        assertEquals(setOf("legacy", "independent"), snapshot.posts.map { it.id.sourcePostId }.toSet())
        backups.merge(snapshot)
        assertEquals(setOf("legacy", "independent"), content.observeCodexItems(systemId).first().map { it.postId.sourcePostId }.toSet())
        assertEquals(listOf("legacy"), content.observeLikes("profile-main").first().map { it.postId.sourcePostId })
    }
}

private fun post(id: String) = Post(PostId(SourceKey.PIXIV, id),
    ImageRef("https://example.test/$id.jpg", "/existing/$id.jpg", "image/jpeg"), null,
    pageUrl = "https://example.test/$id", width = 100, height = 100, canonicalTags = listOf("cat"),
    rawTags = listOf("cat"), authorName = "Artist", createdAtEpochMs = 1L, title = "Existing title")

private fun query() = Query(QueryMode.Source(SourceKey.PIXIV), listOf("cat"), emptyList<String>(), SortMode.NEWEST, null, null)
