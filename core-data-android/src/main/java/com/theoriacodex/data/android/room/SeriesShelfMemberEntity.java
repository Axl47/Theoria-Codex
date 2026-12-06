package com.theoriacodex.data.android.room;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;
import androidx.room.Index;

@Entity(
        tableName = "series_shelf_members",
        primaryKeys = {"shelf_id", "source", "address"},
        foreignKeys = {
                @ForeignKey(entity = SeriesShelfEntity.class, parentColumns = "id", childColumns = "shelf_id", onDelete = ForeignKey.CASCADE),
                @ForeignKey(
                        entity = SeriesEntity.class,
                        parentColumns = {"source", "address"},
                        childColumns = {"source", "address"},
                        onDelete = ForeignKey.CASCADE
                )
        },
        indices = {@Index(value = {"source", "address"})}
)
public final class SeriesShelfMemberEntity {
    @ColumnInfo(name = "shelf_id") private final long shelfId;
    @NonNull @ColumnInfo(name = "source") private final String source;
    @NonNull @ColumnInfo(name = "address") private final String address;

    public SeriesShelfMemberEntity(long shelfId, @NonNull String source, @NonNull String address) {
        this.shelfId = shelfId;
        this.source = source;
        this.address = address;
    }

    public long getShelfId() { return shelfId; }
    @NonNull public String getSource() { return source; }
    @NonNull public String getAddress() { return address; }
}
