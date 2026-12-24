package com.theoriacodex.data.android.room;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.room.ColumnInfo;
import androidx.room.Dao;
import androidx.room.Query;
import java.util.List;
import kotlinx.coroutines.flow.Flow;

@Dao
interface VisualSignatureDao {
    @Query("INSERT INTO post_visual_signatures (source, source_post_id, phash, phash_checked, indexed_at_epoch_ms) "
            + "SELECT :source, :sourcePostId, :phash, 1, :indexedAtEpochMs WHERE EXISTS "
            + "(SELECT 1 FROM posts WHERE source = :source AND source_post_id = :sourcePostId) "
            + "ON CONFLICT(source, source_post_id) DO UPDATE SET phash = excluded.phash, phash_checked = 1, "
            + "preview_failed_at_epoch_ms = NULL")
    void put(String source, String sourcePostId, Long phash, long indexedAtEpochMs);

    @Query("INSERT INTO post_visual_signatures (source, source_post_id, phash, phash_checked, indexed_at_epoch_ms, "
            + "preview_failed_at_epoch_ms) SELECT :source, :sourcePostId, NULL, 0, :failedAtEpochMs, :failedAtEpochMs WHERE EXISTS "
            + "(SELECT 1 FROM posts WHERE source = :source AND source_post_id = :sourcePostId) "
            + "ON CONFLICT(source, source_post_id) DO UPDATE SET preview_failed_at_epoch_ms = excluded.preview_failed_at_epoch_ms")
    void failPreview(String source, String sourcePostId, long failedAtEpochMs);

    @Query("INSERT INTO post_visual_signatures (source, source_post_id, phash, phash_checked, indexed_at_epoch_ms, "
            + "model_id, embedding, predicted_tags, frame_state, frame_attempts) "
            + "SELECT :source, :sourcePostId, NULL, 0, :indexedAtEpochMs, :modelId, :embedding, :predictedTags, :frameState, 0 "
            + "WHERE EXISTS (SELECT 1 FROM posts WHERE source = :source AND source_post_id = :sourcePostId) "
            + "ON CONFLICT(source, source_post_id) DO UPDATE SET model_id = excluded.model_id, "
            + "embedding = excluded.embedding, predicted_tags = excluded.predicted_tags, "
            + "frame_state = excluded.frame_state, frame_attempts = 0")
    void putVision(String source, String sourcePostId, long indexedAtEpochMs, String modelId,
            @Nullable byte[] embedding, @Nullable String predictedTags, int frameState);

    @Query("UPDATE post_visual_signatures SET frame_state = :frameState "
            + "WHERE source = :source AND source_post_id = :sourcePostId AND model_id = :modelId")
    void setFrameState(String source, String sourcePostId, String modelId, int frameState);

    @Query("UPDATE post_visual_signatures SET frame_attempts = frame_attempts + :attempts "
            + "WHERE source = :source AND source_post_id = :sourcePostId AND model_id = :modelId")
    void addFrameAttempts(String source, String sourcePostId, String modelId, int attempts);

    @Query("SELECT EXISTS (SELECT 1 FROM post_visual_signatures "
            + "WHERE source = :source AND source_post_id = :sourcePostId AND phash_checked = 1)")
    boolean hashChecked(String source, String sourcePostId);

    @Query("SELECT source, source_post_id, phash FROM post_visual_signatures WHERE phash IS NOT NULL")
    Flow<List<HashRow>> observeHashed();

    @Query("SELECT source, source_post_id, predicted_tags FROM post_visual_signatures "
            + "WHERE model_id = :modelId AND predicted_tags IS NOT NULL")
    List<PredictedTagsRow> predictedTags(String modelId);

    @Query("SELECT source, source_post_id FROM post_visual_signatures WHERE model_id = :modelId AND predicted_tags IS NOT NULL")
    List<KeyRow> predictedTagKeys(String modelId);

    @Query("SELECT posts.* FROM posts WHERE NOT EXISTS (SELECT 1 FROM post_visual_signatures AS signature "
            + "WHERE signature.source = posts.source AND signature.source_post_id = posts.source_post_id "
            + "AND (signature.phash_checked = 1 OR signature.preview_failed_at_epoch_ms > :failedSinceEpochMs)) "
            + "AND (EXISTS (SELECT 1 FROM codex_items WHERE codex_items.source = posts.source "
            + "AND codex_items.source_post_id = posts.source_post_id) "
            + "OR EXISTS (SELECT 1 FROM liked_posts WHERE liked_posts.source = posts.source "
            + "AND liked_posts.source_post_id = posts.source_post_id)) "
            + "ORDER BY posts.rowid DESC LIMIT :limit OFFSET :skip")
    List<PostEntity> libraryPostsWithoutSignature(int limit, int skip, long failedSinceEpochMs);

