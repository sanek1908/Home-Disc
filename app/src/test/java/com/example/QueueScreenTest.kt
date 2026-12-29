package com.example

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.data.preferences.homeDiscDataStore
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "ru-rRU-w360dp-h800dp-port-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QueueScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun awaitTag(name: String) {
        rule.waitUntil(15000) { rule.onAllNodesWithTag(name).fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
    }

    @org.junit.After fun clearProfile() {
        runBlocking { rule.activity.applicationContext.homeDiscDataStore.edit { it.clear() } }
    }

    @Test fun reorderAndRemoveFromEditor() {
        awaitTag("connect")
        val app = rule.activity.application as HomeDiscApplication
        val dao = app.container.dao
        val key = runBlocking {
            app.container.settingsRepository.updateAutomatic(false)
            app.homeDiscDataStore.edit {
                it[stringPreferencesKey("smb_host")] = "192.168.1.25"
                it[stringPreferencesKey("smb_password_enc")] = "invalid-test-value"
            }
            val key = app.container.settingsRepository.getConnectionConfig().storageId
            dao.addFiles((1..4).map { n ->
                com.example.data.local.SyncedPhotoEntity(storageKey = key, sourceUri = "content://example/$n",
                    fileName = "Photo_$n.jpg", sizeBytes = 2000000L, lastModifiedMillis = n.toLong(), dateTakenMillis = n.toLong())
            })
            key
        }
        awaitTag("edit_queue")
        rule.onNodeWithTag("edit_queue").performScrollTo().performClick()
        rule.waitUntil(15000) { rule.onAllNodesWithText("Photo_4.jpg").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("Выше · Photo_4.jpg").performClick()
        rule.onNodeWithText("Photo_1.jpg").performClick()
        rule.onNodeWithText("Photo_2.jpg").performClick()
        rule.waitForIdle()
        rule.runOnIdle {
            val view = requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog().window).decorView
            val bitmap = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(bitmap))
            val dir = java.io.File("build/screens").also { it.mkdirs() }
            java.io.File(dir, "queue.png").outputStream().use {
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        }
        rule.onNodeWithText("Убрать").performClick()
        rule.onNodeWithTag("save_queue").performClick()
        rule.onNodeWithText("Убрать из очереди: 2?").assertExists()
        rule.onAllNodesWithText("Сохранить").onLast().performClick()
        rule.waitUntil(15000) { rule.onAllNodesWithTag("save_queue").fetchSemanticsNodes().isEmpty() }
        org.junit.Assert.assertEquals(listOf("Photo_4.jpg","Photo_3.jpg"),
            runBlocking { dao.entries(key).map { it.fileName } })
    }
}
