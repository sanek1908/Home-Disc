package com.example

import android.graphics.Bitmap
import android.graphics.Canvas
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "ru-rRU-w360dp-h800dp-port-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeFlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private fun awaitTag(name: String) {
        rule.waitUntil(15000) { rule.onAllNodesWithTag(name).fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
    }

    @org.junit.After fun clearProfile() {
        runBlocking { rule.activity.applicationContext.homeDiscDataStore.edit { it.clear() } }
    }

    private fun capture(name: String) {
        val dest = File("build/screens").also { it.mkdirs() }
        rule.runOnIdle {
            val view = rule.activity.window.decorView
            val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
            File(dest, "$name.png").outputStream().use { out ->
                check(bmp.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
        }
    }

    @Test
    @Config(qualifiers = "ru-rRU-w320dp-h568dp-port-night-xhdpi")
    fun smallDarkScreenAllowsEditing() {
        awaitTag("connect")
        rule.onNodeWithTag("connect").performScrollTo().assertIsDisplayed()
        capture("dark")
        rule.onNodeWithTag("edit_computer").performScrollTo().performClick()
        rule.onNodeWithTag("smb_domain_input").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("smb_host_input").performScrollTo().performTextReplacement("\\\\192.168.0.105\\Family")
        rule.onNodeWithTag("smb_share_input").assertTextContains("Family")
    }

    @Test fun incomingShareFiltersContentAndLimitsSelection() {
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND_MULTIPLE).setType("image/jpeg")
        val content = android.net.Uri.parse("content://example/picture")
        intent.putParcelableArrayListExtra(android.content.Intent.EXTRA_STREAM,
            arrayListOf(content, content, android.net.Uri.parse("file:///private.jpg"), android.net.Uri.parse("https://example.com/image.jpg")))
        org.junit.Assert.assertEquals(listOf(content), sharedMedia(intent))
        intent.type = "text/plain"
        org.junit.Assert.assertTrue(sharedMedia(intent).isEmpty())
    }

    @Test fun firstRunAndInputErrors() {
        awaitTag("connect")
        rule.onNodeWithTag("smb_password_input").assertIsDisplayed()
        rule.onNodeWithTag("smb_host_input").assertDoesNotExist()
        rule.onNodeWithText("Подключить").assertExists()
        capture("first")
        rule.onNodeWithTag("connect").performClick()
        awaitTag("connection_error")
        rule.onNodeWithText("Укажите пароль учетной записи Windows").assertExists()
        rule.onNodeWithTag("edit_computer").performScrollTo().performClick()
        rule.onNodeWithTag("smb_host_input").performScrollTo().assertTextContains("192.168.1.25")
        rule.onNodeWithTag("smb_username_input").assertTextContains("photoapp")
        rule.onNodeWithTag("smb_share_input").assertTextContains("Photos")
        rule.onNodeWithTag("smb_host_input").performTextReplacement("8.8.8.8")
        rule.onNodeWithTag("connect").performScrollTo().performClick()
        awaitTag("connection_error")
        rule.onNodeWithTag("tab_SEND").assertDoesNotExist()
    }

    @Test fun savedProfileGoesToSendAndCanEditOrCancel() {
        awaitTag("connect")
        runBlocking {
            rule.activity.applicationContext.homeDiscDataStore.edit {
                it[stringPreferencesKey("smb_host")] = "192.168.1.25"
                it[stringPreferencesKey("smb_domain")] = "HOME-PC"
                it[stringPreferencesKey("smb_password_enc")] = "invalid-test-value"
            }
        }
        awaitTag("pick_photos_button")
        rule.waitUntil(10000) { rule.onAllNodes(hasTestTag("pick_photos_button") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        capture("send")
        rule.onNodeWithTag("tab_SETTINGS").performClick()
        awaitTag("add_album_folder_button")
        rule.waitUntil(10000) { rule.onAllNodes(hasTestTag("add_album_folder_button") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        capture("settings")
        rule.onNodeWithTag("tab_SEND").performClick()
        rule.onNodeWithTag("my_computer").performClick()
        rule.onNodeWithText("Пароль сохранён").assertExists()
        rule.onNodeWithTag("edit_computer").performClick()
        rule.onNodeWithTag("smb_host_input").performTextReplacement("192.168.0.120")
        rule.onNodeWithText("Пароль сохранён").assertDoesNotExist()
        rule.onNodeWithContentDescription("Закрыть без изменений").performScrollTo().performClick()
        awaitTag("pick_photos_button")
        rule.onNodeWithTag("tab_GALLERY").performClick()
        awaitTag("folder_tile_Фото")
        rule.onNodeWithTag("folder_tile_Видео").assertExists()
        awaitTag("retry_gallery")
        rule.onNodeWithTag("retry_gallery").assertIsDisplayed()
    }
}
