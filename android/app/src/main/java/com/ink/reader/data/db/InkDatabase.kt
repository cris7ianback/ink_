package com.ink.reader.data.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.ink.reader.data.model.ChapterUpdate
import com.ink.reader.data.model.LibraryItem
import com.ink.reader.data.model.ReadingMode
import com.ink.reader.data.model.ReadingProgress
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "library_items")
data class LibraryEntity(
    @PrimaryKey val id: String,
    val title: String,
    val sourceType: String,
    val sourceId: String,
    val pathOrId: String,
    val format: String,
    val coverUrl: String,
    val description: String,
    val author: String,
    val addedAt: Long,
    val lastReadAt: Long
) {
    fun toModel() = LibraryItem(
        id, title, sourceType, sourceId, pathOrId, format, coverUrl, description, author, addedAt, lastReadAt
    )

    companion object {
        fun fromModel(m: LibraryItem) = LibraryEntity(
            m.id, m.title, m.sourceType, m.sourceId, m.pathOrId, m.format,
            m.coverUrl, m.description, m.author, m.addedAt, m.lastReadAt
        )
    }
}

@Entity(tableName = "reading_progress", primaryKeys = ["mangaId", "chapterId"])
data class ProgressEntity(
    val mangaId: String,
    val chapterId: String,
    val chapterTitle: String,
    val pageIndex: Int,
    val totalPages: Int,
    val readingMode: String,
    val updatedAt: Long
) {
    fun toModel() = ReadingProgress(
        mangaId = mangaId,
        chapterId = chapterId,
        chapterTitle = chapterTitle,
        pageIndex = pageIndex,
        totalPages = totalPages,
        readingMode = runCatching { ReadingMode.valueOf(readingMode) }.getOrDefault(ReadingMode.WEBTOON),
        updatedAt = updatedAt
    )

    companion object {
        fun fromModel(m: ReadingProgress) = ProgressEntity(
            m.mangaId, m.chapterId, m.chapterTitle, m.pageIndex, m.totalPages, m.readingMode.name, m.updatedAt
        )
    }
}

@Entity(tableName = "chapter_tracker")
data class ChapterTrackerEntity(
    @PrimaryKey val mangaId: String,
    val mangaTitle: String,
    val knownCount: Int,
    val newCount: Int,
    val latestChapter: String,
    val checkedAt: Long
) {
    fun toModel() = ChapterUpdate(mangaId, mangaTitle, knownCount, newCount, latestChapter, checkedAt)

    companion object {
        fun fromModel(m: ChapterUpdate) = ChapterTrackerEntity(
            m.mangaId, m.mangaTitle, m.knownCount, m.newCount, m.latestChapter, m.checkedAt
        )
    }
}

@Dao
interface LibraryDao {
    @Query("SELECT * FROM library_items ORDER BY CASE WHEN lastReadAt > 0 THEN lastReadAt ELSE addedAt END DESC")
    fun observeAll(): Flow<List<LibraryEntity>>

    @Query("SELECT * FROM library_items")
    suspend fun getAll(): List<LibraryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: LibraryEntity)

    @Query("UPDATE library_items SET coverUrl = :coverUrl WHERE id = :id")
    suspend fun updateCover(id: String, coverUrl: String)

    @Query("DELETE FROM library_items WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("UPDATE library_items SET lastReadAt = :ts WHERE id = :id")
    suspend fun touchLastRead(id: String, ts: Long)
}

@Dao
interface ProgressDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(progress: ProgressEntity)

    @Query("SELECT * FROM reading_progress WHERE mangaId = :mangaId AND chapterId = :chapterId LIMIT 1")
    suspend fun getChapterProgress(mangaId: String, chapterId: String): ProgressEntity?

    @Query("SELECT * FROM reading_progress ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<ProgressEntity>>
}

@Dao
interface ChapterTrackerDao {
    @Query("SELECT * FROM chapter_tracker WHERE newCount > 0")
    fun observeUpdates(): Flow<List<ChapterTrackerEntity>>

    @Query("SELECT * FROM chapter_tracker WHERE mangaId = :mangaId LIMIT 1")
    suspend fun getById(mangaId: String): ChapterTrackerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ChapterTrackerEntity)

    @Query("UPDATE chapter_tracker SET newCount = 0 WHERE mangaId = :mangaId")
    suspend fun clearNew(mangaId: String)
}

@Database(
    entities = [LibraryEntity::class, ProgressEntity::class, ChapterTrackerEntity::class],
    version = 2,
    exportSchema = false
)
abstract class InkDatabase : RoomDatabase() {
    abstract fun libraryDao(): LibraryDao
    abstract fun progressDao(): ProgressDao
    abstract fun chapterTrackerDao(): ChapterTrackerDao

    companion object {
        @Volatile
        private var INSTANCE: InkDatabase? = null

        fun get(context: Context): InkDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    InkDatabase::class.java,
                    "ink_reader.db"
                ).fallbackToDestructiveMigration().build().also { INSTANCE = it }
            }
    }
}
