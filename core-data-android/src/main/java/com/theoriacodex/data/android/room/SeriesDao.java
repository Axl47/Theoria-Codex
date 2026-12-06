package com.theoriacodex.data.android.room;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Upsert;
import java.util.List;
import kotlinx.coroutines.flow.Flow;

@Dao
public interface SeriesDao {
    String ENTRY_HAS_PROGRESS = "(series_entries.read = 1 OR series_entries.last_page > 0)";

    String COPIES = "COUNT(*) > 1 AND COUNT(NULLIF(TRIM(e.translator_group), '')) = COUNT(*) "
            + "AND COUNT(DISTINCT TRIM(e.translator_group)) = COUNT(*)";

    String CHAPTERS_OF_SERIES = "FROM series_entries e WHERE e.source = series.source AND e.series_address = series.address "
            + "AND e.source_order >= 0 GROUP BY COALESCE(e.number, e.address)";

    @Query("SELECT series.*, (SELECT COUNT(*) FROM series_entries WHERE series_entries.source = series.source "
            + "AND series_entries.series_address = series.address AND series_entries.read = 0 "
            + "AND series_entries.source_order >= 0) AS unread_count, "
            + "(SELECT COUNT(*) FROM series_entries WHERE series_entries.source = series.source "
            + "AND series_entries.series_address = series.address AND series_entries.source_order >= 0) AS entry_count, "
            + "(SELECT MAX(COALESCE(uploaded_at_epoch_ms, first_seen_at_epoch_ms)) FROM series_entries "
            + "WHERE series_entries.source = series.source AND series_entries.series_address = series.address "
            + "AND series_entries.source_order >= 0) AS last_updated_at_epoch_ms, "
            + "(SELECT MAX(last_read_at_epoch_ms) FROM series_entries "
            + "WHERE series_entries.source = series.source AND series_entries.series_address = series.address) "
            + "AS last_read_at_epoch_ms, "
            + "(series.last_opened_entry IS NOT NULL OR EXISTS (SELECT 1 FROM series_entries "
            + "WHERE series_entries.source = series.source AND series_entries.series_address = series.address "
            + "AND " + ENTRY_HAS_PROGRESS + ")) AS started, "
            + "(SELECT COALESCE(SUM(chapter), 0) FROM (SELECT CASE WHEN " + COPIES + " THEN MAX(e.read) = 0 "
            + "ELSE SUM(e.read = 0) END AS chapter " + CHAPTERS_OF_SERIES + ")) AS unread_chapters, "
            + "(SELECT COALESCE(SUM(chapter), 0) FROM (SELECT CASE WHEN " + COPIES + " THEN 1 "
            + "ELSE COUNT(*) END AS chapter " + CHAPTERS_OF_SERIES + ")) AS listed_chapters "
            + "FROM series WHERE followed = 1")
    Flow<List<FollowedSeriesRow>> observeFollowed();

    @Query("SELECT EXISTS (SELECT 1 FROM series WHERE followed = 1)")
    Flow<Boolean> observeHasFollowed();

    @Query("SELECT source, address FROM series WHERE followed = 1")
    Flow<List<FollowedKeyRow>> observeFollowedKeys();

    @Query("SELECT series.source AS source, series.address AS address, series.title AS title, "
            + "series_entries.first_seen_at_epoch_ms AS first_seen_at_epoch_ms, series_entries.read AS is_read, "
            + "series_entries.source_order AS source_order, series_entries.address AS entry_address, "
            + "series_entries.number AS number, series_entries.translator_group AS translator_group "
            + "FROM series LEFT JOIN series_entries ON series_entries.source = series.source "
            + "AND series_entries.series_address = series.address "
            + "WHERE series.followed = 1")
    Flow<List<SeriesArrivalRow>> observeArrivals();

    int RESUMABLE_CANDIDATES = 20;

