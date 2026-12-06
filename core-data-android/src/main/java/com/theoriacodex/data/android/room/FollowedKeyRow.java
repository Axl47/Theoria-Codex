package com.theoriacodex.data.android.room;

import androidx.annotation.NonNull;
import androidx.room.ColumnInfo;

public final class FollowedKeyRow {
    @NonNull @ColumnInfo(name = "source") public final String source;
    @NonNull @ColumnInfo(name = "address") public final String address;

    public FollowedKeyRow(@NonNull String source, @NonNull String address) {
        this.source = source;
        this.address = address;
    }
}
