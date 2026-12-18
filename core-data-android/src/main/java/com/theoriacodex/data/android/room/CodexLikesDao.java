package com.theoriacodex.data.android.room;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.room.ColumnInfo;
import androidx.room.Dao;
import androidx.room.Embedded;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import com.theoriacodex.data.repository.ProfileLibraryIds;
import java.util.List;
import kotlinx.coroutines.flow.Flow;

@Dao
public interface CodexLikesDao {
    @Query("SELECT * FROM codices ORDER BY display_order ASC, created_at_epoch_ms ASC, codex_id ASC")
    Flow<List<CodexEntity>> observeCodices();

    @Query("SELECT * FROM codices ORDER BY display_order ASC, created_at_epoch_ms ASC, codex_id ASC")
    List<CodexEntity> codices();

    @Query("SELECT * FROM codices WHERE codex_id = :codexId LIMIT 1")
    Flow<CodexEntity> observeCodex(String codexId);

    @Query("SELECT * FROM codices WHERE codex_id = :codexId LIMIT 1")
    CodexEntity codex(String codexId);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    long insertCodex(CodexEntity entity);

    @Query("UPDATE codices SET name = :name WHERE codex_id = :codexId")
    int updateCodexName(String codexId, String name);

    @Query("UPDATE codices SET smart_rule = :smartRule WHERE codex_id = :codexId AND smart_rule IS NOT :smartRule")
    int updateSmartRule(String codexId, String smartRule);

    @Query("UPDATE codices SET display_order = :displayOrder WHERE codex_id = :codexId")
    int updateCodexOrder(String codexId, int displayOrder);

    @Query("DELETE FROM codices WHERE codex_id = :codexId")
    int deleteCodex(String codexId);

    @Query("SELECT * FROM codex_automatic_tags ORDER BY codex_id ASC, source ASC, group_index ASC, tag_key ASC")
    Flow<List<CodexAutomaticTagEntity>> observeAutomaticTags();

    @Query("SELECT * FROM codex_automatic_tags WHERE codex_id = :codexId "
            + "ORDER BY source ASC, group_index ASC, tag_key ASC")
    List<CodexAutomaticTagEntity> automaticTagsForCodex(String codexId);

    @Query("SELECT * FROM codex_automatic_tags WHERE codex_id IN (:codexIds) "
            + "ORDER BY codex_id ASC, source ASC, group_index ASC, tag_key ASC")
    List<CodexAutomaticTagEntity> automaticTagsForCodices(List<String> codexIds);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertAutomaticTags(List<CodexAutomaticTagEntity> entities);

    @Query("DELETE FROM codex_automatic_tags WHERE codex_id = :codexId")
    int deleteAutomaticTags(String codexId);

    @Query("SELECT codex_id, source, source_post_id, saved_at_epoch_ms FROM codex_items "
            + "WHERE codex_id = :codexId "
            + "ORDER BY saved_at_epoch_ms DESC, source ASC, source_post_id ASC")
    Flow<List<CodexItemEntity>> observeCodexItems(String codexId);

    @Query("SELECT codex_id, source, source_post_id, saved_at_epoch_ms FROM codex_items "
            + "WHERE codex_id IN (:codexIds) "
            + "ORDER BY saved_at_epoch_ms ASC, codex_id ASC, source ASC, source_post_id ASC")
    List<CodexItemEntity> itemsForCodices(List<String> codexIds);

    @Query("SELECT posts.source, posts.source_post_id, posts.payload_json "
            + "FROM codex_items INNER JOIN posts "
            + "ON posts.source = codex_items.source "
            + "AND posts.source_post_id = codex_items.source_post_id "
            + "WHERE codex_items.codex_id = :codexId "
            + "ORDER BY codex_items.saved_at_epoch_ms DESC, posts.source ASC, posts.source_post_id ASC")
    Flow<List<PostEntity>> observeCodexPostsNewest(String codexId);

    @Query("SELECT posts.source, posts.source_post_id, posts.payload_json "
            + "FROM codex_items INNER JOIN posts "
            + "ON posts.source = codex_items.source "
            + "AND posts.source_post_id = codex_items.source_post_id "
            + "WHERE codex_items.codex_id = :codexId "
            + "ORDER BY codex_items.saved_at_epoch_ms ASC, posts.source ASC, posts.source_post_id ASC")
    Flow<List<PostEntity>> observeCodexPostsOldest(String codexId);

    @Query("SELECT posts.source, posts.source_post_id, posts.payload_json "
            + "FROM codex_items INNER JOIN posts "
            + "ON posts.source = codex_items.source "
            + "AND posts.source_post_id = codex_items.source_post_id "
            + "WHERE codex_items.codex_id = :codexId "
            + "ORDER BY posts.source ASC, codex_items.saved_at_epoch_ms DESC, posts.source_post_id ASC")
    Flow<List<PostEntity>> observeCodexPostsBySource(String codexId);

    @Query("SELECT posts.source, posts.source_post_id, posts.payload_json FROM posts "
            + "WHERE (posts.source, posts.source_post_id) IN "
            + "(SELECT source, source_post_id FROM codex_items WHERE codex_id IN (:codexIds)) "
            + "ORDER BY posts.source ASC, posts.source_post_id ASC")
    Flow<List<PostEntity>> observeLibraryPosts(List<String> codexIds);

