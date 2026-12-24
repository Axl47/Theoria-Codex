package com.theoriacodex.data.android.room

import android.content.Context
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import com.theoriacodex.data.repository.CodexSortMode
import com.theoriacodex.data.repository.ForYouVerdict
import com.theoriacodex.data.repository.ForYouVerdictKind
import com.theoriacodex.data.repository.RecentPostSection
import com.theoriacodex.data.repository.RecentSearchKind
import com.theoriacodex.data.repository.StoredMediaDurationKey
import com.theoriacodex.data.repository.StoredMediaDurationState
import com.theoriacodex.data.repository.ViewerStreamSource
import com.theoriacodex.domain.model.CodexAutomaticTag
import com.theoriacodex.domain.model.ImageRef
import com.theoriacodex.domain.model.Post
import com.theoriacodex.domain.model.PostId
import com.theoriacodex.domain.model.Query
import com.theoriacodex.domain.model.QueryMode
import com.theoriacodex.domain.model.SortMode
import com.theoriacodex.domain.model.SourceKey
import com.theoriacodex.domain.series.Series
import com.theoriacodex.domain.series.SeriesEntry
import com.theoriacodex.domain.series.SeriesId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

object RoomUpgradeScenario {
    private const val PICTURE_HASH = 0x5E5E_0000_FFFFL
    private const val SITE = "custom_mihon_example_org"
    private val seriesId = SeriesId(SourceKey.parseOrThrow(SITE), "/title/1")
    private val sitePost = PostId(SourceKey.parseOrThrow(SITE), "site")
    suspend fun verify(context: Context, helper: MigrationTestHelper) = withContext<Unit>(Dispatchers.IO) {
        val name = "upgrade-journey.db"
        context.deleteDatabase(name)
        try {
            helper.createDatabase(name, 25).use(::seed)
            val shared = post("shared")
            val durationKey = StoredMediaDurationKey(shared.id, "full-media-v1")
            val duration = StoredMediaDurationState.Known(12_000L, "PROVIDER")

            withDatabase(context, name) { database ->
                val collections = RoomCodexLikesRepository(database, clock = { 100L })
                val recents = RoomRecentsRepository(database, clock = { 100L })
                assertEquals(listOf("saved", "likes-a", "likes-b"), collections.observeCodices().first().map { it.codexId })
                assertEquals(listOf(post("other"), shared), collections.observeCodexPosts("saved", CodexSortMode.NEWEST_SAVED).first())
                assertEquals(listOf(20L, 10L), collections.observeCodexItems("saved").first().map { it.savedAtEpochMs })
                for (profile in listOf("a", "b")) {
                    assertEquals(shared.id, collections.observeLikes(profile).first().single().postId)
                    assertEquals(listOf("sky"), collections.observeLikes(profile).first().single().tags)
                    assertEquals(listOf(shared), collections.observeCodexPosts("likes-$profile", CodexSortMode.NEWEST_SAVED).first())
                }
                assertLegacyRecents(recents)
                assertSiteRowsKept(database)
                assertSeriesKept(database)
                assertEquals(StoredMediaDurationState.Known(9_000L, "EXTRACTOR"), RoomMediaDurationRepository(database).get(durationKey))
                assertEquals(
                    listOf(ForYouVerdict("b", shared.id, ForYouVerdictKind.SAVED, 40L, "https://example.com/shared.jpg")),
                    RoomForYouVerdictRepository(database).verdicts("b"),
                )
                assertEquals(
                    listOf(CodexAutomaticTag(SourceKey.PIXIV, "cloud"), CodexAutomaticTag(SourceKey.PIXIV, "sky")),
                    collections.observeCodex("saved").first()?.automaticTags,
                )

                collections.renameCodex("saved", "After upgrade")
                collections.setAutomaticTag("saved", CodexAutomaticTag(SourceKey.PIXIV, "blue", groupIndex = 1), true)
                recents.recordWatchedPost(shared, ViewerStreamSource.SEARCH, "search:sky", RecentPostSection.WATCHED)
                recents.recordWatchedPost(shared, ViewerStreamSource.CODEX, null, RecentPostSection.CODEX)
                recents.recordWatchedMediaProgress(shared, ViewerStreamSource.SEARCH, "search:sky", RecentPostSection.WATCHED, 3)
                recents.recordSearch(query(), "new-search", RecentSearchKind.SOURCE, listOf(SourceKey.PIXIV))
                RoomMediaDurationRepository(database).put(durationKey, duration)
                RoomForYouVerdictRepository(database).record(ForYouVerdict("a", shared.id, ForYouVerdictKind.SKIPPED, 100L, null))
                RoomVisualSignatureRepository(database).putHashes(mapOf(shared.id to PICTURE_HASH))
                RoomSeriesRepository(database, clock = { 100L }).run {
                    store(Series(seriesId, "Title"), listOf(SeriesEntry("/c/2", "Ch.2"), SeriesEntry("/c/1", "Ch.1")))
                    setFollowed(seriesId, true)
                    recordProgress(seriesId, "/c/1", position = 4, length = 9)
                    setPreferredGroup(seriesId, "Group")
                }
                RoomSeriesShelves(database).run { setMember(checkNotNull(create("Weekly")).id, seriesId, member = true) }
                assertEquals(30, database.openHelper.readableDatabase.version)
                database.openHelper.readableDatabase.query(
                    "SELECT name FROM sqlite_master WHERE type = 'index' AND name = 'index_series_followed'",
                ).use { assertTrue(it.moveToFirst()) }
                database.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { assertFalse(it.moveToFirst()) }
            }

            withDatabase(context, name) { database ->
                val collections = RoomCodexLikesRepository(database)
                val recents = RoomRecentsRepository(database)
                val saved = collections.observeCodex("saved").first()!!
                assertEquals("After upgrade", saved.name)
                assertEquals(
                    listOf(
                        CodexAutomaticTag(SourceKey.PIXIV, "cloud"), CodexAutomaticTag(SourceKey.PIXIV, "sky"),
                        CodexAutomaticTag(SourceKey.PIXIV, "blue", groupIndex = 1),
                    ),
                    saved.automaticTags,
                )
                assertEquals(shared, collections.getPost(shared.id))
                val memberships = recents.observeWatchedPosts().first().filter { it.post.id == shared.id }
                assertEquals(setOf(RecentPostSection.WATCHED, RecentPostSection.CODEX), memberships.map { it.section }.toSet())
                assertEquals(3, memberships.single { it.section == RecentPostSection.WATCHED }.maxViewedMediaNumber)
                assertEquals(1, memberships.single { it.section == RecentPostSection.CODEX }.maxViewedMediaNumber)
                assertEquals(query(), recents.observeSearches().first().single { it.queryHash == "new-search" }.query)
                assertEquals(duration, RoomMediaDurationRepository(database).get(durationKey))
                assertNull(RoomMediaDurationRepository(database).get(durationKey.copy(mediaFingerprint = "full-media-v2")))
                assertEquals(listOf(ForYouVerdictKind.SKIPPED), RoomForYouVerdictRepository(database).verdicts("a").map { it.kind })
                assertEquals(mapOf(shared.id to PICTURE_HASH, sitePost to PICTURE_HASH), RoomVisualSignatureRepository(database).observePictureHashes().first())
                val series = RoomSeriesRepository(database)
                assertEquals("/c/1" to true, series.series(seriesId)?.let { it.lastOpenedEntry to it.followed })
                assertEquals(4L to 9L, series.entries(seriesId).single { it.entry.address == "/c/1" }.let { it.position to it.length })
                assertEquals("Group" to null, series.series(seriesId)?.let { it.preferredGroup to it.attemptedAtEpochMs })
                assertEquals(listOf("Weekly"), RoomSeriesShelves(database).run { observeMembers().first().getValue(seriesId).map { id -> observeShelves().first().single { it.id == id }.name } })

                assertFalse(collections.toggleLikeAndSyncSystemCodex("a", "likes-a", "Likes A", shared, emptyList()).nowLiked)
                collections.deleteCodex("saved")
            }

            withDatabase(context, name) { database ->
                val collections = RoomCodexLikesRepository(database)
                assertNull(collections.observeCodex("saved").first())
                assertTrue(collections.observeCodexItems("saved").first().isEmpty())
                assertTrue(database.codexLikesDao().automaticTagsForCodex("saved").isEmpty())
                assertTrue(collections.observeLikes("a").first().isEmpty())
                assertTrue(collections.observeCodexItems("likes-a").first().isEmpty())
                assertEquals(shared.id, collections.observeLikes("b").first().single().postId)
                assertEquals(listOf(shared), collections.observeCodexPosts("likes-b", CodexSortMode.NEWEST_SAVED).first())
                assertEquals(shared, collections.getPost(shared.id))
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private suspend fun withDatabase(
        context: Context,
        name: String,
        block: suspend (TheoriaRoomDatabase) -> Unit,
    ) {
        val database = TheoriaRoomDatabase.create(context, name)
        try {
            block(database)
        } finally {
            database.close()
        }
    }

    private suspend fun assertSiteRowsKept(database: TheoriaRoomDatabase) {
        assertEquals(mapOf(sitePost to PICTURE_HASH), RoomVisualSignatureRepository(database).observePictureHashes().first())
        assertEquals("site", RoomCodexLikesRepository(database).getPost(sitePost)?.title)
        assertTrue(RoomRecentsRepository(database).observeSearches().first().any { it.queryHash == "site-search" })
    }

    private suspend fun assertSeriesKept(database: TheoriaRoomDatabase) {
        val series = RoomSeriesRepository(database)
        assertEquals("/c/2" to true, series.series(seriesId)?.let { it.lastOpenedEntry to it.followed })
        assertEquals(null to null, series.series(seriesId)?.let { it.preferredGroup to it.attemptedAtEpochMs })
        assertEquals(2L to 9L, series.entries(seriesId).single { it.entry.address == "/c/1" }.let { it.position to it.length })
    }

    private suspend fun assertLegacyRecents(recents: RoomRecentsRepository) {
        val watched = recents.observeWatchedPosts().first()
        assertEquals(listOf("other", "shared"), watched.map { it.post.id.sourcePostId })
        assertEquals(listOf(RecentPostSection.CODEX, RecentPostSection.WATCHED), watched.map { it.section })
        assertEquals(listOf(ViewerStreamSource.CODEX, ViewerStreamSource.SEARCH), watched.map { it.origin })
        assertEquals(listOf(31L, 30L), watched.map { it.viewedAtEpochMs })
        assertEquals(2, watched.last().maxViewedMediaNumber)
        val search = recents.observeSearches().first().single { it.queryHash == "old-search" }
        assertEquals(query(), search.query)
        assertEquals(RecentSearchKind.SOURCE, search.kind)
        assertEquals(listOf(SourceKey.PIXIV), search.sources)
    }

    private fun seed(database: SupportSQLiteDatabase) {
        listOf("saved" to "Saved", "likes-a" to "Likes A", "likes-b" to "Likes B").forEachIndexed { index, (id, name) ->
            database.execSQL("INSERT INTO codices(codex_id,name,created_at_epoch_ms,display_order) VALUES(?,?,1,?)", arrayOf<Any>(id, name, index))
        }
        for (id in listOf("shared", "other")) {
            database.execSQL("INSERT INTO posts(source,source_post_id,payload_json) VALUES('PIXIV',?,?)", arrayOf(id, payload(id)))
        }
        database.execSQL("INSERT INTO codex_items VALUES('saved','PIXIV','shared',10)")
        database.execSQL("INSERT INTO codex_items VALUES('saved','PIXIV','other',20)")
        for (profile in listOf("a", "b")) {
            database.execSQL("INSERT INTO codex_items VALUES(?,'PIXIV','shared',15)", arrayOf("likes-$profile"))
            database.execSQL("INSERT INTO liked_posts VALUES(?,'PIXIV','shared',15,'[\"sky\"]')", arrayOf(profile))
        }
        for ((index, id) in listOf("shared", "other").withIndex()) {
            val origin = if (index == 0) "SEARCH" else "CODEX"
            val section = if (index == 0) "WATCHED" else "CODEX"
            database.execSQL("INSERT INTO recent_watched(source,source_post_id,viewed_at_epoch_ms,sort_sequence,origin,origin_query_hash,section,max_viewed_media_number) " +
                "VALUES('PIXIV',?,${30 + index},${index + 1},?,'search:sky',?,2)", arrayOf(id, origin, section))
        }
        database.execSQL("INSERT INTO recent_searches VALUES('old-search',?,32,1)", arrayOf(LEGACY_QUERY))
        database.execSQL("INSERT INTO posts(source,source_post_id,payload_json) VALUES(?,'site',?)", arrayOf(SITE, payload("site", SITE)))
        database.execSQL("INSERT INTO recent_searches VALUES('site-search',?,33,4)", arrayOf(LEGACY_QUERY.replace("PIXIV", SITE)))
        database.execSQL("INSERT INTO post_visual_signatures(source,source_post_id,phash,indexed_at_epoch_ms) VALUES(?,'site',$PICTURE_HASH,1)", arrayOf(SITE))
        database.execSQL(
            "INSERT INTO series(source,address,title,genres,language,followed,last_opened_entry,download_new,chapters_share_first_page," +
                "followed_at_epoch_ms,checked_at_epoch_ms,memo) VALUES(?,'/title/1','Title','[]','en',1,'/c/2',0,0,5,50,'{}')",
            arrayOf(SITE),
        )
        database.execSQL("INSERT INTO media_durations VALUES('PIXIV','shared','full-media-v1','KNOWN',9000,'EXTRACTOR',NULL,NULL,41)")
        database.execSQL("INSERT INTO for_you_verdicts VALUES('b','PIXIV','shared','SAVED',40,'https://example.com/shared.jpg')")
        for ((order, address) in listOf("/c/2", "/c/1").withIndex()) {
            database.execSQL(
                "INSERT INTO series_entries(source,series_address,address,name,source_order,first_seen_at_epoch_ms,read,last_page,page_count," +
                    "page_offset,memo) VALUES(?,'/title/1',?,?,$order,10,0,2,9,100,'{}')",
                arrayOf(SITE, address, address),
            )
        }
        for (tag in listOf("sky", "cloud")) {
            database.execSQL("INSERT INTO codex_automatic_tags(codex_id,source,tag_key,tag_display,group_index) VALUES('saved','PIXIV',?,?,0)", arrayOf(tag, tag))
        }
    }

    private fun payload(id: String, source: String = "PIXIV") = """
        {"schemaVersion":1,"source":"$source","sourcePostId":"$id","previewUrl":"https://example.com/$id.jpg",
        "previewMime":"image/jpeg","previewProgressiveUrls":[],"previewIsAnimated":false,
        "fullUrl":"https://example.com/$id.png","fullMime":"image/png","fullProgressiveUrls":[],"fullIsAnimated":false,
        "width":800,"height":1200,"canonicalTags":["sky"],"rawTags":["sky"],"createdAtEpochMs":100,
        "media":[],"mediaCount":3,"title":"$id","taxonomy":[{"value":"sky","facet":"TAG"}],"creatorProfiles":[]}
    """.trimIndent()

    private fun post(id: String) = Post(
        id = PostId(SourceKey.PIXIV, id), preview = ImageRef("https://example.com/$id.jpg", null, "image/jpeg"),
        full = ImageRef("https://example.com/$id.png", null, "image/png"), pageUrl = null, width = 800, height = 1200,
        canonicalTags = listOf("sky"), rawTags = listOf("sky"), authorName = null, createdAtEpochMs = 100,
        mediaCount = 3, title = id,
    )

    private fun query() = Query(QueryMode.Source(SourceKey.PIXIV), includeTags = listOf("sky"),
        excludeTags = listOf("comic"), sort = SortMode.NEWEST, dateRange = null)

    private const val LEGACY_QUERY = """{"schemaVersion":1,"modeType":"source","modeSource":"PIXIV","includeTags":["sky"],"excludeTags":["comic"],"sort":"NEWEST"}"""
}