    String RESUMABLE_SERIES = "SELECT series.source AS source, series.address AS address FROM series WHERE EXISTS "
            + "(SELECT 1 FROM series_entries WHERE series_entries.source = series.source "
            + "AND series_entries.series_address = series.address AND series_entries.source_order >= 0 "
            + "AND series_entries.last_read_at_epoch_ms IS NOT NULL) "
            + "AND EXISTS (SELECT 1 FROM series_entries WHERE series_entries.source = series.source "
            + "AND series_entries.series_address = series.address AND series_entries.read = 0 AND series_entries.source_order >= 0) "
            + "ORDER BY (SELECT MAX(last_read_at_epoch_ms) FROM series_entries WHERE series_entries.source = series.source "
            + "AND series_entries.series_address = series.address AND series_entries.source_order >= 0) DESC, "
            + "series.source ASC, series.address ASC LIMIT " + RESUMABLE_CANDIDATES;

    @Query("SELECT series.* FROM (" + RESUMABLE_SERIES + ") AS candidate JOIN series "
            + "ON series.source = candidate.source AND series.address = candidate.address")
    Flow<List<SeriesEntity>> observeResumable();

    @Query("SELECT series_entries.*, (SELECT last_opened_entry FROM series WHERE series.source = series_entries.source "
            + "AND series.address = series_entries.series_address) AS opened_entry FROM series_entries "
            + "WHERE source_order >= 0 AND (source, series_address) IN (" + RESUMABLE_SERIES + ") ORDER BY source_order ASC")
    Flow<List<ResumableEntryRow>> observeResumableEntries();

    @Query("SELECT MAX(last_read_at_epoch_ms) FROM series_entries")
    Flow<Long> observeLastReadAt();

    @Query("SELECT * FROM series WHERE source = :source AND address = :address LIMIT 1")
    Flow<SeriesEntity> observeSeries(String source, String address);

    @Query("SELECT * FROM series WHERE source = :source AND address = :address LIMIT 1")
    SeriesEntity series(String source, String address);

    @Query("SELECT * FROM series_entries WHERE source = :source AND series_address = :seriesAddress AND source_order >= 0 "
            + "ORDER BY source_order ASC")
    Flow<List<SeriesEntryEntity>> observeEntries(String source, String seriesAddress);

    @Query("SELECT * FROM series_entries WHERE source = :source AND series_address = :seriesAddress AND source_order >= 0 "
            + "ORDER BY source_order ASC")
    List<SeriesEntryEntity> entries(String source, String seriesAddress);

    @Query("SELECT * FROM series_entries WHERE source = :source AND series_address = :seriesAddress")
    List<SeriesEntryEntity> allEntries(String source, String seriesAddress);

    @Query("SELECT * FROM series_entries WHERE source = :source AND series_address = :seriesAddress AND address = :address LIMIT 1")
    SeriesEntryEntity entry(String source, String seriesAddress, String address);

    @Query("SELECT * FROM series_entries WHERE source = :source AND series_address = :seriesAddress AND address = :address "
            + "AND source_order >= 0 LIMIT 1")
    SeriesEntryEntity listedEntry(String source, String seriesAddress, String address);

    @Query("SELECT * FROM series WHERE followed = 1 OR reading_mode IS NOT NULL OR last_opened_entry IS NOT NULL "
            + "OR preferred_group IS NOT NULL OR page_layout IS NOT NULL "
            + "OR EXISTS (SELECT 1 FROM series_shelf_members WHERE series_shelf_members.source = series.source "
            + "AND series_shelf_members.address = series.address) "
            + "OR EXISTS (SELECT 1 FROM series_entries WHERE series_entries.source = series.source "
            + "AND series_entries.series_address = series.address AND " + ENTRY_HAS_PROGRESS + ") "
            + "ORDER BY source ASC, address ASC")
    List<SeriesEntity> keptSeries();

    String READ_IN_RANGE = "series_entries.read = 1 AND series_entries.last_read_at_epoch_ms >= :startEpochMs "
            + "AND series_entries.last_read_at_epoch_ms < :endEpochMs";

