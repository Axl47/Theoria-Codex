package com.theoriacodex.data.android.room;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.room.ColumnInfo;

public final class SeriesArrivalRow {
    @NonNull @ColumnInfo(name = "source") public final String source;
    @NonNull @ColumnInfo(name = "address") public final String address;
    @NonNull @ColumnInfo(name = "title") public final String title;
    @Nullable @ColumnInfo(name = "first_seen_at_epoch_ms") public final Long firstSeenAtEpochMs;
    @Nullable @ColumnInfo(name = "is_read") public final Boolean read;
    @Nullable @ColumnInfo(name = "source_order") public final Integer sourceOrder;
    @Nullable @ColumnInfo(name = "entry_address") public final String entryAddress;
    @Nullable @ColumnInfo(name = "number") public final Float number;
    @Nullable @ColumnInfo(name = "translator_group") public final String translatorGroup;

    public SeriesArrivalRow(
            @NonNull String source,
            @NonNull String address,
            @NonNull String title,
            @Nullable Long firstSeenAtEpochMs,
            @Nullable Boolean read,
            @Nullable Integer sourceOrder,
            @Nullable String entryAddress,
            @Nullable Float number,
            @Nullable String translatorGroup
    ) {
        this.source = source;
        this.address = address;
        this.title = title;
        this.firstSeenAtEpochMs = firstSeenAtEpochMs;
        this.read = read;
        this.sourceOrder = sourceOrder;
        this.entryAddress = entryAddress;
        this.number = number;
        this.translatorGroup = translatorGroup;
    }
}