    @Query("SELECT posts.source, posts.source_post_id, posts.payload_json, "
            + "saves.first_saved_at_epoch_ms, saves.last_saved_at_epoch_ms "
            + "FROM (SELECT source, source_post_id, MIN(saved_at) AS first_saved_at_epoch_ms, "
            + "MAX(saved_at) AS last_saved_at_epoch_ms FROM ("
            + "SELECT source, source_post_id, saved_at_epoch_ms AS saved_at FROM codex_items WHERE codex_id IN (:codexIds) "
            + "UNION ALL SELECT source, source_post_id, liked_at_epoch_ms AS saved_at FROM liked_posts WHERE profile_id = :profileId"
            + ") GROUP BY source, source_post_id) AS saves "
            + "INNER JOIN posts ON posts.source = saves.source AND posts.source_post_id = saves.source_post_id "
            + "ORDER BY posts.source ASC, posts.source_post_id ASC")
    List<LibraryRow> library(String profileId, List<String> codexIds);

    @Query("SELECT codex_id, source, source_post_id, saved_at_epoch_ms FROM codex_items "
            + "UNION ALL SELECT NULL AS codex_id, source, source_post_id, liked_at_epoch_ms AS saved_at_epoch_ms "
            + "FROM liked_posts WHERE profile_id = :profileId")
    List<MembershipRow> libraryMembership(String profileId);

    @Query("SELECT codices.codex_id, "
            + "(SELECT COUNT(*) FROM codex_items WHERE codex_id = codices.codex_id) AS item_count, "
            + "posts.source, posts.source_post_id, posts.payload_json "
            + "FROM codices LEFT JOIN codex_items AS cover ON cover.codex_id = codices.codex_id "
            + "AND (cover.source, cover.source_post_id) IN "
            + "(SELECT source, source_post_id FROM codex_items WHERE codex_id = codices.codex_id "
            + "ORDER BY saved_at_epoch_ms DESC, source ASC, source_post_id ASC LIMIT :coverLimit) "
            + "LEFT JOIN posts ON posts.source = cover.source AND posts.source_post_id = cover.source_post_id "
            + "WHERE codices.codex_id IN (:codexIds) "
            + "ORDER BY codices.display_order ASC, codices.created_at_epoch_ms ASC, codices.codex_id ASC, "
            + "cover.saved_at_epoch_ms DESC, cover.source ASC, cover.source_post_id ASC")
    Flow<List<CodexSummaryRow>> observeCodexSummaries(List<String> codexIds, int coverLimit);

    @Query("SELECT DISTINCT source, source_post_id FROM codex_items WHERE codex_id IN (:codexIds)")
    Flow<List<PostIdentityRow>> observeSavedPostIds(List<String> codexIds);

    @Query("SELECT source, source_post_id, MAX(saved_at_epoch_ms) AS saved_at_epoch_ms FROM codex_items "
            + "WHERE codex_id IN (:codexIds) GROUP BY source, source_post_id")
    Flow<List<SaveDateRow>> observeLibrarySaveDates(List<String> codexIds);

    @Query("SELECT * FROM codex_items WHERE codex_id = :codexId")
    List<CodexItemEntity> itemsForCodex(String codexId);

    @Query("SELECT target.* FROM codex_items AS target WHERE target.codex_id = :targetId "
            + "AND EXISTS (SELECT 1 FROM codex_items AS other WHERE other.codex_id IN (:comparisonIds) "
            + "AND other.source = target.source AND other.source_post_id = target.source_post_id)")
    List<CodexItemEntity> overlappingItems(String targetId, List<String> comparisonIds);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    long insertCodexItemRow(CodexItemEntity entity);

    default long insertCodexItem(CodexItemEntity entity) {
        return ProfileLibraryIds.INSTANCE.isSmartCodex(entity.getCodexId()) ? -1L : insertCodexItemRow(entity);
    }

    @Query("SELECT * FROM codex_items WHERE codex_id = :codexId AND source = :source "
            + "AND source_post_id = :sourcePostId LIMIT 1")
    CodexItemEntity codexItem(String codexId, String source, String sourcePostId);

    @Query("DELETE FROM codex_items WHERE codex_id = :codexId "
            + "AND source = :source AND source_post_id = :sourcePostId")
    int deleteCodexItem(String codexId, String source, String sourcePostId);

    @Query("SELECT * FROM codex_items ORDER BY codex_id ASC, source ASC, source_post_id ASC")
    List<CodexItemEntity> codexItems();

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    long insertPost(PostEntity entity);

    @Query("UPDATE posts SET payload_json = :payloadJson "
            + "WHERE source = :source AND source_post_id = :sourcePostId")
    int updatePostPayload(String source, String sourcePostId, String payloadJson);

    @Query("SELECT * FROM posts WHERE source = :source AND source_post_id = :sourcePostId LIMIT 1")
    PostEntity post(String source, String sourcePostId);

