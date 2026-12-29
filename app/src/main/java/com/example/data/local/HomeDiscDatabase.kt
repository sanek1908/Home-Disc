package com.example.data.local

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

const val MAX_SYNC_ATTEMPTS = 5

enum class SyncStatus {
    PENDING,
    UPLOADING,
    SYNCED,
    SKIPPED_DUPLICATE,
    FAILED, EXCLUDED
}

@Entity(
    tableName = "synced_photos",
    indices = [
        Index(value = ["storageKey", "sourceUri"], unique = true),
        Index(value = ["sha256Hash"]),
        Index(value = ["storageKey", "status"]),
        Index(value = ["storageKey", "addedAtMillis", "id"])
    ]
)
data class SyncedPhotoEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(defaultValue = "''") val storageKey: String = "",
    @ColumnInfo(defaultValue = "''") val albumUri: String = "",
    @ColumnInfo(defaultValue = "0") val hidden: Boolean = false,
    val sourceUri: String,
    val fileName: String,
    val sizeBytes: Long,
    val lastModifiedMillis: Long,
    val dateTakenMillis: Long,
    val sha256Hash: String = "",
    val smbRemotePath: String = "",
    val status: SyncStatus = SyncStatus.PENDING,
    val errorMessage: String? = null,
    val attemptCount: Int = 0,
    val addedAtMillis: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "0") val queueRank: Long = 0,
    val uploadedAtMillis: Long? = null
)

@Entity(tableName = "watched_folders", primaryKeys = ["storageKey", "treeUri"])
data class WatchedFolderEntity(
    val storageKey: String,
    val treeUri: String,
    val displayName: String,
    val addedAtMillis: Long = System.currentTimeMillis(),
    val lastScannedAtMillis: Long? = null
)

class HomeDiscConverters {
    @TypeConverter
    fun fromSyncStatus(status: SyncStatus): String = status.name

    @TypeConverter
    fun toSyncStatus(value: String): SyncStatus =
        runCatching { SyncStatus.valueOf(value) }.getOrDefault(SyncStatus.PENDING)
}


data class QueueTotals(val pending: Int = 0, val synced: Int = 0, val failed: Int = 0)

data class QueueEntry(val id: Long, val fileName: String, val sizeBytes: Long, val status: SyncStatus,
    val queueRank: Long, val lastModifiedMillis: Long, val addedAtMillis: Long)

const val POSITION_SQL = "(CASE WHEN queueRank=0 THEN id ELSE queueRank END)"

@Dao
interface HomeDiscDao {
    @Query("""SELECT * FROM synced_photos WHERE storageKey=:key AND hidden=0 AND
        (:filter='ALL' OR (:filter='PENDING' AND status IN ('PENDING','UPLOADING')) OR
        (:filter='SYNCED' AND status IN ('SYNCED','SKIPPED_DUPLICATE')) OR
        (:filter='FAILED' AND status='FAILED'))
        ORDER BY CASE WHEN :filter='PENDING' THEN $POSITION_SQL END,
        CASE WHEN :filter='PENDING' THEN id END, addedAtMillis DESC, id DESC LIMIT :limit""")
    fun observePhotos(key: String, filter: String, limit: Int): Flow<List<SyncedPhotoEntity>>

    @Query("""SELECT COUNT(CASE WHEN status IN ('PENDING','UPLOADING') THEN 1 END) AS pending,
        COUNT(CASE WHEN status IN ('SYNCED','SKIPPED_DUPLICATE') THEN 1 END) AS synced,
        COUNT(CASE WHEN status='FAILED' THEN 1 END) AS failed
        FROM synced_photos WHERE storageKey=:key AND hidden=0""")
    fun observeCounts(key: String): Flow<QueueTotals>

    @Query("SELECT * FROM synced_photos WHERE storageKey=:key AND sourceUri IN (:uris)")
    suspend fun findSources(key: String, uris: List<String>): List<SyncedPhotoEntity>

    @Query("""SELECT smbRemotePath FROM synced_photos WHERE storageKey=:key AND sha256Hash=:hash
        AND status IN ('SYNCED','SKIPPED_DUPLICATE') ORDER BY uploadedAtMillis DESC LIMIT 1""")
    suspend fun previousPath(key: String, hash: String): String?