    @Query("SELECT * FROM series_entries WHERE " + READ_IN_RANGE + " "
            + "ORDER BY source ASC, series_address ASC, last_read_at_epoch_ms ASC, address ASC")
    List<SeriesEntryEntity> entriesReadInRange(long startEpochMs, long endEpochMs);

    @Query("SELECT * FROM series WHERE EXISTS (SELECT 1 FROM series_entries "
            + "WHERE series_entries.source = series.source AND series_entries.series_address = series.address "
            + "AND " + READ_IN_RANGE + ") ORDER BY source ASC, address ASC")
    List<SeriesEntity> seriesReadInRange(long startEpochMs, long endEpochMs);

    @Query("SELECT DISTINCT last_read_at_epoch_ms FROM series_entries WHERE read = 1 AND last_read_at_epoch_ms IS NOT NULL "
            + "ORDER BY last_read_at_epoch_ms ASC")
    Flow<List<Long>> observeReadActivityTimestamps();

    @Insert(onConflict = OnConflictStrategy.IGNORE) long insertSeries(SeriesEntity entity);

    @Insert(onConflict = OnConflictStrategy.IGNORE) void insertEntries(List<SeriesEntryEntity> entities);

    @Query("UPDATE series SET followed = followed OR :followed, reading_mode = COALESCE(reading_mode, :readingMode), "
            + "last_opened_entry = COALESCE(last_opened_entry, :lastOpenedEntry), download_new = download_new OR :downloadNew, "
            + "followed_at_epoch_ms = CASE WHEN followed = 1 THEN COALESCE(followed_at_epoch_ms, :followedAt) "
            + "WHEN :followed THEN :followedAt ELSE NULL END, memo = COALESCE(memo, :memo), "
            + "preferred_group = COALESCE(preferred_group, :preferredGroup), page_layout = COALESCE(page_layout, :pageLayout) "
            + "WHERE source = :source AND address = :address")
    void mergeRestoredSeries(
            String source, String address, boolean followed, String readingMode, String lastOpenedEntry, boolean downloadNew,
            Long followedAt, String memo, String preferredGroup, String pageLayout);

    @Query("UPDATE series_entries SET read = read OR :read, last_page = MAX(last_page, :lastPage), "
            + "page_count = CASE WHEN :lastPage > last_page "
            + "THEN COALESCE(:pageCount, CASE WHEN page_count >= :lastPage THEN page_count END) "
            + "ELSE COALESCE(page_count, CASE WHEN :pageCount >= last_page THEN :pageCount END) END, "
            + "last_read_at_epoch_ms = MAX(COALESCE(last_read_at_epoch_ms, :lastReadAt), COALESCE(:lastReadAt, last_read_at_epoch_ms)), "
            + "page_offset = CASE WHEN :lastPage > last_page THEN :pageOffset "
            + "WHEN :lastPage = last_page THEN MAX(COALESCE(page_offset, :pageOffset), COALESCE(:pageOffset, page_offset)) ELSE page_offset END, "
            + "memo = COALESCE(memo, :memo) "
            + "WHERE source = :source AND series_address = :seriesAddress AND address = :address")
    void mergeRestoredEntry(
            String source, String seriesAddress, String address, boolean read, long lastPage, Long pageCount, Long lastReadAt,
            String memo, Float pageOffset);

    @Query("DELETE FROM series WHERE source = :source AND address = :address")
    void deleteSeries(String source, String address);

    @Query("UPDATE series_entries SET read = 1 WHERE source = :source AND series_address = :seriesAddress AND source_order >= 0")
    void markAllRead(String source, String seriesAddress);

    @Query("UPDATE series_entries SET read = 0, last_page = 0, page_offset = NULL WHERE source = :source AND series_address = :seriesAddress AND source_order >= 0")
    void markAllUnread(String source, String seriesAddress);

    @Query("UPDATE series SET last_opened_entry = NULL WHERE source = :source AND address = :address")
    void clearLastOpenedEntry(String source, String address);

    @Upsert void upsertSeries(SeriesEntity entity);

    @Insert(onConflict = OnConflictStrategy.REPLACE) void upsertEntries(List<SeriesEntryEntity> entities);
}
