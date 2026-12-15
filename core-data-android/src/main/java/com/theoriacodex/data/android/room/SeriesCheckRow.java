package com.theoriacodex.data.android.room;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.room.ColumnInfo;

public final class SeriesCheckRow {
    @NonNull @ColumnInfo(name = "source") public final String source;
    @NonNull @ColumnInfo(name = "address") public final String address;
    @NonNull @ColumnInfo(name = "title") public final String title;
    @Nullable @ColumnInfo(name = "checked_at_epoch_ms") public final Long checkedAtEpochMs;
    @Nullable @ColumnInfo(name = "attempted_at_epoch_ms") public final Long attemptedAtEpochMs;
    @Nullable @ColumnInfo(name = "number") public final Float number;
    @Nullable @ColumnInfo(name = "translator_group") public final String translatorGroup;
    @Nullable @ColumnInfo(name = "uploaded_at_epoch_ms") public final Long uploadedAtEpochMs;
    @Nullable @ColumnInfo(name = "first_seen_at_epoch_ms") public final Long firstSeenAtEpochMs;
    @Nullable @ColumnInfo(name = "is_read") public final Boolean read;
    @Nullable @ColumnInfo(name = "source_order") public final Integer sourceOrder;
    @Nullable @ColumnInfo(name = "season") public final String season;

    public SeriesCheckRow(
            @NonNull String source,
            @NonNull String address,
            @NonNull String title,
            @Nullable Long checkedAtEpochMs,
            @Nullable Long attemptedAtEpochMs,
            @Nullable Float number,
            @Nullable String translatorGroup,
            @Nullable Long uploadedAtEpochMs,
            @Nullable Long firstSeenAtEpochMs,
            @Nullable Boolean read,
            @Nullable Integer sourceOrder,
            @Nullable String season
    ) {
        this.source = source;
        this.address = address;
        this.title = title;
        this.checkedAtEpochMs = checkedAtEpochMs;
        this.attemptedAtEpochMs = attemptedAtEpochMs;
        this.number = number;
        this.translatorGroup = translatorGroup;
        this.uploadedAtEpochMs = uploadedAtEpochMs;
        this.firstSeenAtEpochMs = firstSeenAtEpochMs;
        this.read = read;
        this.sourceOrder = sourceOrder;
        this.season = season;
    }
}