    @Query("SELECT posts.* FROM posts WHERE NOT EXISTS (SELECT 1 FROM post_visual_signatures AS signature "
            + "WHERE signature.source = posts.source AND signature.source_post_id = posts.source_post_id "
            + "AND (signature.model_id = :modelId OR signature.preview_failed_at_epoch_ms > :failedSinceEpochMs)) "
            + "AND (EXISTS (SELECT 1 FROM codex_items WHERE codex_items.source = posts.source "
            + "AND codex_items.source_post_id = posts.source_post_id) "
            + "OR EXISTS (SELECT 1 FROM liked_posts WHERE liked_posts.source = posts.source "
            + "AND liked_posts.source_post_id = posts.source_post_id)) "
            + "ORDER BY posts.rowid DESC LIMIT :limit OFFSET :skip")
    List<PostEntity> libraryPostsWithoutVision(String modelId, int limit, int skip, long failedSinceEpochMs);

    @Query("SELECT posts.* FROM posts JOIN post_visual_signatures AS signature "
            + "ON signature.source = posts.source AND signature.source_post_id = posts.source_post_id "
            + "WHERE signature.model_id = :modelId AND signature.frame_state = 1 AND signature.frame_attempts < :maxAttempts "
            + "AND (EXISTS (SELECT 1 FROM codex_items WHERE codex_items.source = posts.source "
            + "AND codex_items.source_post_id = posts.source_post_id) "
            + "OR EXISTS (SELECT 1 FROM liked_posts WHERE liked_posts.source = posts.source "
            + "AND liked_posts.source_post_id = posts.source_post_id)) "
            + "ORDER BY posts.rowid DESC LIMIT :limit OFFSET :skip")
    List<PostEntity> libraryPostsAwaitingFrames(String modelId, int maxAttempts, int limit, int skip);

    @Query("SELECT COUNT(*) AS tagged, "
            + "COALESCE(SUM(signature.frame_state = 1 AND signature.frame_attempts < :maxAttempts), 0) AS awaitingFrames, "
            + "(SELECT COUNT(*) FROM posts WHERE EXISTS (SELECT 1 FROM codex_items WHERE codex_items.source = posts.source "
            + "AND codex_items.source_post_id = posts.source_post_id) "
            + "OR EXISTS (SELECT 1 FROM liked_posts WHERE liked_posts.source = posts.source "
            + "AND liked_posts.source_post_id = posts.source_post_id)) AS total "
            + "FROM post_visual_signatures AS signature WHERE signature.model_id = :modelId "
            + "AND (EXISTS (SELECT 1 FROM codex_items WHERE codex_items.source = signature.source "
            + "AND codex_items.source_post_id = signature.source_post_id) "
            + "OR EXISTS (SELECT 1 FROM liked_posts WHERE liked_posts.source = signature.source "
            + "AND liked_posts.source_post_id = signature.source_post_id))")
    Flow<ProgressRow> observeVisionProgress(String modelId, int maxAttempts);

    @Query("SELECT COUNT(*) FROM posts WHERE EXISTS (SELECT 1 FROM codex_items WHERE codex_items.source = posts.source "
            + "AND codex_items.source_post_id = posts.source_post_id) "
            + "OR EXISTS (SELECT 1 FROM liked_posts WHERE liked_posts.source = posts.source "
            + "AND liked_posts.source_post_id = posts.source_post_id)")
    int libraryTotal();

    @Query("SELECT MIN(signature.preview_failed_at_epoch_ms) FROM post_visual_signatures AS signature "
            + "WHERE signature.preview_failed_at_epoch_ms > :failedSinceEpochMs "
            + "AND (EXISTS (SELECT 1 FROM codex_items WHERE codex_items.source = signature.source "
            + "AND codex_items.source_post_id = signature.source_post_id) "
            + "OR EXISTS (SELECT 1 FROM liked_posts WHERE liked_posts.source = signature.source "
            + "AND liked_posts.source_post_id = signature.source_post_id))")
    @Nullable Long earliestRestingPreviewFailure(long failedSinceEpochMs);

    @Query("UPDATE post_visual_signatures SET model_id = NULL, embedding = NULL, predicted_tags = NULL, frame_state = 0, "
            + "frame_attempts = 0 WHERE model_id IS NOT NULL OR frame_state != 0 OR frame_attempts != 0")
    void clearVision();

    @Query("DELETE FROM post_visual_signatures WHERE phash_checked = 0 AND preview_failed_at_epoch_ms IS NULL")
    void deleteUnhashedRows();

