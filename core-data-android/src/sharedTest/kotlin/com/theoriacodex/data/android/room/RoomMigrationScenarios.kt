package com.theoriacodex.data.android.room

import android.database.Cursor
import androidx.room.migration.Migration
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

private typealias Row = Map<String, Any?>

object RoomMigrationScenarios {
    private const val SITE = "custom_mihon_example_org"

    val steps: Map<Int, (MigrationTestHelper) -> Unit> = mapOf(
        25 to ::groupsAndLayoutsArriveEmpty,
        26 to ::seasonsArriveEmpty,
        27 to ::smartRulesArriveEmpty,
        28 to ::descriptionVectorsArriveEmpty,
        29 to ::attemptTimesArriveEmpty,
    )

    fun groupsAndLayoutsArriveEmpty(helper: MigrationTestHelper) = step(helper, 25, SERIES_TABLES, { seedSeries() }) { table, row ->
        if (table == "series") row + ("preferred_group" to null) + ("page_layout" to null) else row
    }

    fun seasonsArriveEmpty(helper: MigrationTestHelper) = step(helper, 26, SERIES_TABLES, { seedSeries() }) { table, row ->
        if (table == "series_entries") row + ("season" to null) else row
    }

    fun smartRulesArriveEmpty(helper: MigrationTestHelper) = step(helper, 27, listOf("codices"), {
        insert("codices", mapOf("codex_id" to "saved", "name" to "Saved", "created_at_epoch_ms" to 1L, "display_order" to 0))
        insert("codices", mapOf("codex_id" to "profile_codex_profile-b_cats", "name" to "Cats", "created_at_epoch_ms" to 2L, "display_order" to 1))
    }) { _, row -> row + ("smart_rule" to null) }

    fun descriptionVectorsArriveEmpty(helper: MigrationTestHelper) {
        val name = "migration-28.db"
        helper.createDatabase(name, 28).use {
            it.execSQL("INSERT INTO posts(source,source_post_id,payload_json) VALUES('PIXIV','1','{}')")
            it.execSQL("INSERT INTO post_visual_signatures(source,source_post_id,phash,indexed_at_epoch_ms) VALUES('PIXIV','1',94,1)")
        }
        helper.runMigrationsAndValidate(name, 29, true, migration(28)).use { database ->
            assertEquals(listOf("0"), database.strings("SELECT COUNT(*) FROM post_description_vectors"))
            assertEquals(listOf("94"), database.strings("SELECT phash FROM post_visual_signatures"))
            database.execSQL(
                "INSERT INTO post_description_vectors(source,source_post_id,model_id,embedding,indexed_at_epoch_ms) VALUES('PIXIV','1','a',NULL,1)",
            )
            database.execSQL(
                "INSERT INTO post_description_vectors(source,source_post_id,model_id,embedding,indexed_at_epoch_ms) VALUES('PIXIV','1','b',NULL,1)",
            )
            database.execSQL("PRAGMA foreign_keys=ON")
            database.execSQL("DELETE FROM posts WHERE source='PIXIV' AND source_post_id='1'")
            assertEquals(listOf("0"), database.strings("SELECT COUNT(*) FROM post_description_vectors"))
        }
    }

    fun attemptTimesArriveEmpty(helper: MigrationTestHelper) = step(helper, 29, SERIES_TABLES, { seedSeries() }) { table, row ->
        if (table == "series") row + ("attempted_at_epoch_ms" to null) else row
    }

    private fun step(
        helper: MigrationTestHelper,
        from: Int,
        tables: List<String>,
        seed: SupportSQLiteDatabase.() -> Unit,
        expected: (table: String, row: Row) -> Row,
    ) {
        val name = "migration-$from.db"
        val (before, columns) = helper.createDatabase(name, from).use { database ->
            database.seed()
            tables.associateWith { database.rows(it) } to tables.associateWith { database.columns(it) }
        }
        for (table in tables) assertTrue(table, before.getValue(table).isNotEmpty())
        val expectedRows = tables.associateWith { table -> before.getValue(table).map { expected(table, it) }.sortedBy(::key) }
        helper.runMigrationsAndValidate(name, from + 1, true, migration(from)).use { database ->
            assertFalse(
                "the scenario for version $from expects the seeded tables to come through unchanged",
                expectedRows == before && tables.all { database.columns(it) == columns.getValue(it) },
            )
            for (table in tables) assertEquals(table, expectedRows.getValue(table), database.rows(table))
        }
    }

    private fun migration(from: Int): Migration = TheoriaRoomDatabase.MIGRATIONS.single { it.startVersion == from }

    private val SERIES_TABLES = listOf("series", "series_entries")

