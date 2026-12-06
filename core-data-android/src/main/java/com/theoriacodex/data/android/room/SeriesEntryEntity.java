package com.theoriacodex.data.android.room;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.room.ColumnInfo;
import androidx.room.Entity;
import androidx.room.ForeignKey;

@Entity(
        tableName = "series_entries",
        primaryKeys = {"source", "series_address", "address"},
        foreignKeys = @ForeignKey(
                entity = SeriesEntity.class,
                parentColumns = {"source", "address"},
                childColumns = {"source", "series_address"},
                onDelete = ForeignKey.CASCADE
        )
)
public final class SeriesEntryEntity {
    @NonNull @ColumnInfo(name = "source") private final String source;
    @NonNull @ColumnInfo(name = "series_address") private final String seriesAddress;
    @NonNull @ColumnInfo(name = "address") private final String address;
    @NonNull @ColumnInfo(name = "name") private final String name;
    @Nullable @ColumnInfo(name = "number") private final Float number;
    @Nullable @ColumnInfo(name = "translator_group") private final String translatorGroup;
    @Nullable @ColumnInfo(name = "uploaded_at_epoch_ms") private final Long uploadedAtEpochMs;
    @ColumnInfo(name = "source_order") private final int sourceOrder;
    @ColumnInfo(name = "first_seen_at_epoch_ms") private final long firstSeenAtEpochMs;
    @ColumnInfo(name = "read") private final boolean read;
    @ColumnInfo(name = "last_page") private final long lastPage;
    @Nullable @ColumnInfo(name = "page_count") private final Long pageCount;
    @Nullable @ColumnInfo(name = "last_read_at_epoch_ms") private final Long lastReadAtEpochMs;
    @Nullable @ColumnInfo(name = "memo") private final String memo;
    @Nullable @ColumnInfo(name = "page_offset") private final Float pageOffset;
    @Nullable @ColumnInfo(name = "season") private final String season;

    public SeriesEntryEntity(
            @NonNull String source,
            @NonNull String seriesAddress,
            @NonNull String address,
            @NonNull String name,
            @Nullable Float number,
            @Nullable String translatorGroup,
            @Nullable Long uploadedAtEpochMs,
            int sourceOrder,
            long firstSeenAtEpochMs,
            boolean read,
            long lastPage,
            @Nullable Long pageCount,
            @Nullable Long lastReadAtEpochMs,
            @Nullable String memo,
            @Nullable Float pageOffset,
            @Nullable String season
    ) {
        this.source = source;
        this.seriesAddress = seriesAddress;
        this.address = address;
        this.name = name;
        this.number = number;
        this.translatorGroup = translatorGroup;
        this.uploadedAtEpochMs = uploadedAtEpochMs;
        this.sourceOrder = sourceOrder;
        this.firstSeenAtEpochMs = firstSeenAtEpochMs;
        this.read = read;
        this.lastPage = lastPage;
        this.pageCount = pageCount;
        this.lastReadAtEpochMs = lastReadAtEpochMs;
        this.memo = memo;
        this.pageOffset = pageOffset;
        this.season = season;
    }

    @NonNull public String getSource() { return source; }
    @NonNull public String getSeriesAddress() { return seriesAddress; }
    @NonNull public String getAddress() { return address; }
    @NonNull public String getName() { return name; }
    @Nullable public Float getNumber() { return number; }
    @Nullable public String getTranslatorGroup() { return translatorGroup; }
    @Nullable public Long getUploadedAtEpochMs() { return uploadedAtEpochMs; }
    public int getSourceOrder() { return sourceOrder; }
    public long getFirstSeenAtEpochMs() { return firstSeenAtEpochMs; }
    public boolean getRead() { return read; }
    public long getLastPage() { return lastPage; }
    @Nullable public Long getPageCount() { return pageCount; }
    @Nullable public Long getLastReadAtEpochMs() { return lastReadAtEpochMs; }
    @Nullable public String getMemo() { return memo; }
    @Nullable public Float getPageOffset() { return pageOffset; }
    @Nullable public String getSeason() { return season; }
}
