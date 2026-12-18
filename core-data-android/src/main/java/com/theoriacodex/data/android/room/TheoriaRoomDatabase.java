package com.theoriacodex.data.android.room;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

@Database(
        entities = {
                CodexEntity.class,
                CodexAutomaticTagEntity.class,
                PostEntity.class,
                CodexItemEntity.class,
                LikedPostEntity.class,
                RecentWatchedEntity.class,
                RecentSearchEntity.class,
                MediaDurationEntity.class,
                ForYouVerdictEntity.class,
                VisualSignatureEntity.class,
                SeriesEntity.class,
                SeriesEntryEntity.class,
                SeriesShelfEntity.class,
                SeriesShelfMemberEntity.class,
                DescriptionVectorEntity.class
        },
        version = 30,
        exportSchema = true
)
public abstract class TheoriaRoomDatabase extends RoomDatabase {
    public static final String DEFAULT_DATABASE_NAME = "theoria_content.db";

    public static final Migration MIGRATION_25_26 = new Migration(25, 26) {
        @Override public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE `series` ADD COLUMN `preferred_group` TEXT");
            database.execSQL("ALTER TABLE `series` ADD COLUMN `page_layout` TEXT");
            database.execSQL("CREATE TABLE IF NOT EXISTS `series_shelves` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, "
                    + "`name` TEXT NOT NULL)");
            database.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_series_shelves_name` ON `series_shelves` (`name`)");
            database.execSQL("CREATE TABLE IF NOT EXISTS `series_shelf_members` (`shelf_id` INTEGER NOT NULL, `source` TEXT NOT NULL, "
                    + "`address` TEXT NOT NULL, PRIMARY KEY(`shelf_id`, `source`, `address`), "
                    + "FOREIGN KEY(`shelf_id`) REFERENCES `series_shelves`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE , "
                    + "FOREIGN KEY(`source`, `address`) REFERENCES `series`(`source`, `address`) ON UPDATE NO ACTION ON DELETE CASCADE )");
            database.execSQL("CREATE INDEX IF NOT EXISTS `index_series_shelf_members_source_address` ON `series_shelf_members` (`source`, `address`)");
        }
    };

    public static final Migration MIGRATION_26_27 = new Migration(26, 27) {
        @Override public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE `series_entries` ADD COLUMN `season` TEXT");
        }
    };

    public static final Migration MIGRATION_27_28 = new Migration(27, 28) {
        @Override public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE `codices` ADD COLUMN `smart_rule` TEXT");
        }
    };

    public static final Migration MIGRATION_28_29 = new Migration(28, 29) {
        @Override public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("CREATE TABLE IF NOT EXISTS `post_description_vectors` (`source` TEXT NOT NULL, "
                    + "`source_post_id` TEXT NOT NULL, `model_id` TEXT NOT NULL, `embedding` BLOB, "
                    + "`indexed_at_epoch_ms` INTEGER NOT NULL, PRIMARY KEY(`source`, `source_post_id`, `model_id`), "
                    + "FOREIGN KEY(`source`, `source_post_id`) REFERENCES `posts`(`source`, `source_post_id`) "
                    + "ON UPDATE NO ACTION ON DELETE CASCADE )");
        }
    };

    public static final Migration MIGRATION_29_30 = new Migration(29, 30) {
        @Override public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE `series` ADD COLUMN `attempted_at_epoch_ms` INTEGER");
            database.execSQL("CREATE INDEX IF NOT EXISTS `index_series_followed` ON `series` (`followed`)");
        }
    };

    public static final Migration[] MIGRATIONS = new Migration[] {
            MIGRATION_25_26,
            MIGRATION_26_27,
            MIGRATION_27_28,
            MIGRATION_28_29,
            MIGRATION_29_30
    };

    public abstract CodexLikesDao codexLikesDao();
    public abstract RecentsDao recentsDao();
    public abstract MediaDurationDao mediaDurationDao();
    public abstract ForYouVerdictDao forYouVerdictDao();
    abstract VisualSignatureDao visualSignatureDao();
    abstract DescriptionVectorDao descriptionVectorDao();
    public abstract SeriesDao seriesDao();
    public abstract SeriesShelfDao seriesShelfDao();

    @NonNull
    public static TheoriaRoomDatabase create(@NonNull Context context) {
        return create(context, DEFAULT_DATABASE_NAME);
    }

    @NonNull
    public static TheoriaRoomDatabase create(
            @NonNull Context context,
            @NonNull String databaseName
    ) {
        return Room.databaseBuilder(
                        context.getApplicationContext(),
                        TheoriaRoomDatabase.class,
                        databaseName
                )
                .addMigrations(MIGRATIONS)
                .build();
    }
}