    private fun SupportSQLiteDatabase.seedSeries() {
        insert("series", series("/followed", followed = 1, "VERTICAL", opened = "/followed/2", download = 1, share = 1, followedAt = 5, memo = """{"s":1}"""))
        insert("series", series("/unfollowed", followed = 0, "PAGED", opened = "/unfollowed/1", download = 1, share = 1, followedAt = null, memo = """{"s":2}"""))
        insert("series", series("/empty", followed = 1, null, opened = null, download = 0, share = 0, followedAt = 7, memo = null))
        insert("series_entries", entry("/followed", "/followed/1", order = 2, firstSeen = 30, read = 1, page = 9, pages = 9, readAt = 70, memo = """{"e":1}"""))
        insert("series_entries", entry("/followed", "/followed/2", order = 1, firstSeen = 20, read = 0, page = 4, pages = 9, readAt = 80, memo = null))
        insert("series_entries", entry("/followed", "/followed/3", order = 0, firstSeen = 40, read = 0, page = 0, pages = null, readAt = null, memo = null))
        insert("series_entries", entry("/followed", "/followed/old", order = -1, firstSeen = 10, read = 1, page = 3, pages = 3, readAt = 60, memo = null))
        insert("series_entries", entry("/unfollowed", "/unfollowed/1", order = 0, firstSeen = 15, read = 1, page = 5, pages = 5, readAt = 90, memo = """{"e":2}"""))
        insert("series_entries", entry("/unfollowed", "/unfollowed/2", order = 1, firstSeen = 25, read = 0, page = 2, pages = 8, readAt = null, memo = null))
        insert("series_entries", entry("/unfollowed", "/unfollowed/old", order = -1, firstSeen = 5, read = 0, page = 0, pages = null, readAt = null, memo = null))
    }

    private fun series(address: String, followed: Int, mode: String?, opened: String?, download: Int, share: Int, followedAt: Long?, memo: String?): Row = mapOf(
        "source" to SITE, "address" to address, "title" to address.drop(1), "cover_url" to "$address.jpg".takeIf { followed == 1 },
        "author" to "Author", "genres" to """["x"]""", "language" to "en", "followed" to followed, "reading_mode" to mode,
        "last_opened_entry" to opened, "checked_at_epoch_ms" to followedAt, "description" to "About", "status" to "ONGOING",
        "download_new" to download, "chapters_share_first_page" to share, "followed_at_epoch_ms" to followedAt, "memo" to memo,
    )

    private fun entry(series: String, address: String, order: Int, firstSeen: Long, read: Int, page: Int, pages: Int?, readAt: Long?, memo: String?): Row = mapOf(
        "source" to SITE, "series_address" to series, "address" to address, "name" to address.substringAfterLast('/'),
        "number" to order + 0.5, "translator_group" to "group".takeIf { read == 1 }, "uploaded_at_epoch_ms" to firstSeen * 2,
        "source_order" to order, "first_seen_at_epoch_ms" to firstSeen, "read" to read, "last_page" to page, "page_count" to pages,
        "last_read_at_epoch_ms" to readAt, "memo" to memo, "page_offset" to page.takeIf { it > 0 }?.times(100),
    )

    private fun SupportSQLiteDatabase.insert(table: String, row: Row) {
        execSQL(
            "INSERT INTO `$table` (${row.keys.joinToString { "`$it`" }}) VALUES (${row.keys.joinToString { "?" }})",
            row.values.toTypedArray(),
        )
    }

    private fun SupportSQLiteDatabase.columns(table: String): Set<String> =
        query("PRAGMA table_info(`$table`)").use { buildSet { while (it.moveToNext()) add(it.getString(1)) } }

    private fun SupportSQLiteDatabase.rows(table: String): List<Row> = query("SELECT * FROM `$table`").use { cursor ->
        buildList { while (cursor.moveToNext()) add((0 until cursor.columnCount).associate { cursor.getColumnName(it) to cursor.value(it) }) }
    }.sortedBy(::key)

    private fun Cursor.value(column: Int): Any? = when (getType(column)) {
        Cursor.FIELD_TYPE_NULL -> null
        Cursor.FIELD_TYPE_INTEGER -> getLong(column)
        Cursor.FIELD_TYPE_FLOAT -> getDouble(column)
        Cursor.FIELD_TYPE_BLOB -> getBlob(column).toList()
        else -> getString(column)
    }

    private fun key(row: Row): String = row.toSortedMap().toString()

    private fun SupportSQLiteDatabase.strings(sql: String): List<String> =
        query(sql).use { buildList { while (it.moveToNext()) add(it.getString(0)) } }
}
