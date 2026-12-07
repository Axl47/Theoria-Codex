package com.theoriacodex.data.android.room;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.room.ColumnInfo;
import androidx.room.Dao;
import androidx.room.Query;
import java.util.List;
import kotlinx.coroutines.flow.Flow;

@Dao
interface DescriptionVectorDao {
    String PREVIEW_RESTING = "AND NOT EXISTS (SELECT 1 FROM post_visual_signatures AS signature WHERE signature.source = posts.source "
            + "AND signature.source_post_id = posts.source_post_id AND signature.preview_failed_at_epoch_ms > :failedSinceEpochMs) ";

    @Query("INSERT INTO post_description_vectors (source, source_post_id, model_id, embedding, indexed_at_epoch_ms) "
            + "SELECT :source, :sourcePostId, :modelId, :embedding, :indexedAtEpochMs WHERE EXISTS "
            + "(SELECT 1 FROM posts WHERE source = :source AND source_post_id = :sourcePostId) "
            + "ON CONFLICT(source, source_post_id, model_id) DO UPDATE SET embedding = excluded.embedding, "
            + "indexed_at_epoch_ms = excluded.indexed_at_epoch_ms")
    void put(String source, String sourcePostId, String modelId, @Nullable byte[] embedding, long indexedAtEpochMs);

    @Query("SELECT posts.* FROM posts WHERE NOT EXISTS (SELECT 1 FROM post_description_vectors AS vector "
            + "WHERE vector.source = posts.source AND vector.source_post_id = posts.source_post_id AND vector.model_id = :modelId) "
            + PREVIEW_RESTING
            + "AND (EXISTS (SELECT 1 FROM codex_items WHERE codex_items.source = posts.source "
            + "AND codex_items.source_post_id = posts.source_post_id) "
            + "OR EXISTS (SELECT 1 FROM liked_posts WHERE liked_posts.source = posts.source "
            + "AND liked_posts.source_post_id = posts.source_post_id)) "
            + "ORDER BY posts.rowid DESC LIMIT :limit OFFSET :skip")
    List<PostEntity> libraryPostsWithoutDescription(String modelId, int limit, int skip, long failedSinceEpochMs);

    @Query("SELECT vector.rowid AS row_id, vector.source, vector.source_post_id, vector.embedding "
            + "FROM post_description_vectors AS vector WHERE vector.model_id = :modelId AND vector.embedding IS NOT NULL "
            + "AND vector.rowid > :afterRowId "
            + "AND (EXISTS (SELECT 1 FROM codex_items WHERE codex_items.source = vector.source "
            + "AND codex_items.source_post_id = vector.source_post_id AND +codex_items.codex_id IN (:codexIds)) "
            + "OR EXISTS (SELECT 1 FROM liked_posts WHERE liked_posts.profile_id = :profileId "
            + "AND liked_posts.source = vector.source AND liked_posts.source_post_id = vector.source_post_id)) "
            + "ORDER BY vector.rowid LIMIT :limit")
    List<VectorRow> descriptions(String profileId, List<String> codexIds, String modelId, long afterRowId, int limit);

    @Query("SELECT COUNT(*) FROM posts WHERE NOT EXISTS (SELECT 1 FROM post_description_vectors AS vector "
            + "WHERE vector.source = posts.source AND vector.source_post_id = posts.source_post_id AND vector.model_id = :modelId) "
            + PREVIEW_RESTING
            + "AND (EXISTS (SELECT 1 FROM codex_items WHERE codex_items.source = posts.source "
            + "AND codex_items.source_post_id = posts.source_post_id AND +codex_items.codex_id IN (:codexIds)) "
            + "OR EXISTS (SELECT 1 FROM liked_posts WHERE liked_posts.profile_id = :profileId "
            + "AND liked_posts.source = posts.source AND liked_posts.source_post_id = posts.source_post_id))")
    int undescribed(String profileId, List<String> codexIds, String modelId, long failedSinceEpochMs);

    @Query("SELECT COALESCE(SUM(vector.embedding IS NOT NULL), 0) AS searchable, "
            + "COALESCE(SUM(vector.embedding IS NULL), 0) AS unanalysable, "
            + "(SELECT COUNT(*) FROM posts WHERE EXISTS (SELECT 1 FROM codex_items WHERE codex_items.source = posts.source "
            + "AND codex_items.source_post_id = posts.source_post_id) "
            + "OR EXISTS (SELECT 1 FROM liked_posts WHERE liked_posts.source = posts.source "
            + "AND liked_posts.source_post_id = posts.source_post_id)) AS total "
            + "FROM post_description_vectors AS vector WHERE vector.model_id = :modelId "
            + "AND (EXISTS (SELECT 1 FROM codex_items WHERE codex_items.source = vector.source "
            + "AND codex_items.source_post_id = vector.source_post_id) "
            + "OR EXISTS (SELECT 1 FROM liked_posts WHERE liked_posts.source = vector.source "
            + "AND liked_posts.source_post_id = vector.source_post_id))")
    Flow<ProgressRow> observeProgress(String modelId);

    @Query("DELETE FROM post_description_vectors WHERE :keepModelId IS NULL OR model_id != :keepModelId")
    void clear(@Nullable String keepModelId);

    final class VectorRow {
        @ColumnInfo(name = "row_id") public final long rowId;
        @NonNull public final String source;
        @NonNull @ColumnInfo(name = "source_post_id") public final String sourcePostId;
        @NonNull public final byte[] embedding;

        public VectorRow(long rowId, @NonNull String source, @NonNull String sourcePostId, @NonNull byte[] embedding) {
            this.rowId = rowId;
            this.source = source;
            this.sourcePostId = sourcePostId;
            this.embedding = embedding;
        }
    }

    final class ProgressRow {
        public final int searchable;
        public final int unanalysable;
        public final int total;

        public ProgressRow(int searchable, int unanalysable, int total) {
            this.searchable = searchable;
            this.unanalysable = unanalysable;
            this.total = total;
        }
    }
}