    @Query("SELECT signature.rowid AS row_id, signature.source, signature.source_post_id, signature.phash, "
            + "CASE WHEN signature.model_id = :modelId THEN signature.embedding END AS embedding "
            + "FROM post_visual_signatures AS signature WHERE signature.rowid > :afterRowId "
            + "AND (signature.phash IS NOT NULL OR (signature.model_id = :modelId AND signature.embedding IS NOT NULL)) "
            + "AND (EXISTS (SELECT 1 FROM codex_items WHERE codex_items.source = signature.source "
            + "AND codex_items.source_post_id = signature.source_post_id AND +codex_items.codex_id IN (:codexIds)) "
            + "OR EXISTS (SELECT 1 FROM liked_posts WHERE liked_posts.profile_id = :profileId "
            + "AND liked_posts.source = signature.source AND liked_posts.source_post_id = signature.source_post_id)) "
            + "ORDER BY signature.rowid LIMIT :limit")
    List<SignatureRow> librarySignatures(String profileId, List<String> codexIds, @Nullable String modelId, long afterRowId, int limit);

    @Query("SELECT codex_items.rowid AS row_id, codex_items.codex_id, signature.source, signature.source_post_id, signature.phash, "
            + "CASE WHEN signature.model_id = :modelId THEN signature.embedding END AS embedding "
            + "FROM codex_items JOIN post_visual_signatures AS signature ON signature.source = codex_items.source "
            + "AND signature.source_post_id = codex_items.source_post_id "
            + "WHERE +codex_items.codex_id IN (:codexIds) AND codex_items.rowid > :afterRowId "
            + "AND (signature.phash IS NOT NULL OR (signature.model_id = :modelId AND signature.embedding IS NOT NULL)) "
            + "ORDER BY codex_items.rowid LIMIT :limit")
    List<CodexSignatureRow> codexSignatures(List<String> codexIds, @Nullable String modelId, long afterRowId, int limit);

    @Query("SELECT phash, COALESCE(model_id = :modelId, 0) AS analysed, CASE WHEN model_id = :modelId THEN embedding END AS embedding "
            + "FROM post_visual_signatures WHERE source = :source AND source_post_id = :sourcePostId")
    StoredSignatureRow signature(String source, String sourcePostId, String modelId);

    final class HashRow {
        @NonNull public final String source;
        @NonNull @ColumnInfo(name = "source_post_id") public final String sourcePostId;
        public final long phash;

        public HashRow(@NonNull String source, @NonNull String sourcePostId, long phash) {
            this.source = source;
            this.sourcePostId = sourcePostId;
            this.phash = phash;
        }
    }

    final class SignatureRow {
        @ColumnInfo(name = "row_id") public final long rowId;
        @NonNull public final String source;
        @NonNull @ColumnInfo(name = "source_post_id") public final String sourcePostId;
        @Nullable public final Long phash;
        @Nullable public final byte[] embedding;

        public SignatureRow(long rowId, @NonNull String source, @NonNull String sourcePostId, @Nullable Long phash,
                @Nullable byte[] embedding) {
            this.rowId = rowId;
            this.source = source;
            this.sourcePostId = sourcePostId;
            this.phash = phash;
            this.embedding = embedding;
        }
    }

    final class CodexSignatureRow {
        @ColumnInfo(name = "row_id") public final long rowId;
        @NonNull @ColumnInfo(name = "codex_id") public final String codexId;
        @NonNull public final String source;
        @NonNull @ColumnInfo(name = "source_post_id") public final String sourcePostId;
        @Nullable public final Long phash;
        @Nullable public final byte[] embedding;

        public CodexSignatureRow(long rowId, @NonNull String codexId, @NonNull String source, @NonNull String sourcePostId,
                @Nullable Long phash, @Nullable byte[] embedding) {
            this.rowId = rowId;
            this.codexId = codexId;
            this.source = source;
            this.sourcePostId = sourcePostId;
            this.phash = phash;
            this.embedding = embedding;
        }
    }

    final class StoredSignatureRow {
        @Nullable public final Long phash;
        public final boolean analysed;
        @Nullable public final byte[] embedding;

        public StoredSignatureRow(@Nullable Long phash, boolean analysed, @Nullable byte[] embedding) {
            this.phash = phash;
            this.analysed = analysed;
            this.embedding = embedding;
        }
    }

    final class KeyRow {
        @NonNull public final String source;
        @NonNull @ColumnInfo(name = "source_post_id") public final String sourcePostId;

        public KeyRow(@NonNull String source, @NonNull String sourcePostId) {
            this.source = source;
            this.sourcePostId = sourcePostId;
        }
    }

    final class PredictedTagsRow {
        @NonNull public final String source;
        @NonNull @ColumnInfo(name = "source_post_id") public final String sourcePostId;
        @NonNull @ColumnInfo(name = "predicted_tags") public final String predictedTags;

        public PredictedTagsRow(
                @NonNull String source,
                @NonNull String sourcePostId,
                @NonNull String predictedTags
        ) {
            this.source = source;
            this.sourcePostId = sourcePostId;
            this.predictedTags = predictedTags;
        }
    }

    final class ProgressRow {
        public final int tagged;
        public final int awaitingFrames;
        public final int total;

        public ProgressRow(int tagged, int awaitingFrames, int total) {
            this.tagged = tagged;
            this.awaitingFrames = awaitingFrames;
            this.total = total;
        }
    }
}
