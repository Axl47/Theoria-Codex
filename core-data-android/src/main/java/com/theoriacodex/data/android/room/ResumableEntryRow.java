package com.theoriacodex.data.android.room;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.room.ColumnInfo;
import androidx.room.Embedded;

public final class ResumableEntryRow {
    @NonNull @Embedded public final SeriesEntryEntity entry;
    @Nullable @ColumnInfo(name = "opened_entry") public final String openedEntry;

    public ResumableEntryRow(@NonNull SeriesEntryEntity entry, @Nullable String openedEntry) {
        this.entry = entry;
        this.openedEntry = openedEntry;
    }
}