    @Query("SELECT * FROM posts WHERE source = :source AND source_post_id IN (:sourcePostIds)")
    List<PostEntity> postsFor(String source, List<String> sourcePostIds);

    @Query("SELECT * FROM posts ORDER BY source ASC, source_post_id ASC")
    List<PostEntity> posts();

    @Query("SELECT EXISTS(SELECT 1 FROM posts WHERE source = :source AND NOT (" + UNREFERENCED + "))")
    boolean hasPosts(String source);

    String UNREFERENCED = "NOT EXISTS (SELECT 1 FROM codex_items "
            + "WHERE codex_items.source = posts.source "
            + "AND codex_items.source_post_id = posts.source_post_id) "
            + "AND NOT EXISTS (SELECT 1 FROM liked_posts "
            + "WHERE liked_posts.source = posts.source "
            + "AND liked_posts.source_post_id = posts.source_post_id) "
            + "AND NOT EXISTS (SELECT 1 FROM recent_watched "
            + "WHERE recent_watched.source = posts.source "
            + "AND recent_watched.source_post_id = posts.source_post_id)";

    @Query("DELETE FROM posts WHERE source = :source AND source_post_id = :sourcePostId AND " + UNREFERENCED)
    int deleteOrphanPost(String source, String sourcePostId);

    @Query("SELECT source, source_post_id FROM posts WHERE " + UNREFERENCED)
    List<PostIdentityRow> unreferencedPosts();

    @Query("SELECT * FROM liked_posts WHERE profile_id = :profileId "
            + "ORDER BY liked_at_epoch_ms DESC, source ASC, source_post_id ASC")
    Flow<List<LikedPostEntity>> observeLikes(String profileId);

    @Query("SELECT source, source_post_id FROM liked_posts WHERE profile_id = :profileId")
    Flow<List<PostIdentityRow>> observeLikedPostIds(String profileId);

    @Query("SELECT * FROM liked_posts WHERE profile_id = :profileId "
            + "ORDER BY liked_at_epoch_ms DESC, source ASC, source_post_id ASC")
    List<LikedPostEntity> likesForProfile(String profileId);

    @Query("SELECT DISTINCT profile_id FROM liked_posts")
    List<String> likedProfileIds();

    @Query("SELECT * FROM liked_posts "
            + "ORDER BY profile_id ASC, source ASC, source_post_id ASC")
    List<LikedPostEntity> allLikes();

    @Query("SELECT * FROM liked_posts WHERE profile_id = :profileId "
            + "AND source = :source AND source_post_id = :sourcePostId LIMIT 1")
    LikedPostEntity likedPost(String profileId, String source, String sourcePostId);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    long insertLike(LikedPostEntity entity);

    @Query("SELECT * FROM liked_posts WHERE source = :source AND source_post_id = :sourcePostId")
    List<LikedPostEntity> likesOfPost(String source, String sourcePostId);

    @Query("UPDATE liked_posts SET tags_json = :tagsJson WHERE profile_id = :profileId "
            + "AND source = :source AND source_post_id = :sourcePostId")
    int updateLikeTags(String profileId, String source, String sourcePostId, String tagsJson);

    @Query("DELETE FROM liked_posts WHERE profile_id = :profileId "
            + "AND source = :source AND source_post_id = :sourcePostId")
    int deleteLike(String profileId, String source, String sourcePostId);

    @Query("DELETE FROM liked_posts WHERE profile_id = :profileId")
    int deleteLikes(String profileId);

    final class LibraryRow {
        @NonNull @Embedded public final PostEntity post;
        @ColumnInfo(name = "first_saved_at_epoch_ms") public final long firstSavedAtEpochMs;
        @ColumnInfo(name = "last_saved_at_epoch_ms") public final long lastSavedAtEpochMs;

        public LibraryRow(@NonNull PostEntity post, long firstSavedAtEpochMs, long lastSavedAtEpochMs) {
            this.post = post;
            this.firstSavedAtEpochMs = firstSavedAtEpochMs;
            this.lastSavedAtEpochMs = lastSavedAtEpochMs;
        }
    }

    final class MembershipRow {
        @Nullable @ColumnInfo(name = "codex_id") public final String codexId;
        @NonNull public final String source;
        @NonNull @ColumnInfo(name = "source_post_id") public final String sourcePostId;
        @ColumnInfo(name = "saved_at_epoch_ms") public final long savedAtEpochMs;

        public MembershipRow(@Nullable String codexId, @NonNull String source, @NonNull String sourcePostId, long savedAtEpochMs) {
            this.codexId = codexId;
            this.source = source;
            this.sourcePostId = sourcePostId;
            this.savedAtEpochMs = savedAtEpochMs;
        }
    }

    final class SaveDateRow {
        @NonNull public final String source;
        @NonNull @ColumnInfo(name = "source_post_id") public final String sourcePostId;
        @ColumnInfo(name = "saved_at_epoch_ms") public final long savedAtEpochMs;

        public SaveDateRow(@NonNull String source, @NonNull String sourcePostId, long savedAtEpochMs) {
            this.source = source;
            this.sourcePostId = sourcePostId;
            this.savedAtEpochMs = savedAtEpochMs;
        }
    }
}
