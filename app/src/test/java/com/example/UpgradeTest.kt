package com.example

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class UpgradeTest {
    @Test fun v12HistoryQueueAndAlbumsSurviveUpgrade() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val name = "upgrade-from-12.db"
        ctx.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("""CREATE TABLE synced_photos (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, sourceUri TEXT NOT NULL, fileName TEXT NOT NULL,
                sizeBytes INTEGER NOT NULL, lastModifiedMillis INTEGER NOT NULL, dateTakenMillis INTEGER NOT NULL,
                sha256Hash TEXT NOT NULL, smbRemotePath TEXT NOT NULL, status TEXT NOT NULL, errorMessage TEXT,
                attemptCount INTEGER NOT NULL, addedAtMillis INTEGER NOT NULL, uploadedAtMillis INTEGER)""")
            db.execSQL("CREATE UNIQUE INDEX index_synced_photos_sourceUri ON synced_photos(sourceUri)")
            db.execSQL("CREATE INDEX index_synced_photos_sha256Hash ON synced_photos(sha256Hash)")
            db.execSQL("CREATE INDEX index_synced_photos_status ON synced_photos(status)")
            db.execSQL("""CREATE TABLE watched_folders (treeUri TEXT NOT NULL, displayName TEXT NOT NULL,
                addedAtMillis INTEGER NOT NULL, lastScannedAtMillis INTEGER, PRIMARY KEY(treeUri))""")
            db.execSQL("INSERT INTO watched_folders VALUES('content://Camera','Camera',100,NULL)")
            db.execSQL("INSERT INTO synced_photos VALUES(1,'content://1','one.jpg',100,1,1,'h1','Фото\\one.jpg','SYNCED',NULL,1,1,2)")
            db.execSQL("INSERT INTO synced_photos VALUES(2,'content://2','two.mp4',99,2,2,'','','UPLOADING',NULL,0,2,NULL)")
            db.execSQL("INSERT INTO synced_photos VALUES(3,'content://3','three.jpg',77,3,3,'','','FAILED','test',5,3,NULL)")
            db.version = 1
        }
        val room = Room.databaseBuilder(ctx, HomeDiscDatabase::class.java, name).addMigrations(migrateV1, migrateV2).build()
        try {
            val dao = room.dao()
            runBlocking {
                dao.adoptLegacy("home")
                dao.adoptLegacy("other")
                assertEquals(QueueTotals(1,1,1), dao.observeCounts("home").first())
                assertEquals(QueueTotals(), dao.observeCounts("other").first())
                assertEquals("Camera", dao.getWatchedFolders("home").single().displayName)
                assertEquals(emptyList<WatchedFolderEntity>(), dao.getWatchedFolders("other"))
                assertEquals("Фото\\one.jpg", dao.previousPath("home", "h1"))
                assertNull(dao.previousPath("other", "h1"))
                assertEquals(1, dao.queueSize("home", 3, 5))
                assertEquals(SyncStatus.PENDING, dao.queuePage("home", 0, 3, 5).single().status)
                dao.hideCompleted("home")
                assertEquals(QueueTotals(1,0,1), dao.observeCounts("home").first())
                assertEquals("Фото\\one.jpg", dao.previousPath("home", "h1"))
                assertEquals(1, dao.resetFailures("home"))
                assertEquals(2, dao.queueSize("home", 3, 5))
                assertEquals(2, dao.observePhotos("home", "PENDING", 20).first().size)
            }
        } finally { room.close(); ctx.deleteDatabase(name) }
    }

    @Test fun editsSurvivePageBoundaryAndDoNotTouchOtherProfiles() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val room = Room.inMemoryDatabaseBuilder(ctx, HomeDiscDatabase::class.java).build()
        try {
            val dao = room.dao()
            runBlocking {
                val rows = (1..70).map {
                    SyncedPhotoEntity(storageKey = "a", albumUri = if (it == 2) "album" else "", sourceUri = "content://$it",
                        fileName = "$it.jpg", sizeBytes = 10, lastModifiedMillis = it.toLong(), dateTakenMillis = it.toLong())
                }
                dao.addFiles(rows + rows.first().copy(storageKey="b"))
                val before = dao.entries("a")
                val order = before.drop(2).map { it.id }.reversed()
                assertEquals(1, dao.editQueue("a", before, order).size)
                assertEquals(SyncStatus.EXCLUDED, dao.findSources("a", listOf("content://2")).single().status)
                val page = dao.queuePage("a",0,70,5)
                val rest = dao.queuePage("a",page.last().id,70,5,page.last().queueRank)
                assertEquals(order,(page+rest).map { it.id })
                assertEquals(order,dao.observePhotos("a","PENDING",100).first().map { it.id })
                try { dao.editQueue("a",before,emptyList()); fail("stale edit") } catch (_: IllegalStateException) {}
                assertEquals(68,dao.entries("a").size)
                dao.editQueue("a",dao.entries("a"),emptyList())
                assertEquals(0,dao.queueSize("a",70,5))
                assertEquals(1,dao.entries("b").size)
            }
        } finally { room.close() }
    }

    @Test fun largeQueuesArePagedAndIsolated() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val room = Room.inMemoryDatabaseBuilder(ctx, HomeDiscDatabase::class.java).build()
        try {
            val dao = room.dao()
            runBlocking {
                val rows = (1..150).map {
                    SyncedPhotoEntity(storageKey = "a", albumUri = "camera", sourceUri = "content://$it",
                        fileName = "$it.jpg", sizeBytes = 10, lastModifiedMillis = it.toLong(), dateTakenMillis = it.toLong())
                }
                dao.addFiles(rows)
                dao.addFiles(rows)
                dao.addFiles(rows.map { it.copy(storageKey = "b") })
                assertEquals(150, dao.observeCounts("a").first().pending)
                val page = dao.queuePage("a", 0, dao.lastId("a"), 5)
                assertEquals(64, page.size)
                assertEquals("65.jpg", dao.queuePage("a", page.last().id, dao.lastId("a"), 5).first().fileName)
                assertEquals(60, dao.observePhotos("a","ALL",60).first().size)
                dao.removeAlbumQueue("a", "camera")
                assertEquals(0, dao.observeCounts("a").first().pending)
                assertEquals(150, dao.observeCounts("b").first().pending)
            }
        } finally { room.close() }
    }
}
