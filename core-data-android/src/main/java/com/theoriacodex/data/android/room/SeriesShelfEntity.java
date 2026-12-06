package com.theoriacodex.data.android.room;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.Index;
import androidx.room.PrimaryKey;

@Entity(tableName = "series_shelves", indices = {@Index(value = {"name"}, unique = true)})
public final class SeriesShelfEntity {
    @PrimaryKey(autoGenerate = true) @ColumnInfo(name = "id") private final long id;
    @NonNull @ColumnInfo(name = "name") private final String name;

    public SeriesShelfEntity(long id, @NonNull String name) {
        this.id = id;
        this.name = name;
    }

    public long getId() { return id; }
    @NonNull public String getName() { return name; }
}