    @Query("""SELECT * FROM synced_photos WHERE storageKey=:key AND id<=:lastId
        AND ($POSITION_SQL>:afterRank OR ($POSITION_SQL=:afterRank AND id>:afterId))
        AND (status IN ('PENDING','UPLOADING') OR (status='FAILED' AND attemptCount<:maxAttempts))
        ORDER BY $POSITION_SQL, id LIMIT 64""")
    suspend fun queuePage(key: String, afterId: Long, lastId: Long, maxAttempts: Int, afterRank: Long = afterId): List<SyncedPhotoEntity>

    @Query("""SELECT COUNT(*) FROM synced_photos WHERE storageKey=:key AND id<=:lastId AND
        (status IN ('PENDING','UPLOADING') OR (status='FAILED' AND attemptCount<:maxAttempts))""")
    suspend fun queueSize(key: String, lastId: Long, maxAttempts: Int): Int

    @Query("""SELECT id,fileName,sizeBytes,status,queueRank,lastModifiedMillis,addedAtMillis FROM synced_photos
        WHERE storageKey=:key AND status IN ('PENDING','UPLOADING','FAILED')
        ORDER BY $POSITION_SQL,id""")
    suspend fun entries(key: String): List<QueueEntry>

    @Query("UPDATE synced_photos SET queueRank=:rank WHERE storageKey=:key AND id=:id")
    suspend fun rank(key: String, id: Long, rank: Long)

    @Query("UPDATE synced_photos SET status='EXCLUDED',hidden=1 WHERE storageKey=:key AND id=:id AND albumUri!=''")
    suspend fun excludeAlbumItem(key: String, id: Long): Int

    @Transaction
    suspend fun editQueue(key: String, before: List<QueueEntry>, order: List<Long>): List<SyncedPhotoEntity> {
        check(entries(key) == before)
        val keep = order.toHashSet()
        val known = before.associateBy { it.id }
        require(keep.size == order.size && known.keys.containsAll(keep))
        val removed = mutableListOf<SyncedPhotoEntity>()
        for (row in before) if (row.id !in keep && excludeAlbumItem(key, row.id) == 0) {
            removed.add(checkNotNull(queuedItem(key, row.id)))
            deletePhotoById(key, row.id)
        }
        order.forEachIndexed { index, id ->
            val position = index + 1L
            val old = known.getValue(id)
            if ((if (old.queueRank == 0L) id else old.queueRank) != position) rank(key, id, position)
        }
        return removed
    }

    @Query("SELECT COALESCE(MAX(id),0) FROM synced_photos WHERE storageKey=:key")
    suspend fun lastId(key: String): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addFiles(items: List<SyncedPhotoEntity>): List<Long>

    @Update
    suspend fun updateFile(item: SyncedPhotoEntity)

    @Query("UPDATE synced_photos SET status='PENDING', errorMessage=NULL, attemptCount=0 WHERE storageKey=:key AND status='FAILED'")
    suspend fun resetFailures(key: String): Int

    @Query("UPDATE synced_photos SET status='PENDING', errorMessage=NULL, attemptCount=0 WHERE id=:id AND status='FAILED'")
    suspend fun resetSingleToPending(id: Long)

    @Query("UPDATE synced_photos SET hidden=1 WHERE storageKey=:key AND status IN ('SYNCED','SKIPPED_DUPLICATE')")
    suspend fun hideCompleted(key: String)

    @Query("SELECT * FROM synced_photos WHERE storageKey=:key AND id=:id AND status IN ('FAILED','PENDING','UPLOADING')")
    suspend fun queuedItem(key: String, id: Long): SyncedPhotoEntity?

    @Query("DELETE FROM synced_photos WHERE storageKey=:key AND id=:id AND status IN ('FAILED','PENDING','UPLOADING')")
    suspend fun deletePhotoById(key: String, id: Long)

    @Query("SELECT EXISTS(SELECT 1 FROM synced_photos WHERE sourceUri=:uri AND status IN ('FAILED','PENDING','UPLOADING'))")
    suspend fun needsReadPermission(uri: String): Boolean

    @Query("""SELECT EXISTS(SELECT 1 FROM watched_folders WHERE storageKey=:key) OR
        EXISTS(SELECT 1 FROM synced_photos WHERE storageKey=:key AND
        (status IN ('PENDING','UPLOADING') OR (status='FAILED' AND attemptCount<:maxAttempts)))""")
    fun needsWorker(key: String, maxAttempts: Int): Flow<Boolean>

