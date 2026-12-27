package com.example

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.example.snoo.ui.AppScreen
import com.example.snoo.ui.SignInScreen
import com.example.snoo.ui.SnooUiState
import com.example.ui.theme.LullPilotTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h892dp-xhdpi")
class SignInScreenshotTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun renderSignInScreenLight() {
        renderAndOptionallySave(darkTheme = false, filename = "login_light.png")
    }

    @Test
    fun renderSignInScreenDark() {
        renderAndOptionallySave(darkTheme = true, filename = "login_dark.png")
    }

    private fun renderAndOptionallySave(darkTheme: Boolean, filename: String) {
        composeTestRule.setContent {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                LullPilotTheme(darkTheme = darkTheme) {
                    SignInScreen(
                        uiState = SnooUiState(
                            screen = AppScreen.SignIn(isUpdatingCredentials = false),
                            emailInput = "parent@example.com",
                        ),
                        isUpdatingCredentials = false,
                        onEmailChanged = {},
                        onPasswordChanged = {},
                        onSubmit = {},
                        onCancelUpdate = {},
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        var bitmap: Bitmap? = null
        composeTestRule.runOnUiThread {
            val rootView = composeTestRule.activity.window.decorView.findViewById<android.view.View>(
                android.R.id.content,
            )
            val width = rootView.width.coerceAtLeast(1)
            val height = rootView.height.coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            rootView.draw(canvas)
            bitmap = bmp
        }

        val captured = requireNotNull(bitmap)
        assertTrue(captured.width > 100 && captured.height > 100)

        if (System.getenv("CAPTURE_SCREENSHOTS") == "true") {
            val outDir = File("../docs/screenshots").apply { mkdirs() }
            val outFile = File(outDir, filename)
            FileOutputStream(outFile).use { stream ->
                captured.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
        }
    }
}
