package com.theoriacodex.data.android.room;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;

@Entity(
        tableName = "post_description_vectors",
        primaryKeys = {"source", "source_post_id", "model_id"},
        foreignKeys = @ForeignKey(
                entity = PostEntity.class,
                parentColumns = {"source", "source_post_id"},
                childColumns = {"source", "source_post_id"},
                onDelete = ForeignKey.CASCADE
        )
)
public final class DescriptionVectorEntity {
    @NonNull private final String source;
    @NonNull @ColumnInfo(name = "source_post_id") private final String sourcePostId;
    @NonNull @ColumnInfo(name = "model_id") private final String modelId;
    @Nullable private final byte[] embedding;
    @ColumnInfo(name = "indexed_at_epoch_ms") private final long indexedAtEpochMs;

    public DescriptionVectorEntity(
            @NonNull String source,
            @NonNull String sourcePostId,
            @NonNull String modelId,
            @Nullable byte[] embedding,
            long indexedAtEpochMs
    ) {
        this.source = source;
        this.sourcePostId = sourcePostId;
        this.modelId = modelId;
        this.embedding = embedding;
        this.indexedAtEpochMs = indexedAtEpochMs;
    }

    @NonNull public String getSource() { return source; }
    @NonNull public String getSourcePostId() { return sourcePostId; }
    @NonNull public String getModelId() { return modelId; }
    @Nullable public byte[] getEmbedding() { return embedding; }
    public long getIndexedAtEpochMs() { return indexedAtEpochMs; }
}