    @Query("SELECT * FROM watched_folders WHERE storageKey=:key ORDER BY addedAtMillis DESC")
    fun observeWatchedFolders(key: String): Flow<List<WatchedFolderEntity>>

    @Query("SELECT * FROM watched_folders WHERE storageKey=:key")
    suspend fun getWatchedFolders(key: String): List<WatchedFolderEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertWatchedFolder(folder: WatchedFolderEntity): Long

    @Query("UPDATE watched_folders SET lastScannedAtMillis=:timestamp WHERE storageKey=:key AND treeUri=:uri")
    suspend fun updateFolderScanTime(key: String, uri: String, timestamp: Long?)

    @Query("DELETE FROM watched_folders WHERE storageKey=:key AND treeUri=:uri")
    suspend fun deleteWatchedFolder(key: String, uri: String)

    @Query("DELETE FROM synced_photos WHERE storageKey=:key AND albumUri=:uri AND status IN ('FAILED','PENDING','UPLOADING')")
    suspend fun removeAlbumQueue(key: String, uri: String)

    @Query("SELECT COUNT(*) FROM watched_folders WHERE treeUri=:uri")
    suspend fun folderUses(uri: String): Int

    @Query("UPDATE OR IGNORE synced_photos SET storageKey=:key WHERE storageKey=''")
    suspend fun adoptFiles(key: String)

    @Query("UPDATE OR IGNORE watched_folders SET storageKey=:key WHERE storageKey=''")
    suspend fun adoptFolders(key: String)

    @Transaction
    suspend fun adoptLegacy(key: String) {
        adoptFiles(key)
        adoptFolders(key)
    }
}

val migrateV1 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE synced_photos ADD COLUMN storageKey TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE synced_photos ADD COLUMN albumUri TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE synced_photos ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0")
        db.execSQL("UPDATE synced_photos SET status='PENDING' WHERE status='UPLOADING'")
        db.execSQL("DROP INDEX IF EXISTS index_synced_photos_sourceUri")
        db.execSQL("DROP INDEX IF EXISTS index_synced_photos_status")
        db.execSQL("CREATE UNIQUE INDEX index_synced_photos_storageKey_sourceUri ON synced_photos(storageKey,sourceUri)")
        db.execSQL("CREATE INDEX index_synced_photos_storageKey_status ON synced_photos(storageKey,status)")
        db.execSQL("CREATE INDEX index_synced_photos_storageKey_addedAtMillis_id ON synced_photos(storageKey,addedAtMillis,id)")
        db.execSQL("""CREATE TABLE folders2 (storageKey TEXT NOT NULL, treeUri TEXT NOT NULL,
            displayName TEXT NOT NULL, addedAtMillis INTEGER NOT NULL, lastScannedAtMillis INTEGER,
            PRIMARY KEY(storageKey,treeUri))""")
        db.execSQL("INSERT INTO folders2 SELECT '',treeUri,displayName,addedAtMillis,lastScannedAtMillis FROM watched_folders")
        db.execSQL("""UPDATE synced_photos SET albumUri=COALESCE(
            (SELECT treeUri FROM watched_folders WHERE instr(synced_photos.sourceUri,treeUri || '/document/')=1
            ORDER BY length(treeUri) DESC LIMIT 1),'')""")
        db.execSQL("DROP TABLE watched_folders")
        db.execSQL("ALTER TABLE folders2 RENAME TO watched_folders")
    }
}

val migrateV2 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE synced_photos ADD COLUMN queueRank INTEGER NOT NULL DEFAULT 0")
    }
}

@Database(
    entities = [SyncedPhotoEntity::class, WatchedFolderEntity::class],
    version = 3,
    exportSchema = false
)
@TypeConverters(HomeDiscConverters::class)
abstract class HomeDiscDatabase : RoomDatabase() {
    abstract fun dao(): HomeDiscDao

    companion object {
        @Volatile
        private var INSTANCE: HomeDiscDatabase? = null

        fun getInstance(context: Context): HomeDiscDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    HomeDiscDatabase::class.java,
                    "home_disc.db"
                ).addMigrations(migrateV1, migrateV2).build().also { INSTANCE = it }
            }
        }
    }
}
