package com.theoriacodex.data.android.room;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import java.util.List;
import kotlinx.coroutines.flow.Flow;

@Dao
public interface SeriesShelfDao {
    @Query("SELECT * FROM series_shelves ORDER BY id ASC")
    Flow<List<SeriesShelfEntity>> observeShelves();

    @Query("SELECT * FROM series_shelves ORDER BY id ASC")
    List<SeriesShelfEntity> shelves();

    @Query("SELECT * FROM series_shelf_members")
    Flow<List<SeriesShelfMemberEntity>> observeMembers();

    @Query("SELECT * FROM series_shelf_members")
    List<SeriesShelfMemberEntity> members();

    @Query("SELECT * FROM series_shelf_members WHERE shelf_id = :shelfId")
    List<SeriesShelfMemberEntity> membersOf(long shelfId);

    @Query("SELECT * FROM series_shelf_members WHERE source = :source AND address = :address")
    List<SeriesShelfMemberEntity> shelvesOf(String source, String address);

    @Query("SELECT * FROM series_shelves WHERE id = :id")
    SeriesShelfEntity shelf(long id);

    @Query("SELECT id FROM series_shelves WHERE name = :name LIMIT 1")
    Long shelfNamed(String name);

    @Insert(onConflict = OnConflictStrategy.IGNORE) long insertShelf(SeriesShelfEntity shelf);

    @Query("UPDATE series_shelves SET name = :name WHERE id = :id")
    int renameShelf(long id, String name);

    @Query("DELETE FROM series_shelves WHERE id = :id")
    int deleteShelf(long id);

    @Insert(onConflict = OnConflictStrategy.IGNORE) void insertMembers(List<SeriesShelfMemberEntity> members);

    @Query("DELETE FROM series_shelf_members WHERE shelf_id = :shelfId AND source = :source AND address = :address")
    int deleteMember(long shelfId, String source, String address);

    @Query("SELECT EXISTS (SELECT 1 FROM series WHERE source = :source AND address = :address)")
    boolean seriesExists(String source, String address);
}
