package com.syncdroid.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.syncdroid.app.data.ChatMessageEntity
import com.syncdroid.app.ui.theme.SyncDroidTheme
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w420dp-h900dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatHistoryUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val day = 24L * 60 * 60 * 1_000
    private val now = System.currentTimeMillis()
    private val year = LocalDateTime.now().year
    private fun inYear(y: Int, month: Int) = LocalDateTime.of(y, month, 3, 12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private fun message(id: String, at: Long) = ChatMessageEntity(id, "mesh", "thor", id, at, "sig")

    // Messages early in this year are older than 30 days whenever the test runs after February.
    private val messages = listOf(
        message("From last year", inYear(year - 1, 3)),
        message("From this January", inYear(year, 1)),
        message("From yesterday", now - day),
    ).filter { it.createdAtMillis < now }

    @Test fun olderMessagesWaitBehindOneRowAndOpenByYear() {
        compose.setContent {
            SyncDroidTheme { Surface { ChatScreen(messages, "mac", mapOf("thor" to "AYN Thor"), {}, {}, {}) } }
        }
        compose.onNodeWithText("From yesterday").assertIsDisplayed()
        compose.onNodeWithText("Show 2 earlier messages").assertIsDisplayed()
        compose.onNodeWithText("From this January").assertDoesNotExist()
        saveScreenshot("chat-history-closed")

        compose.onNodeWithText("Show 2 earlier messages").performClick()
        compose.onNodeWithText("Hide earlier messages").assertIsDisplayed()
        // The latest year opens; the year before stays closed until chosen.
        compose.onNodeWithText("From this January").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("From last year").assertDoesNotExist()
        compose.onNodeWithText("Last 30 days").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("${year - 1}").performScrollTo().performClick()
        compose.onNodeWithText("From last year").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Hide earlier messages").performScrollTo()
        saveScreenshot("chat-history-open")

        compose.onNodeWithText("Hide earlier messages").performClick()
        compose.onNodeWithText("From last year").assertDoesNotExist()
        compose.onNodeWithText("Show 2 earlier messages").assertIsDisplayed()
    }

    private fun saveScreenshot(name: String) {
        compose.runOnIdle {
            val view = compose.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val output = File("build/ui-review/$name.png").apply { parentFile?.mkdirs() }
            output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
}
